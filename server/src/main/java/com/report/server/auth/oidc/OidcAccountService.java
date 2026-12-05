package com.report.server.auth.oidc;

import com.report.server.auth.AuthController;
import com.report.server.auth.Principal;
import com.report.server.auth.UserRecord;
import com.report.server.auth.UserRepository;
import io.javalin.http.Context;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Account provisioning and explicit local-account linking for OIDC logins. Package-private
 * collaborator extracted from {@link OidcController}.
 */
final class OidcAccountService {

    private static final Logger log = LoggerFactory.getLogger(OidcAccountService.class);

    record Provisioned(Principal principal, String error) {}

    private final UserRepository userRepo;
    private final AuthController authCtrl;

    OidcAccountService(UserRepository userRepo, AuthController authCtrl) {
        this.userRepo = userRepo;
        this.authCtrl = authCtrl;
    }

    /**
     * Attaches {@code mapped.externalId()} to the local account {@code userId}, which must still be
     * the caller's active local session (proof of ownership, H1). Returns an error code or null on
     * success. The existing session is left untouched.
     */
    String link(Context ctx, String userId, OidcUserMapper.MappedUser mapped) {
        Principal current = authCtrl.resolveFromRequest(ctx);
        if (current.isAnonymous()
                || !userId.equals(current.userId())
                || !Principal.PROVIDER_LOCAL.equals(current.provider())) {
            log.warn("OIDC link for '{}' refused: local session no longer active", userId);
            return OidcController.ERR_LINK_UNAUTHORIZED;
        }
        Optional<UserRecord> localOpt = userRepo.findById(userId);
        if (localOpt.isEmpty() || !localOpt.get().hasPassword()) {
            return OidcController.ERR_LINK_UNAUTHORIZED;
        }
        UserRecord local = localOpt.get();
        boolean subTaken =
                userRepo.findByExternalId(mapped.externalId())
                        .map(u -> !u.userId().equals(userId))
                        .orElse(false);
        boolean alreadyLinkedElsewhere =
                local.externalId() != null && !local.externalId().equals(mapped.externalId());
        if (subTaken || alreadyLinkedElsewhere) {
            log.warn(
                    "OIDC link for '{}' refused: sub={} already bound to another account",
                    userId,
                    mapped.externalId());
            return OidcController.ERR_ACCOUNT_UNAVAILABLE;
        }
        userRepo.saveOrThrow(
                new UserRecord(
                        local.userId(),
                        local.displayName(),
                        local.passwordHash(),
                        local.roles(),
                        local.provider(),
                        mapped.externalId()));
        log.info("Linked local user '{}' to OIDC sub={}", userId, mapped.externalId());
        return null;
    }

    /**
     * Finds or creates the account for a mapped IdP user (browser login only).
     *
     * <ol>
     *   <li>Lookup by {@code externalId}: existing OIDC accounts are refreshed with the current IdP
     *       roles while keeping the local display name; explicitly linked local accounts keep their
     *       stored record and only the session takes the IdP roles.
     *   <li>Otherwise an existing local account with the same {@code userId} is a conflict — never
     *       linked implicitly (H1); linking is an explicit, session-bound action ({@link #link}).
     *   <li>Otherwise a new password-less {@code provider=oidc} account is created.
     * </ol>
     */
    Provisioned provision(OidcUserMapper.MappedUser m) {
        if (!m.allowed()) return new Provisioned(null, OidcController.ERR_NO_ROLE);

        Optional<UserRecord> byExt = userRepo.findByExternalId(m.externalId());
        UserRecord rec;
        if (byExt.isPresent()) {
            rec = byExt.get();
            // The IdP owns the roles of provisioned accounts; the display name stays local so an
            // edit in the account settings is not silently rolled back at the next login (M6).
            if (rec.isOidc() && !rec.roles().equals(m.roles())) {
                rec =
                        new UserRecord(
                                rec.userId(),
                                rec.displayName(),
                                null,
                                m.roles(),
                                UserRecord.PROVIDER_OIDC,
                                m.externalId());
                userRepo.saveOrThrow(rec);
            }
        } else if (userRepo.findById(m.userId()).isPresent()) {
            log.warn(
                    "OIDC login refused: user id '{}' already exists locally (sub={}); link it"
                            + " explicitly from the account settings instead",
                    m.userId(),
                    m.externalId());
            return new Provisioned(null, OidcController.ERR_ACCOUNT_UNAVAILABLE);
        } else {
            rec =
                    new UserRecord(
                            m.userId(),
                            m.displayName(),
                            null,
                            m.roles(),
                            UserRecord.PROVIDER_OIDC,
                            m.externalId());
            userRepo.saveOrThrow(rec);
            log.info("Provisioned OIDC user '{}' (sub={})", rec.userId(), m.externalId());
        }
        return new Provisioned(
                new Principal(rec.userId(), rec.displayName(), m.roles(), Principal.PROVIDER_OIDC),
                null);
    }
}
