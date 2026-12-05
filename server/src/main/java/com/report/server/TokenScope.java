package com.report.server;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Personal Access Token (PAT) scope registry and route-to-scope resolver (Phase 2 AI security).
 *
 * <p>Legacy PATs minted without an explicit {@code scopes} list default to {@link #ALL_SCOPES} for
 * backward compatibility. Admin routes ({@code /api/v1/admin/*}) are never grantable via PAT
 * scopes.
 */
public final class TokenScope {

    public static final String TEMPLATES_READ = "templates:read";
    public static final String TEMPLATES_WRITE = "templates:write";
    public static final String TEMPLATES_DELETE = "templates:delete";
    public static final String RENDER_EXECUTE = "render:execute";
    public static final String RESPONSES_WRITE = "responses:write";
    public static final String DB_READ = "db:read";
    public static final String DB_WRITE = "db:write";

    /**
     * Synthetic scope required for /api/v1/admin/* — intentionally never included in ALL_SCOPES.
     */
    static final String ADMIN_ONLY = "admin";

    /** Canonical ordered list of all valid non-admin PAT scopes. */
    public static final List<String> ALL_SCOPES =
            List.of(
                    TEMPLATES_READ,
                    TEMPLATES_WRITE,
                    TEMPLATES_DELETE,
                    RENDER_EXECUTE,
                    RESPONSES_WRITE,
                    DB_READ,
                    DB_WRITE);

    public static final Set<String> VALID_SCOPES = Set.copyOf(ALL_SCOPES);

    private TokenScope() {}

    /**
     * Validate and deduplicate a requested scope list.
     *
     * @throws IllegalArgumentException if empty or containing any unknown scope name
     */
    public static List<String> validateRequested(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw new IllegalArgumentException("scopes must contain at least one valid scope");
        }
        Set<String> clean = new LinkedHashSet<>();
        for (String raw : requested) {
            String s = raw == null ? "" : raw.trim();
            if (!VALID_SCOPES.contains(s)) {
                throw new IllegalArgumentException(
                        "Unknown token scope '"
                                + s
                                + "'. Valid scopes: "
                                + String.join(", ", ALL_SCOPES));
            }
            clean.add(s);
        }
        return new ArrayList<>(clean);
    }

    /**
     * Determine which PAT scope is required to invoke {@code (method, path)}. Returns {@code null}
     * for public/health/auth paths that do not enforce PAT scopes.
     */
    public static String requiredScope(String method, String path) {
        if (path == null) return TEMPLATES_READ;
        if (path.startsWith("/api/v1/public/")
                || path.startsWith("/api/v1/auth/")
                || path.equals("/api/v1/health")
                || path.equals("/api/v2/health")) {
            return null;
        }
        if (path.startsWith("/api/v1/admin/")) {
            return ADMIN_ONLY;
        }

        String verb = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        boolean isReadVerb = "GET".equals(verb) || "HEAD".equals(verb) || "OPTIONS".equals(verb);

        // ScalarDB direct catalog / table / row endpoints
        if (path.startsWith("/api/v2/scalardb/")) {
            return isReadVerb ? DB_READ : DB_WRITE;
        }
        if (path.endsWith("/resolve-bindings")) {
            return DB_READ;
        }

        // Render, preview, calculation/validation, and async PDF/batch jobs
        if (path.equals("/api/v2/pdf/generate")
                || path.equals("/api/v2/excel/generate")
                || path.startsWith("/api/v2/pdf-jobs")
                || path.startsWith("/api/v1/jobs")
                || path.endsWith("/pdf")
                || path.endsWith("/render-preview")
                || path.endsWith("/evaluate")
                || path.endsWith("/validate")) {
            return RENDER_EXECUTE;
        }

        // Pure schema inference (read-only)
        if (path.equals("/api/v2/schemas/infer")) {
            return TEMPLATES_READ;
        }

        // Form responses
        if (path.contains("/responses")) {
            return isReadVerb ? TEMPLATES_READ : RESPONSES_WRITE;
        }

        // Destructive deletes on templates, schemas, products
        if ("DELETE".equals(verb)
                && (path.startsWith("/api/v2/templates/")
                        || path.startsWith("/api/v2/schemas/")
                        || path.startsWith("/api/v1/products/"))) {
            return TEMPLATES_DELETE;
        }

        return isReadVerb ? TEMPLATES_READ : TEMPLATES_WRITE;
    }

    /**
     * Check whether {@code grantedScopes} permits {@code (method, path)}. Returns {@code null} when
     * allowed, or the missing scope name when denied.
     */
    public static String missingScope(String method, String path, Set<String> grantedScopes) {
        String required = requiredScope(method, path);
        if (required == null) return null;
        if (grantedScopes != null && grantedScopes.contains(required)) return null;
        return required;
    }

    /** Thrown from the auth before-filter when a PAT lacks the required scope. */
    static final class InsufficientScopeException extends RuntimeException {
        private final String missingScope;

        InsufficientScopeException(String missingScope) {
            super(
                    ADMIN_ONLY.equals(missingScope)
                            ? "Admin endpoints cannot be accessed with a Personal Access Token"
                            : "Token lacks required scope: " + missingScope);
            this.missingScope = missingScope;
        }

        String missingScope() {
            return missingScope;
        }
    }
}
