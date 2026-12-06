package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight zero-SDK LLM HTTP client for Phase 4 built-in AI chat.
 *
 * <p>Supports OpenAI, OpenAI-compatible gateways (Ollama/vLLM/LiteLLM/Azure), Anthropic Messages
 * API, and Google Gemini generateContent API using Java 21's built-in {@link HttpClient}.
 */
public final class LlmClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(45);

    public record ChatMessage(String role, String content) {}

    public record HttpResult(int status, String body) {}

    @FunctionalInterface
    public interface HttpTransport {
        HttpResult post(String url, Map<String, String> headers, String jsonBody)
                throws IOException, InterruptedException;
    }

    private final HttpTransport transport;

    public LlmClient() {
        HttpClient client = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();
        this.transport =
                (url, headers, jsonBody) -> {
                    HttpRequest.Builder req =
                            HttpRequest.newBuilder(URI.create(url))
                                    .timeout(REQUEST_TIMEOUT)
                                    .header("Content-Type", "application/json")
                                    .POST(
                                            HttpRequest.BodyPublishers.ofString(
                                                    jsonBody, StandardCharsets.UTF_8));
                    headers.forEach(req::header);
                    HttpResponse<String> res =
                            client.send(req.build(), HttpResponse.BodyHandlers.ofString());
                    return new HttpResult(res.statusCode(), res.body());
                };
    }

    /** Package-private constructor for unit tests. */
    LlmClient(HttpTransport transport) {
        this.transport = transport;
    }

    /**
     * Send a structured chat completion request and return the raw assistant text payload (expected
     * to be JSON with {@code { reply, ops }}).
     */
    public String complete(
            AiConfigController.ResolvedConfig cfg, String systemPrompt, List<ChatMessage> messages)
            throws IOException, InterruptedException {
        return switch (cfg.provider()) {
            case "openai", "openai_compatible" -> completeOpenAi(cfg, systemPrompt, messages);
            case "anthropic" -> completeAnthropic(cfg, systemPrompt, messages);
            case "gemini" -> completeGemini(cfg, systemPrompt, messages);
            default -> throw new IOException("Unsupported AI provider: " + cfg.provider());
        };
    }

    private String completeOpenAi(
            AiConfigController.ResolvedConfig cfg, String systemPrompt, List<ChatMessage> messages)
            throws IOException, InterruptedException {
        String base =
                cfg.baseUrl().isEmpty()
                        ? "https://api.openai.com"
                        : cfg.baseUrl().replaceAll("/+$", "");
        String url =
                base.endsWith("/v1") ? base + "/chat/completions" : base + "/v1/chat/completions";

        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("model", cfg.model());
        payload.put("temperature", 0.2);
        payload.putObject("response_format").put("type", "json_object");

        ArrayNode msgs = payload.putArray("messages");
        msgs.addObject().put("role", "system").put("content", systemPrompt);
        for (ChatMessage m : messages) {
            msgs.addObject().put("role", m.role()).put("content", m.content());
        }

        Map<String, String> headers = new LinkedHashMap<>();
        if (cfg.hasApiKey()) headers.put("Authorization", "Bearer " + cfg.apiKey());

        HttpResult res = transport.post(url, headers, MAPPER.writeValueAsString(payload));
        if (res.status() < 200 || res.status() >= 300) {
            throw new IOException(
                    "LLM provider returned HTTP " + res.status() + ": " + truncate(res.body()));
        }
        JsonNode root = MAPPER.readTree(res.body());
        String content = root.path("choices").path(0).path("message").path("content").asText("");
        if (content.isBlank()) throw new IOException("LLM returned an empty response");
        return content;
    }

    private String completeAnthropic(
            AiConfigController.ResolvedConfig cfg, String systemPrompt, List<ChatMessage> messages)
            throws IOException, InterruptedException {
        String base =
                cfg.baseUrl().isEmpty()
                        ? "https://api.anthropic.com"
                        : cfg.baseUrl().replaceAll("/+$", "");
        String url = base + "/v1/messages";

        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("model", cfg.model());
        payload.put("max_tokens", 4096);
        payload.put("temperature", 0.2);
        payload.put("system", systemPrompt);
        ArrayNode msgs = payload.putArray("messages");
        for (ChatMessage m : messages) {
            String role = "assistant".equals(m.role()) ? "assistant" : "user";
            msgs.addObject().put("role", role).put("content", m.content());
        }

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-api-key", cfg.apiKey());
        headers.put("anthropic-version", "2023-06-01");

        HttpResult res = transport.post(url, headers, MAPPER.writeValueAsString(payload));
        if (res.status() < 200 || res.status() >= 300) {
            throw new IOException(
                    "Anthropic returned HTTP " + res.status() + ": " + truncate(res.body()));
        }
        JsonNode root = MAPPER.readTree(res.body());
        JsonNode contentArr = root.path("content");
        if (contentArr.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode block : contentArr) {
                if ("text".equals(block.path("type").asText(""))) {
                    sb.append(block.path("text").asText(""));
                }
            }
            if (!sb.isEmpty()) return sb.toString();
        }
        throw new IOException("Anthropic returned an empty response");
    }

    private String completeGemini(
            AiConfigController.ResolvedConfig cfg, String systemPrompt, List<ChatMessage> messages)
            throws IOException, InterruptedException {
        String base =
                cfg.baseUrl().isEmpty()
                        ? "https://generativelanguage.googleapis.com"
                        : cfg.baseUrl().replaceAll("/+$", "");
        String encodedModel = URLEncoder.encode(cfg.model(), StandardCharsets.UTF_8);
        String url = base + "/v1beta/models/" + encodedModel + ":generateContent";

        ObjectNode payload = MAPPER.createObjectNode();
        ObjectNode sysInstr = payload.putObject("systemInstruction");
        sysInstr.putArray("parts").addObject().put("text", systemPrompt);

        ArrayNode contents = payload.putArray("contents");
        for (ChatMessage m : messages) {
            String role = "assistant".equals(m.role()) ? "model" : "user";
            ObjectNode c = contents.addObject();
            c.put("role", role);
            c.putArray("parts").addObject().put("text", m.content());
        }

        ObjectNode genCfg = payload.putObject("generationConfig");
        genCfg.put("temperature", 0.2);
        genCfg.put("responseMimeType", "application/json");

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("x-goog-api-key", cfg.apiKey());

        HttpResult res = transport.post(url, headers, MAPPER.writeValueAsString(payload));
        if (res.status() < 200 || res.status() >= 300) {
            throw new IOException(
                    "Gemini returned HTTP " + res.status() + ": " + truncate(res.body()));
        }
        JsonNode root = MAPPER.readTree(res.body());
        String text =
                root.path("candidates")
                        .path(0)
                        .path("content")
                        .path("parts")
                        .path(0)
                        .path("text")
                        .asText("");
        if (text.isBlank()) throw new IOException("Gemini returned an empty response");
        return text;
    }

    /** Extract a JSON object from an LLM response (strips optional ```json ... ``` fences). */
    public static JsonNode parseStructuredJson(String raw) throws IOException {
        if (raw == null || raw.isBlank()) throw new IOException("Empty LLM response");
        String trimmed = raw.trim();
        if (trimmed.startsWith("```")) {
            int firstNl = trimmed.indexOf('\n');
            if (firstNl > 0) trimmed = trimmed.substring(firstNl + 1);
            int closing = trimmed.lastIndexOf("```");
            if (closing >= 0) trimmed = trimmed.substring(0, closing);
            trimmed = trimmed.trim();
        }
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            trimmed = trimmed.substring(start, end + 1);
        }
        return MAPPER.readTree(trimmed);
    }

    private static String truncate(String s) {
        if (s == null) return "";
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }
}
