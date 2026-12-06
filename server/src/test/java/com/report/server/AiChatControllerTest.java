package com.report.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.report.server.auth.Principal;
import com.report.server.auth.RateLimiter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AiChatControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode sampleDefinition() {
        ObjectNode def = TemplateController.buildDefaultDefinition("t1", "請求書");
        ArrayNode pages = (ArrayNode) def.get("pages");
        ObjectNode page = pages.addObject();
        page.put("id", "p1");
        page.put("name", "ページ 1");
        page.put("width", 210);
        page.put("height", 297);
        ObjectNode sec = page.putArray("sections").addObject();
        sec.put("id", "sec-1");
        sec.put("sectionType", "body");
        sec.put("height", 297);
        ObjectNode el = sec.putArray("elements").addObject();
        el.put("id", "uuid-title-1");
        el.put("type", "text");
        el.put("content", "請求書");
        el.putObject("position").put("x", 10).put("y", 10);
        el.putObject("size").put("width", 60).put("height", 10);
        el.putObject("style").put("fontSize", 14);
        return def;
    }

    private static AiConfigController configuredOpenAi() {
        JsonBlobRepository repo = mock(JsonBlobRepository.class);
        when(repo.get("singleton")).thenReturn(Optional.empty());
        Map<String, String> env = Map.of("AI_PROVIDER", "openai", "AI_API_KEY", "sk-test");
        return new AiConfigController(repo, new SecretCrypto(null), env::get);
    }

    @Test
    void chat_returns503WhenAiNotConfigured() throws Exception {
        JsonBlobRepository cfgRepo = mock(JsonBlobRepository.class);
        when(cfgRepo.get("singleton")).thenReturn(Optional.empty());
        AiConfigController cfgCtrl =
                new AiConfigController(cfgRepo, new SecretCrypto(null), k -> null);
        AiChatController ctrl =
                new AiChatController(
                        cfgCtrl,
                        mock(JsonBlobRepository.class),
                        new LlmClient((u, h, b) -> new LlmClient.HttpResult(200, "{}")),
                        new RateLimiter(20, 60_000L));

        Context ctx = mock(Context.class);
        when(ctx.ip()).thenReturn("127.0.0.1");
        ctrl.chat(ctx);

        verify(ctx).status(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void chat_resolvesHandlesValidatesOpsAndReturnsPreviewDefinition() throws Exception {
        LlmClient mockLlm =
                new LlmClient(
                        (url, headers, body) -> {
                            assertTrue(url.endsWith("/v1/chat/completions"));
                            assertEquals("Bearer sk-test", headers.get("Authorization"));
                            String llmJson =
                                    """
                                    {
                                      "reply": "タイトルを太字・右揃えに変更しました。",
                                      "ops": [
                                        { "op": "updateElement", "elementId": "e1", "patch": { "style": { "fontWeight": "bold", "textAlign": "right" } } }
                                      ]
                                    }
                                    """;
                            ObjectNode openAiResp = MAPPER.createObjectNode();
                            openAiResp
                                    .putArray("choices")
                                    .addObject()
                                    .putObject("message")
                                    .put("content", llmJson);
                            return new LlmClient.HttpResult(200, openAiResp.toString());
                        });

        AiChatController ctrl =
                new AiChatController(
                        configuredOpenAi(),
                        mock(JsonBlobRepository.class),
                        mockLlm,
                        new RateLimiter(20, 60_000L));

        ObjectNode reqBody = MAPPER.createObjectNode();
        reqBody.put("message", "タイトルを太字・右揃えにして");
        reqBody.set("definition", sampleDefinition());
        reqBody.put("activePageIndex", 0);
        reqBody.putArray("selectedElementIds").add("uuid-title-1");

        Context ctx = mock(Context.class);
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("u1");
        when(ctx.attribute("principal")).thenReturn(principal);
        when(ctx.body()).thenReturn(reqBody.toString());

        ctrl.chat(ctx);

        var respCap = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(respCap.capture());
        JsonNode out = MAPPER.readTree(respCap.getValue());
        assertEquals("タイトルを太字・右揃えに変更しました。", out.path("reply").asText());
        assertEquals("uuid-title-1", out.path("ops").get(0).path("elementId").asText());
        assertTrue(out.path("preview").path("ok").asBoolean());
        assertEquals(1, out.path("preview").path("applied").size());
        JsonNode updatedEl =
                out.path("preview")
                        .path("definition")
                        .path("pages")
                        .get(0)
                        .path("sections")
                        .get(0)
                        .path("elements")
                        .get(0);
        assertEquals("bold", updatedEl.path("style").path("fontWeight").asText());
        assertEquals("right", updatedEl.path("style").path("textAlign").asText());
    }

    @Test
    void chat_selfRepairsInvalidRetiredElementTypeInOneRetry() throws Exception {
        AtomicInteger calls = new AtomicInteger(0);
        LlmClient mockLlm =
                new LlmClient(
                        (url, headers, body) -> {
                            int n = calls.incrementAndGet();
                            String content =
                                    n == 1
                                            ? "{\"reply\":\"追加\",\"ops\":[{\"op\":\"addElement\",\"element\":{\"type\":\"label\",\"content\":\"注記\",\"x\":10,\"y\":40}}]}"
                                            : "{\"reply\":\"注記テキストを追加しました。\",\"ops\":[{\"op\":\"addElement\",\"element\":{\"type\":\"text\",\"content\":\"注記\",\"x\":10,\"y\":40}}]}";
                            ObjectNode resp = MAPPER.createObjectNode();
                            resp.putArray("choices")
                                    .addObject()
                                    .putObject("message")
                                    .put("content", content);
                            return new LlmClient.HttpResult(200, resp.toString());
                        });

        AiChatController ctrl =
                new AiChatController(
                        configuredOpenAi(),
                        mock(JsonBlobRepository.class),
                        mockLlm,
                        new RateLimiter(20, 60_000L));

        ObjectNode reqBody = MAPPER.createObjectNode();
        reqBody.put("message", "注記を追加して");
        reqBody.set("definition", sampleDefinition());

        Context ctx = mock(Context.class);
        when(ctx.ip()).thenReturn("127.0.0.1");
        when(ctx.body()).thenReturn(reqBody.toString());

        ctrl.chat(ctx);

        assertEquals(2, calls.get(), "Should have retried once after invalid 'label' type");
        var respCap = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(respCap.capture());
        JsonNode out = MAPPER.readTree(respCap.getValue());
        assertTrue(out.path("preview").path("ok").asBoolean());
        assertEquals("text", out.path("ops").get(0).path("element").path("type").asText());
    }

    @Test
    void llmClient_supportsAnthropicAndGeminiWireFormats() throws Exception {
        LlmClient anthropic =
                new LlmClient(
                        (url, headers, body) -> {
                            assertEquals("sk-ant", headers.get("x-api-key"));
                            return new LlmClient.HttpResult(
                                    200,
                                    "{\"content\":[{\"type\":\"text\",\"text\":\"```json\\n{\\\"reply\\\":\\\"ok\\\",\\\"ops\\\":[]}\\n```\"}]}");
                        });
        String aRaw =
                anthropic.complete(
                        new AiConfigController.ResolvedConfig(
                                true, "anthropic", "claude-sonnet-4-5", "", "sk-ant", "db"),
                        "sys",
                        java.util.List.of(new LlmClient.ChatMessage("user", "hi")));
        assertEquals("ok", LlmClient.parseStructuredJson(aRaw).path("reply").asText());

        LlmClient gemini =
                new LlmClient(
                        (url, headers, body) -> {
                            assertEquals("AIza-key", headers.get("x-goog-api-key"));
                            assertTrue(url.contains(":generateContent"));
                            return new LlmClient.HttpResult(
                                    200,
                                    "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{\\\"reply\\\":\\\"gem\\\",\\\"ops\\\":[]}\"}]}}]}");
                        });
        String gRaw =
                gemini.complete(
                        new AiConfigController.ResolvedConfig(
                                true, "gemini", "gemini-2.5-flash", "", "AIza-key", "env"),
                        "sys",
                        java.util.List.of(new LlmClient.ChatMessage("user", "hi")));
        assertEquals("gem", LlmClient.parseStructuredJson(gRaw).path("reply").asText());
    }
}
