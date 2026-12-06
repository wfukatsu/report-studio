package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages BYOK LLM provider configuration for the browser editor's built-in AI chat (Phase 4).
 *
 * <p>Configuration precedence:
 *
 * <ol>
 *   <li>Persisted config in ScalarDB ({@code report_studio.ai_config}, key {@code singleton}), with
 *       API key encrypted at rest via {@link SecretCrypto}
 *   <li>Environment variables ({@code AI_PROVIDER}, {@code AI_API_KEY}, {@code AI_MODEL}, {@code
 *       AI_BASE_URL})
 * </ol>
 *
 * <p>Plaintext API keys are never returned by any HTTP endpoint.
 */
public final class AiConfigController {

    private static final Logger log = LoggerFactory.getLogger(AiConfigController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SINGLETON_KEY = "singleton";

    public static final Set<String> VALID_PROVIDERS =
            Set.of("openai", "anthropic", "gemini", "openai_compatible");

    private static final Map<String, String> DEFAULT_MODELS =
            Map.of(
                    "openai", "gpt-4.1-mini",
                    "anthropic", "claude-sonnet-4-5",
                    "gemini", "gemini-2.5-flash",
                    "openai_compatible", "llama3.2");

    public record ResolvedConfig(
            boolean enabled,
            String provider,
            String model,
            String baseUrl,
            String apiKey,
            String source) {
        public boolean hasApiKey() {
            return apiKey != null && !apiKey.isBlank();
        }
    }

    private final JsonBlobRepository configRepo;
    private final SecretCrypto crypto;
    private final java.util.function.Function<String, String> env;

    public AiConfigController(JsonBlobRepository configRepo, SecretCrypto crypto) {
        this(configRepo, crypto, System::getenv);
    }

    /** Package-private constructor for unit tests with deterministic environment lookup. */
    AiConfigController(
            JsonBlobRepository configRepo,
            SecretCrypto crypto,
            java.util.function.Function<String, String> env) {
        this.configRepo = configRepo;
        this.crypto = crypto;
        this.env = env;
    }

    /** GET /api/v1/admin/ai-config — admin only; returns sanitized config without plaintext key. */
    public void getAdminConfig(Context ctx) {
        ResolvedConfig cfg = resolve();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", cfg.enabled());
        out.put("provider", cfg.provider());
        out.put("model", cfg.model());
        out.put("baseUrl", cfg.baseUrl());
        out.put("hasApiKey", cfg.hasApiKey());
        out.put("source", cfg.source());
        ctx.json(out);
    }

    /**
     * PUT /api/v1/admin/ai-config — admin only; persists provider, model, optional baseUrl, and
     * encrypted apiKey. Omitting apiKey preserves any previously stored key unless {@code
     * clearApiKey: true} is passed.
     */
    public void putAdminConfig(Context ctx) {
        String body = ctx.body();
        if (body == null || body.isBlank()) {
            ApiError.respond(
                    ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request body is required");
            return;
        }
        JsonNode req;
        try {
            req = MAPPER.readTree(body);
        } catch (Exception e) {
            ApiError.respond(ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid JSON");
            return;
        }
        if (!req.isObject()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Request body must be a JSON object");
            return;
        }

        String provider = req.path("provider").asText("").trim().toLowerCase(Locale.ROOT);
        if (!VALID_PROVIDERS.contains(provider)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Invalid provider. Must be one of: openai, anthropic, gemini, openai_compatible");
            return;
        }

        String model = req.path("model").asText("").trim();
        if (model.isEmpty()) model = DEFAULT_MODELS.get(provider);
        if (model.length() > 128) {
            ApiError.respond(
                    ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "model name too long");
            return;
        }

        String baseUrl = req.path("baseUrl").asText("").trim();
        if (!baseUrl.isEmpty()) {
            String urlErr = validateBaseUrl(baseUrl);
            if (urlErr != null) {
                ApiError.respond(ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", urlErr);
                return;
            }
        } else if ("openai_compatible".equals(provider)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "baseUrl is required for openai_compatible provider");
            return;
        }

        boolean clearApiKey = req.path("clearApiKey").asBoolean(false);
        String incomingKey = req.path("apiKey").asText("").trim();
        String encryptedKey = "";
        if (!clearApiKey) {
            if (!incomingKey.isEmpty()) {
                encryptedKey = crypto.encrypt(incomingKey);
            } else {
                // Preserve previously stored encrypted key if present
                encryptedKey = readStoredEncryptedKey();
            }
        }

        ObjectNode stored = MAPPER.createObjectNode();
        stored.put("provider", provider);
        stored.put("model", model);
        stored.put("baseUrl", baseUrl);
        stored.put("apiKey", encryptedKey);
        stored.put("updatedAt", System.currentTimeMillis());

        try {
            configRepo.put(SINGLETON_KEY, MAPPER.writeValueAsString(stored));
        } catch (Exception e) {
            log.error("Failed to save AI config: {}", e.getMessage(), e);
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to save AI configuration");
            return;
        }

        getAdminConfig(ctx);
    }

    /**
     * GET /api/v2/ai/status — any authenticated user; reports whether built-in AI chat is enabled
     * and which provider/model is active (never exposes secrets or base URLs).
     */
    public void getStatus(Context ctx) {
        ResolvedConfig cfg = resolve();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", cfg.enabled());
        out.put("provider", cfg.provider());
        out.put("model", cfg.model());
        ctx.json(out);
    }

    /** Resolve effective configuration (DB first, then environment variables). */
    public ResolvedConfig resolve() {
        try {
            var storedOpt = configRepo.get(SINGLETON_KEY);
            if (storedOpt.isPresent()) {
                JsonNode n = MAPPER.readTree(storedOpt.get());
                String provider = n.path("provider").asText("").trim().toLowerCase(Locale.ROOT);
                if (VALID_PROVIDERS.contains(provider)) {
                    String model = n.path("model").asText("").trim();
                    if (model.isEmpty()) model = DEFAULT_MODELS.get(provider);
                    String baseUrl = n.path("baseUrl").asText("").trim();
                    String encKey = n.path("apiKey").asText("");
                    String apiKey = encKey.isEmpty() ? "" : safeDecrypt(encKey);
                    boolean enabled = isUsable(provider, baseUrl, apiKey);
                    return new ResolvedConfig(enabled, provider, model, baseUrl, apiKey, "db");
                }
            }
        } catch (Exception e) {
            log.warn("Failed to read stored AI config, checking env fallback: {}", e.getMessage());
        }

        String envProvider = trim(env.apply("AI_PROVIDER")).toLowerCase(Locale.ROOT);
        String envKey = trim(env.apply("AI_API_KEY"));
        String envBaseUrl = trim(env.apply("AI_BASE_URL"));
        String envModel = trim(env.apply("AI_MODEL"));
        if (VALID_PROVIDERS.contains(envProvider)) {
            if (envModel.isEmpty()) envModel = DEFAULT_MODELS.get(envProvider);
            boolean enabled = isUsable(envProvider, envBaseUrl, envKey);
            return new ResolvedConfig(enabled, envProvider, envModel, envBaseUrl, envKey, "env");
        }
        return new ResolvedConfig(false, "", "", "", "", "none");
    }

    private String readStoredEncryptedKey() {
        try {
            var stored = configRepo.get(SINGLETON_KEY);
            if (stored.isPresent()) {
                return MAPPER.readTree(stored.get()).path("apiKey").asText("");
            }
        } catch (Exception ignored) {
            /* ignore */
        }
        return "";
    }

    private String safeDecrypt(String value) {
        try {
            return crypto.decrypt(value);
        } catch (Exception e) {
            log.warn("Failed to decrypt stored AI API key: {}", e.getMessage());
            return "";
        }
    }

    private static boolean isUsable(String provider, String baseUrl, String apiKey) {
        if ("openai_compatible".equals(provider)) {
            return !baseUrl.isEmpty();
        }
        return !apiKey.isEmpty();
    }

    static String validateBaseUrl(String raw) {
        try {
            URI u = URI.create(raw);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            if (host.isEmpty()) return "baseUrl must include a valid host";
            if ("https".equals(scheme)) return null;
            if ("http".equals(scheme)
                    && ("localhost".equals(host)
                            || "127.0.0.1".equals(host)
                            || "::1".equals(host)
                            || host.endsWith(".local"))) {
                return null;
            }
            return "baseUrl must use https:// (http:// is only allowed for localhost / .local)";
        } catch (Exception e) {
            return "Invalid baseUrl format";
        }
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}
