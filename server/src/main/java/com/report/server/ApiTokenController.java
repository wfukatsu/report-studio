package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.report.server.auth.AuthController;
import com.report.server.auth.Principal;
import com.report.server.auth.RateLimiter;
import com.report.server.auth.UserRecord;
import com.report.server.auth.UserRepository;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Personal Access Token (PAT) management and Bearer authentication (#195).
 *
 * <p>Tokens let CI jobs and the CLI authenticate without the cookie-session login ritual. Only a
 * SHA-256 hash of each token is stored — the plaintext is shown exactly once, at creation.
 * Management endpoints require a real logged-in session (so a token cannot mint further tokens);
 * the token itself is then presented as {@code Authorization: Bearer <token>} on subsequent
 * requests.
 *
 * <ul>
 *   <li>{@code POST /api/v1/auth/tokens} — create; returns the plaintext once
 *   <li>{@code GET /api/v1/auth/tokens} — list the caller's tokens (metadata only)
 *   <li>{@code DELETE /api/v1/auth/tokens/{id}} — revoke
 * </ul>
 */
public final class ApiTokenController {

    private static final Logger log = LoggerFactory.getLogger(ApiTokenController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TOKEN_PREFIX = "rpat_";
    private static final int TOKEN_BYTES = 32;

    /** Skip a lastUsedAt write if it was touched within this window (reduce write load). */
    private static final long LAST_USED_THROTTLE_MS = 60_000L;

    /** Max active (non-expired) tokens a single user may hold (#209). */
    static final int MAX_TOKENS_PER_USER = 20;

    /** Upper bound on a token's requested lifetime; 0 days means "never expires" (#209). */
    static final int MAX_EXPIRY_DAYS = 365;

    /**
     * Tokens of OIDC-provisioned accounts always expire, at most this many days out (#499): an
     * IdP-side revocation or demotion only reaches this server at the next browser login, so a
     * never-expiring PAT would outlive it indefinitely.
     */
    static final int OIDC_MAX_EXPIRY_DAYS = 7;

    private static final long DAY_MS = 86_400_000L;

    private final AuthController authCtrl;
    private final UserRepository userRepo;
    private final JsonBlobRepository tokenRepo;

    /** Per-user throttle on token creation (#209). */
    private final RateLimiter createLimiter;

    public ApiTokenController(
            AuthController authCtrl, UserRepository userRepo, JsonBlobRepository tokenRepo) {
        this(
                authCtrl,
                userRepo,
                tokenRepo,
                new RateLimiter(10, 60_000L)); // 10 creations / min / user
    }

    /** Package-private for tests to inject a tighter limiter. */
    ApiTokenController(
            AuthController authCtrl,
            UserRepository userRepo,
            JsonBlobRepository tokenRepo,
            RateLimiter createLimiter) {
        this.authCtrl = authCtrl;
        this.userRepo = userRepo;
        this.tokenRepo = tokenRepo;
        this.createLimiter = createLimiter;
    }

    // ── Management (session-authenticated) ──────────────────────────────────────

    /** POST /api/v1/auth/tokens — body {label?}. Returns plaintext token once. */
    public void create(Context ctx) {
        Principal principal = authCtrl.resolveFromRequest(ctx);
        if (principal == null || principal.isAnonymous()) {
            unauthorized(ctx);
            return;
        }
        // Rate-limit creation per user (#209) — the login endpoint is throttled, token
        // minting was not, so a session could spray tokens unbounded.
        if (!createLimiter.isAllowed(principal.userId())) {
            ApiError.respond(
                    ctx,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "RATE_LIMITED",
                    "Too many token creations; retry shortly");
            return;
        }
        String label = "";
        long expiresInDays = 0;
        List<String> scopes = TokenScope.ALL_SCOPES;
        try {
            if (ctx.body() != null && !ctx.body().isBlank()) {
                JsonNode body = MAPPER.readTree(ctx.body());
                label = body.path("label").asText("").strip();
                expiresInDays = body.path("expiresInDays").asLong(0);
                if (body.has("scopes") && !body.get("scopes").isNull()) {
                    JsonNode scopesNode = body.get("scopes");
                    if (!scopesNode.isArray()) {
                        ApiError.respond(
                                ctx,
                                HttpStatus.BAD_REQUEST,
                                "VALIDATION_ERROR",
                                "scopes must be an array of scope strings");
                        return;
                    }
                    List<String> requested = new ArrayList<>();
                    for (JsonNode item : scopesNode) {
                        requested.add(item.asText(""));
                    }
                    try {
                        scopes = TokenScope.validateRequested(requested);
                    } catch (IllegalArgumentException e) {
                        ApiError.respond(
                                ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", e.getMessage());
                        return;
                    }
                }
            }
        } catch (Exception e) {
            ApiError.respond(ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid JSON");
            return;
        }
        if (label.length() > 100) label = label.substring(0, 100);

        long now = System.currentTimeMillis();
        // Optional expiry (#209): 0/absent = never; otherwise clamp to [1, MAX_EXPIRY_DAYS].
        long expiresAt = 0;
        if (expiresInDays > 0) {
            long days = Math.min(expiresInDays, MAX_EXPIRY_DAYS);
            expiresAt = now + days * DAY_MS;
        }
        // OIDC-provisioned accounts (#499): never "never" and at most OIDC_MAX_EXPIRY_DAYS
        boolean oidcAccount =
                userRepo.findById(principal.userId()).map(UserRecord::isOidc).orElse(false);
        if (oidcAccount) {
            long cap = now + OIDC_MAX_EXPIRY_DAYS * DAY_MS;
            expiresAt = expiresAt == 0 ? cap : Math.min(expiresAt, cap);
        }

        // Per-user cap on active (non-expired) tokens (#209) — bounds storage and blast radius.
        long activeCount;
        try {
            activeCount = countActiveTokens(principal.userId(), now);
        } catch (Exception e) {
            log.error("Failed to count API tokens for {}", principal.userId(), e);
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to create token");
            return;
        }
        if (activeCount >= MAX_TOKENS_PER_USER) {
            ApiError.respond(
                    ctx,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "RATE_LIMITED",
                    "Token limit reached (max "
                            + MAX_TOKENS_PER_USER
                            + "); revoke unused tokens first");
            return;
        }

        byte[] raw = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(raw);
        String plaintext =
                TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        String hash = sha256(plaintext);
        String preview = plaintext.substring(0, Math.min(plaintext.length(), 12)) + "…";

        ObjectNode rec = MAPPER.createObjectNode();
        rec.put("id", hash);
        rec.put("userId", principal.userId());
        rec.put("label", label);
        rec.put("preview", preview);
        rec.put("createdAt", now);
        rec.put("lastUsedAt", 0L);
        rec.put("expiresAt", expiresAt);
        var scopesArr = rec.putArray("scopes");
        for (String s : scopes) scopesArr.add(s);
        try {
            tokenRepo.put(hash, MAPPER.writeValueAsString(rec), principal.userId());
        } catch (Exception e) {
            log.error("Failed to persist API token for {}", principal.userId(), e);
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to create token");
            return;
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", hash);
        out.put("token", plaintext); // shown exactly once
        out.put("label", label);
        out.put("preview", preview);
        out.put("createdAt", now);
        out.put("expiresAt", expiresAt);
        out.put("scopes", scopes);
        ctx.status(HttpStatus.CREATED);
        ctx.json(out);
        log.info(
                "Created API token {} for user {} (expiresAt={})",
                preview,
                principal.userId(),
                expiresAt);
    }

    /** Count a user's stored tokens that have not expired as of {@code now}. */
    private long countActiveTokens(String userId, long now) {
        long count = 0;
        for (String json : tokenRepo.listByGroupKey(userId)) {
            try {
                long expiresAt = MAPPER.readTree(json).path("expiresAt").asLong(0);
                if (expiresAt == 0 || now <= expiresAt) count++;
            } catch (Exception ignored) {
                /* skip malformed */
            }
        }
        return count;
    }

    /** GET /api/v1/auth/tokens — list the caller's tokens (no plaintext). */
    public void list(Context ctx) {
        Principal principal = authCtrl.resolveFromRequest(ctx);
        if (principal == null || principal.isAnonymous()) {
            unauthorized(ctx);
            return;
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (String json : tokenRepo.listByGroupKey(principal.userId())) {
            try {
                JsonNode n = MAPPER.readTree(json);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", n.path("id").asText());
                m.put("label", n.path("label").asText(""));
                m.put("preview", n.path("preview").asText(""));
                m.put("createdAt", n.path("createdAt").asLong());
                m.put("lastUsedAt", n.path("lastUsedAt").asLong());
                m.put("expiresAt", n.path("expiresAt").asLong(0));
                m.put("scopes", extractScopes(n));
                items.add(m);
            } catch (Exception ignored) {
                /* skip */
            }
        }
        items.sort(
                (a, b) ->
                        Long.compare(
                                ((Number) b.getOrDefault("createdAt", 0L)).longValue(),
                                ((Number) a.getOrDefault("createdAt", 0L)).longValue()));
        ctx.json(Map.of("tokens", items));
    }

    /** DELETE /api/v1/auth/tokens/{id} — revoke one of the caller's tokens. */
    public void revoke(Context ctx) {
        Principal principal = authCtrl.resolveFromRequest(ctx);
        if (principal == null || principal.isAnonymous()) {
            unauthorized(ctx);
            return;
        }
        String id = ctx.pathParam("id");
        Optional<String> stored = tokenRepo.get(id);
        if (stored.isEmpty()) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Token not found");
            return;
        }
        try {
            JsonNode n = MAPPER.readTree(stored.get());
            if (!principal.userId().equals(n.path("userId").asText(""))) {
                // Don't reveal existence of other users' tokens
                ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Token not found");
                return;
            }
        } catch (Exception e) {
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to read token");
            return;
        }
        // Only report success if the delete actually committed. A swallowed failure here
        // would leave a "revoked" token still usable for Bearer auth (issue #206).
        try {
            tokenRepo.delete(id);
        } catch (Exception e) {
            log.warn("Token revocation failed for id={}: {}", id, e.getMessage());
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to revoke token");
            return;
        }
        ctx.json(Map.of("revoked", true, "id", id));
    }

    // ── Bearer resolution (called from the auth before-filter) ──────────────────

    /**
     * Resolve a principal from an {@code Authorization: Bearer <token>} header. Returns {@link
     * Principal#ANONYMOUS} when absent, malformed, unknown, or the backing user no longer exists.
     */
    public Principal resolveFromBearer(Context ctx) {
        String header = ctx.header("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return Principal.ANONYMOUS;
        String token = header.substring("Bearer ".length()).trim();
        if (token.isEmpty()) return Principal.ANONYMOUS;

        String hash = sha256(token);
        Optional<String> stored;
        try {
            stored = tokenRepo.get(hash);
        } catch (Exception e) {
            return Principal.ANONYMOUS;
        }
        if (stored.isEmpty()) return Principal.ANONYMOUS;

        JsonNode rec;
        try {
            rec = MAPPER.readTree(stored.get());
        } catch (Exception e) {
            return Principal.ANONYMOUS;
        }

        // Reject expired tokens (#209). Legacy tokens without expiresAt (0) never expire.
        long expiresAt = rec.path("expiresAt").asLong(0);
        if (expiresAt > 0 && System.currentTimeMillis() > expiresAt) return Principal.ANONYMOUS;

        String userId = rec.path("userId").asText("");
        Optional<UserRecord> userOpt = userRepo.findById(userId);
        if (userOpt.isEmpty()) return Principal.ANONYMOUS;

        touchLastUsed(hash, rec);
        UserRecord user = userOpt.get();
        ctx.attribute("tokenScopes", java.util.Set.copyOf(extractScopes(rec)));
        String tokenLabel = rec.path("label").asText("").strip();
        String actorToken = tokenLabel.isEmpty() ? rec.path("preview").asText("pat") : tokenLabel;
        ctx.attribute("actorToken", actorToken);
        return new Principal(user.userId(), user.displayName(), user.roles(), user.provider());
    }

    /** Legacy tokens stored without a scopes array inherit all non-admin scopes. */
    private static List<String> extractScopes(JsonNode rec) {
        JsonNode scopesNode = rec.get("scopes");
        if (scopesNode == null || !scopesNode.isArray() || scopesNode.isEmpty()) {
            return TokenScope.ALL_SCOPES;
        }
        List<String> out = new ArrayList<>();
        for (JsonNode item : scopesNode) {
            String s = item.asText("").trim();
            if (TokenScope.VALID_SCOPES.contains(s)) out.add(s);
        }
        return out.isEmpty() ? TokenScope.ALL_SCOPES : out;
    }

    private void touchLastUsed(String hash, JsonNode rec) {
        long last = rec.path("lastUsedAt").asLong(0);
        long now = System.currentTimeMillis();
        if (now - last < LAST_USED_THROTTLE_MS) return;
        try {
            ObjectNode updated = (ObjectNode) rec;
            updated.put("lastUsedAt", now);
            tokenRepo.put(hash, MAPPER.writeValueAsString(updated), rec.path("userId").asText(""));
        } catch (Exception ignored) {
            /* best-effort */
        }
    }

    private static void unauthorized(Context ctx) {
        ApiError.respond(
                ctx,
                HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED",
                "Authentication required (session login)");
    }

    static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
