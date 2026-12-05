package com.report.server.auth;

import at.favre.lib.crypto.bcrypt.BCrypt;
import com.report.server.ApiError;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Admin-only user management endpoints:
 *
 * <ul>
 *   <li>GET /api/v1/admin/users — list all users (passwords masked)
 *   <li>POST /api/v1/admin/users — create user
 *   <li>PUT /api/v1/admin/users/{id} — update displayName, password, roles
 *   <li>DELETE /api/v1/admin/users/{id} — delete user (cannot delete self)
 * </ul>
 *
 * All endpoints require the "admin" role. The role check is NOT performed here — it is enforced by
 * the /api/v1/admin/* before-filter registered in ApiRoutes.registerAdminRoleFilter (pinned by
 * AdminRoleFilterWiringTest).
 */
public final class AdminUserController {

    private static final Logger log = LoggerFactory.getLogger(AdminUserController.class);
    private static final Set<String> VALID_ROLES = Set.of("user", "admin");
    private static final Pattern USERID_PATTERN = Pattern.compile("^[a-zA-Z0-9._@-]+$");

    private final UserRepository userRepo;
    private final Consumer<String> onUserRevoked;

    public AdminUserController(UserRepository userRepo) {
        this(userRepo, id -> {});
    }

    public AdminUserController(UserRepository userRepo, Consumer<String> onUserRevoked) {
        this.userRepo = userRepo;
        this.onUserRevoked = onUserRevoked != null ? onUserRevoked : id -> {};
    }

    /** GET /api/v1/admin/users — list all users (passwordHash masked). */
    public void list(Context ctx) {

        List<Map<String, Object>> users =
                userRepo.list().stream()
                        .map(
                                u ->
                                        Map.<String, Object>of(
                                                "userId", u.userId(),
                                                "displayName", u.displayName(),
                                                "roles", u.roles(),
                                                "provider", u.provider(),
                                                "hasPassword", u.hasPassword()))
                        .collect(Collectors.toList());

        ctx.json(Map.of("users", users));
    }

    /**
     * POST /api/v1/admin/users — create a new user. Body: { userId, displayName, password, roles:
     * [] }
     */
    public void create(Context ctx) {

        var body = ctx.bodyAsClass(Map.class);
        String userId = (String) body.get("userId");
        String displayName = (String) body.get("displayName");
        String password = (String) body.get("password");

        if (userId == null || userId.isBlank() || password == null || password.isBlank()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "userId and password are required",
                    Map.of("detailCode", "USERID_PASSWORD_REQUIRED"));
            return;
        }
        if (userId.length() > 64) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "userId must be 64 characters or less",
                    Map.of("detailCode", "USERID_TOO_LONG"));
            return;
        }
        if (!USERID_PATTERN.matcher(userId).matches()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "userId に使用できるのは英数字、ドット、アンダースコア、ハイフン、@のみです",
                    Map.of("detailCode", "USERID_INVALID_CHARS"));
            return;
        }
        if (password.length() < 8 || password.length() > 128) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "パスワードは8〜128文字で入力してください",
                    Map.of("detailCode", "PASSWORD_LENGTH_INVALID"));
            return;
        }

        if (userRepo.findById(userId).isPresent()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.CONFLICT,
                    "CONFLICT",
                    "User already exists: " + userId,
                    Map.of("detailCode", "USER_ALREADY_EXISTS"));
            return;
        }

        @SuppressWarnings("unchecked")
        List<String> rolesList =
                body.get("roles") instanceof List<?> l ? (List<String>) l : List.of("user");
        Set<String> roles = Set.copyOf(rolesList);
        if (!VALID_ROLES.containsAll(roles)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "無効なロールが含まれています。使用可能: user, admin",
                    Map.of("detailCode", "ROLE_INVALID"));
            return;
        }

        String hash = BCrypt.withDefaults().hashToString(12, password.toCharArray());
        UserRecord user =
                new UserRecord(
                        userId.strip(),
                        displayName != null ? displayName.strip() : userId.strip(),
                        hash,
                        roles);
        userRepo.saveOrThrow(user);

        ctx.status(HttpStatus.CREATED);
        ctx.json(
                Map.of(
                        "userId", user.userId(),
                        "displayName", user.displayName(),
                        "roles", user.roles(),
                        "provider", user.provider(),
                        "hasPassword", true));
        log.info("Admin created user: {}", userId);
    }

    /** PUT /api/v1/admin/users/{id} — update displayName, password, roles. */
    public void update(Context ctx) {

        String targetId = ctx.pathParam("id");
        var existing = userRepo.findById(targetId);
        if (existing.isEmpty()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.NOT_FOUND,
                    "NOT_FOUND",
                    "User not found: " + targetId,
                    Map.of("detailCode", "USER_NOT_FOUND"));
            return;
        }

        UserRecord user = existing.get();
        var body = ctx.bodyAsClass(Map.class);

        String newDisplayName = (String) body.get("displayName");
        String newPassword = (String) body.get("password");

        String updatedDisplayName =
                (newDisplayName != null && !newDisplayName.isBlank())
                        ? newDisplayName.strip()
                        : user.displayName();

        String updatedHash = user.passwordHash();
        if (newPassword != null && !newPassword.isBlank()) {
            if (!user.hasPassword()) {
                // OIDC-provisioned account (#499): the identity provider owns the credential
                ApiError.respond(
                        ctx,
                        HttpStatus.FORBIDDEN,
                        "FORBIDDEN",
                        "このユーザーのパスワードは外部 ID プロバイダで管理されています",
                        Map.of("detailCode", "PASSWORD_MANAGED_EXTERNALLY"));
                return;
            }
            if (newPassword.length() < 8 || newPassword.length() > 128) {
                ApiError.respond(
                        ctx,
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "パスワードは8〜128文字で入力してください",
                        Map.of("detailCode", "PASSWORD_LENGTH_INVALID"));
                return;
            }
            updatedHash = BCrypt.withDefaults().hashToString(12, newPassword.toCharArray());
        }

        @SuppressWarnings("unchecked")
        Set<String> updatedRoles =
                body.get("roles") instanceof List<?> l
                        ? Set.copyOf((List<String>) l)
                        : user.roles();
        if (!VALID_ROLES.containsAll(updatedRoles)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "無効なロールが含まれています。使用可能: user, admin",
                    Map.of("detailCode", "ROLE_INVALID"));
            return;
        }
        if (user.isOidc() && !updatedRoles.equals(user.roles())) {
            // The IdP is authoritative for OIDC accounts (#499): a local edit would be silently
            // overwritten at the next login, so refuse it instead of pretending it stuck.
            ApiError.respond(
                    ctx,
                    HttpStatus.FORBIDDEN,
                    "FORBIDDEN",
                    "このユーザーのロールは外部 ID プロバイダで管理されています",
                    Map.of("detailCode", "ROLES_MANAGED_EXTERNALLY"));
            return;
        }

        if (user.roles().contains("admin") && !updatedRoles.contains("admin")) {
            long adminCount =
                    userRepo.list().stream().filter(u -> u.roles().contains("admin")).count();
            if (adminCount <= 1) {
                ApiError.respond(
                        ctx,
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "最後の管理者の権限は削除できません",
                        Map.of("detailCode", "CANNOT_DEMOTE_LAST_ADMIN"));
                return;
            }
        }

        UserRecord updated =
                new UserRecord(
                        user.userId(),
                        updatedDisplayName,
                        updatedHash,
                        updatedRoles,
                        user.provider(),
                        user.externalId());
        userRepo.saveOrThrow(updated);

        boolean credentialsOrRolesChanged =
                !Objects.equals(updatedHash, user.passwordHash())
                        || !updatedRoles.equals(user.roles());
        if (credentialsOrRolesChanged) {
            onUserRevoked.accept(targetId);
        }

        ctx.json(
                Map.of(
                        "userId", updated.userId(),
                        "displayName", updated.displayName(),
                        "roles", updated.roles(),
                        "provider", updated.provider(),
                        "hasPassword", updated.hasPassword()));
        log.info("Admin updated user: {}", targetId);
    }

    /** DELETE /api/v1/admin/users/{id} — delete user (cannot delete self). */
    public void delete(Context ctx) {

        Principal principal = ctx.attribute("principal");
        String targetId = ctx.pathParam("id");

        if (targetId.equals(principal.userId())) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Cannot delete your own account",
                    Map.of("detailCode", "CANNOT_DELETE_SELF"));
            return;
        }

        if (userRepo.findById(targetId).isEmpty()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.NOT_FOUND,
                    "NOT_FOUND",
                    "User not found: " + targetId,
                    Map.of("detailCode", "USER_NOT_FOUND"));
            return;
        }

        userRepo.deleteOrThrow(targetId);
        onUserRevoked.accept(targetId);
        ctx.status(HttpStatus.NO_CONTENT);
        log.info("Admin deleted user: {}", targetId);
    }
}
