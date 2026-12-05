package com.report.server.auth.oidc;

import com.nimbusds.jwt.JWTClaimsSet;
import com.report.server.AppConfig;
import com.report.server.ClientIp;
import com.report.server.auth.AuthController;
import com.report.server.auth.Principal;
import com.report.server.auth.RateLimiter;
import com.report.server.auth.UserRepository;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keycloak / OpenID Connect login for the browser and Bearer access-token auth for API clients
 * (#499).
 *
 * <ul>
 *   <li>{@code GET /api/v1/auth/oidc/login} — starts Authorization Code + PKCE: stores {state →
 *       nonce, code_verifier} server-side (10 min TTL), pins the state in a short-lived cookie and
 *       302s to the provider.
 *   <li>{@code GET /api/v1/auth/oidc/callback} — validates state (cookie + one-time server entry),
 *       exchanges the code, verifies the ID token (signature / iss / aud / exp / nonce), maps the
 *       user, provisions or links the account and issues the <b>same cookie session</b> a password
 *       login would. Errors redirect to the SPA with {@code ?oidc_error=<code>} so the login modal
 *       can explain them.
 *   <li>{@code GET /api/v1/auth/oidc/login?link=1} — <b>explicit account linking</b>: a user who is
 *       already signed in with a local password starts the same flow, and the callback attaches the
 *       IdP {@code sub} to <em>that</em> account instead of creating one. Requires {@code
 *       OIDC_LINK_LOCAL_USERS=true}.
 *   <li>{@link #resolveFromBearer} — verifies a Keycloak access token presented as {@code
 *       Authorization: Bearer}. Resolves <em>existing</em> accounts only: an API token never
 *       provisions or links.
 *   <li>{@link #logoutUrl} — RP-Initiated Logout URL used by {@code POST /auth/logout} for OIDC
 *       sessions.
 * </ul>
 *
 * <p>Account provisioning/linking lives in {@link OidcAccountService}; HTTP/PKCE/hashing helpers
 * live in {@link OidcProtocolSupport}.
 */
public final class OidcController {

    private static final Logger log = LoggerFactory.getLogger(OidcController.class);

    static final String STATE_COOKIE = "oidc_state";
    static final String COOKIE_PATH = "/api/v1/auth/oidc/";
    static final long FLOW_TTL_MS = 10 * 60_000L;

    /** Error codes appended as {@code ?oidc_error=} on the post-login redirect. */
    public static final String ERR_PROVIDER = "provider_error";

    public static final String ERR_STATE = "invalid_state";
    public static final String ERR_TOKEN = "invalid_token";

    /**
     * The IdP identity cannot be used here (user id collides with a local account, or the subject
     * is already bound elsewhere). Deliberately generic so an IdP user cannot probe which local
     * user ids exist; the reason is in the server log.
     */
    public static final String ERR_ACCOUNT_UNAVAILABLE = "account_unavailable";

    public static final String ERR_NO_ROLE = "no_role";
    public static final String ERR_UNAVAILABLE = "provider_unavailable";
    public static final String ERR_LINK_UNAUTHORIZED = "link_unauthorized";
    public static final String ERR_LINK_DISABLED = "link_disabled";
    public static final String ERR_RATE_LIMITED = "rate_limited";

    /** After a failed discovery, callers fail fast for this long instead of retrying (H3). */
    static final long DISCOVERY_BACKOFF_MS = 30_000L;

    /** Upper bound on unfinished login flows kept in memory; the oldest is evicted beyond it. */
    static final int MAX_PENDING_FLOWS = 10_000;

    /** Verified Bearer tokens are remembered (by hash) until they expire, at most this many. */
    static final int MAX_BEARER_CACHE = 1_000;

    /** Result of the authorization-code exchange. */
    public record TokenResponse(String idToken, String accessToken) {}

    /**
     * The token endpoint answered but refused the exchange (HTTP 4xx, or a 200 carrying an {@code
     * error} member) — a flow / configuration problem such as {@code invalid_grant}, distinct from
     * the provider being unreachable ({@link IOException}).
     */
    public static final class TokenExchangeException extends Exception {
        private static final long serialVersionUID = 1L;
        private final int status;
        private final String error;

        public TokenExchangeException(int status, String error) {
            super("token endpoint rejected the exchange: HTTP " + status + " " + error);
            this.status = status;
            this.error = error;
        }

        public int status() {
            return status;
        }

        public String error() {
            return error;
        }
    }

    /** Seam for the token-endpoint call (tests inject a fake). */
    @FunctionalInterface
    public interface TokenExchanger {
        TokenResponse exchange(OidcMetadata md, String code, String codeVerifier)
                throws IOException, TokenExchangeException;
    }

    /** Seam for discovery (tests inject a fixed document). */
    @FunctionalInterface
    public interface MetadataSource {
        OidcMetadata load(OidcConfig cfg) throws IOException;
    }

    /** Seam for building the verifier from discovered metadata. */
    @FunctionalInterface
    public interface VerifierFactory {
        OidcTokenVerifier create(OidcConfig cfg, OidcMetadata md) throws Exception;
    }

    private record PendingFlow(
            String nonce, String codeVerifier, long expiresAt, String linkUserId, long seq) {}

    private record CachedBearer(Principal principal, long expiresAt) {}

    /** Monotonic insertion order for {@link PendingFlow} eviction (clock ties are common). */
    private final AtomicLong flowSeq = new AtomicLong();

    private final OidcConfig cfg;
    private final UserRepository userRepo;
    private final AuthController authCtrl;
    private final OidcUserMapper mapper;
    private final OidcAccountService accountService;
    private final MetadataSource metadataSource;
    private final TokenExchanger exchanger;
    private final VerifierFactory verifierFactory;
    private final LongSupplier clock;
    private final ConcurrentHashMap<String, PendingFlow> pending = new ConcurrentHashMap<>();

    /** Per-IP throttle on starting login flows (unauthenticated endpoint, M7). */
    private volatile RateLimiter loginLimiter = new RateLimiter(30, 60_000L);

    /** sha256(token) → principal, valid until the token's {@code exp} (M2). */
    private final ConcurrentHashMap<String, CachedBearer> bearerCache = new ConcurrentHashMap<>();

    private volatile OidcMetadata metadata;
    private volatile OidcTokenVerifier verifier;

    /** Clock time of the last failed discovery; 0 when none / cleared by success (H3). */
    private volatile long discoveryFailedAt;

    /**
     * Guards discovery + verifier construction. {@code tryLock} lets callers fail fast while an
     * in-flight network call is stuck (H3).
     */
    private final ReentrantLock discoveryLock = new ReentrantLock();

    public OidcController(OidcConfig cfg, UserRepository userRepo, AuthController authCtrl) {
        this(
                cfg,
                userRepo,
                authCtrl,
                OidcProtocolSupport.defaultMetadataSource(),
                OidcProtocolSupport.defaultExchanger(cfg),
                OidcProtocolSupport.defaultVerifier(),
                System::currentTimeMillis);
    }

    /** Fully injectable constructor for tests. */
    public OidcController(
            OidcConfig cfg,
            UserRepository userRepo,
            AuthController authCtrl,
            MetadataSource metadataSource,
            TokenExchanger exchanger,
            VerifierFactory verifierFactory,
            LongSupplier clock) {
        this.cfg = cfg;
        this.userRepo = userRepo;
        this.authCtrl = authCtrl;
        this.mapper = new OidcUserMapper(cfg);
        this.accountService = new OidcAccountService(userRepo, authCtrl);
        this.metadataSource = metadataSource;
        this.exchanger = exchanger;
        this.verifierFactory = verifierFactory;
        this.clock = clock;
    }

    public OidcConfig config() {
        return cfg;
    }

    /** Package-private for tests. */
    void setLoginLimiter(RateLimiter limiter) {
        this.loginLimiter = limiter;
    }

    /** Public path the SPA navigates to in order to start a login. */
    public static String loginPath() {
        return "/api/v1/auth/oidc/login";
    }

    // ── Discovery (lazy, memoised, retried on failure) ───────────────────────

    /** Best-effort warm-up at boot; failures are logged and retried on first use. */
    public void warmUp() {
        try {
            metadata();
            log.info("OIDC provider discovered: {}", cfg.issuer());
        } catch (IOException e) {
            log.warn(
                    "OIDC discovery failed at startup ({}); will retry on first login",
                    e.getMessage());
        }
    }

    OidcMetadata metadata() throws IOException {
        OidcMetadata md = metadata;
        if (md != null) return md;
        failFastIfBackingOff();
        if (!discoveryLock.tryLock()) {
            throw new IOException("OIDC discovery in progress — try again shortly");
        }
        try {
            if (metadata != null) return metadata;
            failFastIfBackingOff();
            try {
                metadata = metadataSource.load(cfg);
                discoveryFailedAt = 0;
                return metadata;
            } catch (IOException e) {
                discoveryFailedAt = clock.getAsLong();
                throw e;
            }
        } finally {
            discoveryLock.unlock();
        }
    }

    private void failFastIfBackingOff() throws IOException {
        long failedAt = discoveryFailedAt;
        if (failedAt != 0 && clock.getAsLong() - failedAt < DISCOVERY_BACKOFF_MS) {
            throw new IOException(
                    "OIDC discovery failed recently — retrying after "
                            + (DISCOVERY_BACKOFF_MS / 1000)
                            + "s");
        }
    }

    private OidcTokenVerifier verifier() throws IOException {
        OidcTokenVerifier v = verifier;
        if (v != null) return v;
        OidcMetadata md = metadata(); // outside the lock: has its own backoff / tryLock
        if (!discoveryLock.tryLock()) {
            throw new IOException("OIDC verifier initialisation in progress — try again shortly");
        }
        try {
            if (verifier == null) {
                try {
                    verifier = verifierFactory.create(cfg, md);
                } catch (IOException e) {
                    throw e;
                } catch (Exception e) {
                    throw new IOException(
                            "failed to initialise OIDC verifier: " + e.getMessage(), e);
                }
            }
            return verifier;
        } finally {
            discoveryLock.unlock();
        }
    }

    // ── Browser flow ─────────────────────────────────────────────────────────

    /** GET /api/v1/auth/oidc/login[?link=1] */
    public void login(Context ctx) {
        String ip = ClientIp.resolve(ctx);
        if (!loginLimiter.isAllowed(ip == null || ip.isEmpty() ? "unknown" : ip)) {
            fail(ctx, ERR_RATE_LIMITED);
            return;
        }
        String linkUserId = null;
        if ("1".equals(ctx.queryParam("link")) || "true".equals(ctx.queryParam("link"))) {
            if (!cfg.linkLocalUsers()) {
                fail(ctx, ERR_LINK_DISABLED);
                return;
            }
            Principal current = authCtrl.resolveFromRequest(ctx);
            if (current.isAnonymous() || !Principal.PROVIDER_LOCAL.equals(current.provider())) {
                fail(ctx, ERR_LINK_UNAUTHORIZED);
                return;
            }
            linkUserId = current.userId();
        }
        OidcMetadata md;
        try {
            md = metadata();
        } catch (IOException e) {
            log.warn("OIDC login unavailable: {}", e.getMessage());
            fail(ctx, ERR_UNAVAILABLE);
            return;
        }
        evictExpiredFlows();
        String state = OidcProtocolSupport.randomToken(32);
        String nonce = OidcProtocolSupport.randomToken(32);
        String verifierStr = OidcProtocolSupport.randomToken(48); // 64 base64url chars (RFC 7636)
        pending.put(
                state,
                new PendingFlow(
                        nonce,
                        verifierStr,
                        clock.getAsLong() + FLOW_TTL_MS,
                        linkUserId,
                        flowSeq.incrementAndGet()));

        Cookie cookie = new Cookie(STATE_COOKIE, state);
        cookie.setMaxAge((int) (FLOW_TTL_MS / 1000));
        cookie.setHttpOnly(true);
        cookie.setSecure(AppConfig.secureCookies());
        cookie.setSameSite(io.javalin.http.SameSite.LAX);
        cookie.setPath(COOKIE_PATH);
        ctx.cookie(cookie);

        Map<String, String> q = new LinkedHashMap<>();
        q.put("response_type", "code");
        q.put("client_id", cfg.clientId());
        q.put("redirect_uri", cfg.redirectUri());
        q.put("scope", cfg.scopes());
        q.put("state", state);
        q.put("nonce", nonce);
        q.put("code_challenge", OidcProtocolSupport.s256(verifierStr));
        q.put("code_challenge_method", "S256");
        ctx.redirect(
                md.authorizationEndpoint() + "?" + OidcProtocolSupport.formEncode(q),
                HttpStatus.FOUND);
    }

    /** GET /api/v1/auth/oidc/callback */
    public void callback(Context ctx) {
        String providerError = ctx.queryParam("error");
        if (providerError != null) {
            log.warn(
                    "OIDC provider returned error={} description={}",
                    OidcProtocolSupport.sanitizeForLog(providerError),
                    OidcProtocolSupport.sanitizeForLog(ctx.queryParam("error_description")));
            fail(ctx, ERR_PROVIDER);
            return;
        }
        String state = ctx.queryParam("state");
        String code = ctx.queryParam("code");
        String cookieState = ctx.cookie(STATE_COOKIE);
        ctx.removeCookie(STATE_COOKIE, COOKIE_PATH);
        if (state == null || code == null || cookieState == null || !state.equals(cookieState)) {
            fail(ctx, ERR_STATE);
            return;
        }
        PendingFlow flow = pending.remove(state); // one-time use
        if (flow == null || clock.getAsLong() > flow.expiresAt()) {
            fail(ctx, ERR_STATE);
            return;
        }

        TokenResponse tokens;
        JWTClaimsSet claims;
        JWTClaimsSet roleClaims = null;
        try {
            tokens = exchanger.exchange(metadata(), code, flow.codeVerifier());
            if (tokens.idToken() == null) {
                log.warn("OIDC token response lacks id_token (scope 'openid' missing?)");
                fail(ctx, ERR_PROVIDER);
                return;
            }
            claims = verifier().verifyIdToken(tokens.idToken(), flow.nonce());
            roleClaims = accessTokenRoleSource(tokens.accessToken(), claims.getSubject());
        } catch (TokenExchangeException e) {
            log.warn("OIDC code exchange rejected: {}", e.getMessage());
            fail(ctx, ERR_TOKEN);
            return;
        } catch (IOException e) {
            log.warn("OIDC code exchange failed: {}", e.getMessage());
            fail(ctx, ERR_UNAVAILABLE);
            return;
        } catch (OidcTokenVerifier.InvalidTokenException e) {
            log.warn("OIDC ID token rejected: {}", e.getMessage());
            fail(ctx, ERR_TOKEN);
            return;
        } catch (RuntimeException e) {
            // Never surface a JSON 500 to a navigating browser (M4)
            log.error("OIDC callback failed unexpectedly", e);
            fail(ctx, ERR_PROVIDER);
            return;
        }

        try {
            finishCallback(ctx, flow, tokens, claims, roleClaims);
        } catch (com.report.server.JsonBlobRepository.RepositoryException e) {
            log.error("OIDC login could not persist the account: {}", e.getMessage());
            fail(ctx, ERR_UNAVAILABLE);
        } catch (RuntimeException e) {
            log.error("OIDC callback failed unexpectedly", e);
            fail(ctx, ERR_PROVIDER);
        }
    }

    /** Link or sign-in + redirect; store failures propagate to {@link #callback}. */
    private void finishCallback(
            Context ctx,
            PendingFlow flow,
            TokenResponse tokens,
            JWTClaimsSet claims,
            JWTClaimsSet roleClaims) {
        OidcUserMapper.MappedUser mapped = mapper.map(claims, roleClaims);
        if (flow.linkUserId() != null) {
            String error = accountService.link(ctx, flow.linkUserId(), mapped);
            if (error != null) {
                fail(ctx, error);
                return;
            }
            ctx.redirect(
                    OidcProtocolSupport.withQuery(cfg.postLoginRedirect(), "oidc_linked=1"),
                    HttpStatus.FOUND);
            return;
        }

        OidcAccountService.Provisioned p = accountService.provision(mapped);
        if (p.error() != null) {
            fail(ctx, p.error());
            return;
        }
        authCtrl.loginExternal(ctx, p.principal(), tokens.idToken());
        log.info(
                "User logged in via OIDC: {} (sub={})",
                p.principal().userId(),
                claims.getSubject());
        ctx.redirect(cfg.postLoginRedirect(), HttpStatus.FOUND);
    }

    /**
     * Keycloak's default "realm roles" mapper writes {@code realm_access} to the access token only
     * (not the ID token), so the callback also verifies the access token and lets the mapper read
     * roles from it. Anything short of a verified, subject-matching JWT is ignored.
     */
    private JWTClaimsSet accessTokenRoleSource(String accessToken, String expectedSub)
            throws IOException {
        if (!OidcTokenVerifier.looksLikeJwt(accessToken)) return null;
        try {
            JWTClaimsSet at = verifier().verifyAccessToken(accessToken);
            if (expectedSub != null && expectedSub.equals(at.getSubject())) return at;
            log.warn("OIDC access token subject differs from ID token — ignoring its roles");
        } catch (OidcTokenVerifier.InvalidTokenException e) {
            log.debug("OIDC access token not usable as role source: {}", e.getMessage());
        }
        return null;
    }

    private void fail(Context ctx, String code) {
        ctx.redirect(
                OidcProtocolSupport.withQuery(cfg.postLoginRedirect(), "oidc_error=" + code),
                HttpStatus.FOUND);
    }

    /** Evict all cached OIDC Bearer tokens belonging to {@code userId} (#552). */
    public void invalidateBearerCacheFor(String userId) {
        if (userId == null) return;
        bearerCache.entrySet().removeIf(e -> userId.equals(e.getValue().principal().userId()));
    }

    // ── Bearer access tokens (API / CLI) ─────────────────────────────────────

    /**
     * Resolve a principal from a Keycloak access token. Returns {@link Principal#ANONYMOUS} when
     * the header is absent, the token is not a JWT, or verification / mapping fails.
     */
    public Principal resolveFromBearer(Context ctx) {
        String header = ctx.header("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return Principal.ANONYMOUS;
        String token = header.substring("Bearer ".length()).trim();
        if (!OidcTokenVerifier.looksLikeJwt(token)) return Principal.ANONYMOUS;
        String cacheKey = OidcProtocolSupport.sha256(token);
        CachedBearer cached = bearerCache.get(cacheKey);
        if (cached != null) {
            if (clock.getAsLong() < cached.expiresAt()) return cached.principal();
            bearerCache.remove(cacheKey);
        }
        JWTClaimsSet claims;
        try {
            claims = verifier().verifyAccessToken(token);
        } catch (IOException e) {
            log.warn("OIDC Bearer auth unavailable: {}", e.getMessage());
            return Principal.ANONYMOUS;
        } catch (OidcTokenVerifier.InvalidTokenException e) {
            log.debug("OIDC Bearer token rejected: {}", e.getMessage());
            return Principal.ANONYMOUS;
        }
        OidcUserMapper.MappedUser m = mapper.map(claims);
        if (!m.allowed()) return Principal.ANONYMOUS;
        try {
            // Existing accounts only (H1): an API token never provisions or links.
            Principal resolved =
                    userRepo.findByExternalId(m.externalId())
                            .map(
                                    rec ->
                                            new Principal(
                                                    rec.userId(),
                                                    rec.displayName(),
                                                    m.roles(),
                                                    Principal.PROVIDER_OIDC))
                            .orElse(Principal.ANONYMOUS);
            if (resolved.isAnonymous()) {
                log.debug("OIDC Bearer token for unknown sub={} (no account yet)", m.externalId());
            } else if (claims.getExpirationTime() != null) {
                if (bearerCache.size() >= MAX_BEARER_CACHE) bearerCache.clear();
                bearerCache.put(
                        cacheKey, new CachedBearer(resolved, claims.getExpirationTime().getTime()));
            }
            return resolved;
        } catch (RuntimeException e) {
            log.warn("OIDC Bearer resolution failed: {}", e.getMessage());
            return Principal.ANONYMOUS;
        }
    }

    // ── Logout ───────────────────────────────────────────────────────────────

    /**
     * RP-Initiated Logout URL for a session that was created via OIDC, or {@code null} when the
     * provider advertises no {@code end_session_endpoint} (or discovery is unavailable).
     */
    public String logoutUrl(String idTokenHint) {
        OidcMetadata md = metadata; // do not trigger discovery from logout
        if (md == null || md.endSessionEndpoint() == null) return null;
        Map<String, String> q = new LinkedHashMap<>();
        if (idTokenHint != null) q.put("id_token_hint", idTokenHint);
        q.put("client_id", cfg.clientId());
        q.put("post_logout_redirect_uri", cfg.postLogoutRedirect());
        return md.endSessionEndpoint() + "?" + OidcProtocolSupport.formEncode(q);
    }

    // ── Flow eviction & package-private test delegates ───────────────────────

    /** Drops expired flows and, past {@link #MAX_PENDING_FLOWS}, the oldest ones (M7). */
    private void evictExpiredFlows() {
        long now = clock.getAsLong();
        pending.entrySet().removeIf(e -> now > e.getValue().expiresAt());
        while (pending.size() >= MAX_PENDING_FLOWS) {
            String oldest = null;
            long oldestSeq = Long.MAX_VALUE;
            for (var e : pending.entrySet()) {
                if (e.getValue().seq() < oldestSeq) {
                    oldestSeq = e.getValue().seq();
                    oldest = e.getKey();
                }
            }
            if (oldest == null || pending.remove(oldest) == null) break;
        }
    }

    static String withQuery(String target, String param) {
        return OidcProtocolSupport.withQuery(target, param);
    }

    static String sanitizeForLog(String s) {
        return OidcProtocolSupport.sanitizeForLog(s);
    }

    static String s256(String verifier) {
        return OidcProtocolSupport.s256(verifier);
    }

    static TokenExchanger defaultExchanger(OidcConfig cfg) {
        return OidcProtocolSupport.defaultExchanger(cfg);
    }
}
