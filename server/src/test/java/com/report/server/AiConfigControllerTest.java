package com.report.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AiConfigControllerTest {

    private static SecretCrypto testCrypto() {
        byte[] key = new byte[32];
        for (int i = 0; i < 32; i++) key[i] = (byte) (i + 1);
        return new SecretCrypto(Base64.getEncoder().encodeToString(key));
    }

    @Test
    void putAdminConfig_encryptsApiKeyAndNeverReturnsPlaintext() {
        JsonBlobRepository repo = mock(JsonBlobRepository.class);
        SecretCrypto crypto = testCrypto();
        var env = Map.<String, String>of();
        AiConfigController ctrl = new AiConfigController(repo, crypto, env::get);

        Context ctx = mock(Context.class);
        when(ctx.body())
                .thenReturn(
                        "{\"provider\":\"openai\",\"model\":\"gpt-4.1-mini\",\"apiKey\":\"sk-secret-1234\"}");
        when(repo.get("singleton")).thenReturn(Optional.empty());

        var storedJson = ArgumentCaptor.forClass(String.class);
        doAnswer(
                        inv -> {
                            when(repo.get("singleton")).thenReturn(Optional.of(inv.getArgument(1)));
                            return null;
                        })
                .when(repo)
                .put(eq("singleton"), storedJson.capture());

        ctrl.putAdminConfig(ctx);

        assertFalse(
                storedJson.getValue().contains("sk-secret-1234"),
                "API key must be encrypted at rest");
        assertTrue(storedJson.getValue().contains("enc:v1:"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> resp = ArgumentCaptor.forClass(Map.class);
        verify(ctx).json(resp.capture());
        assertEquals(true, resp.getValue().get("enabled"));
        assertEquals("openai", resp.getValue().get("provider"));
        assertEquals(true, resp.getValue().get("hasApiKey"));
        assertFalse(resp.getValue().containsKey("apiKey"));

        // Resolved internal config decrypts properly
        var resolved = ctrl.resolve();
        assertEquals("sk-secret-1234", resolved.apiKey());
        assertEquals("db", resolved.source());
    }

    @Test
    void resolve_fallsBackToEnvironmentVariables() {
        JsonBlobRepository repo = mock(JsonBlobRepository.class);
        when(repo.get("singleton")).thenReturn(Optional.empty());
        Map<String, String> env =
                Map.of(
                        "AI_PROVIDER", "gemini",
                        "AI_API_KEY", "AIza-test",
                        "AI_MODEL", "gemini-2.5-flash");
        AiConfigController ctrl = new AiConfigController(repo, testCrypto(), env::get);

        var cfg = ctrl.resolve();
        assertTrue(cfg.enabled());
        assertEquals("gemini", cfg.provider());
        assertEquals("gemini-2.5-flash", cfg.model());
        assertEquals("AIza-test", cfg.apiKey());
        assertEquals("env", cfg.source());
    }

    @Test
    void putAdminConfig_validatesProviderAndBaseUrl() {
        JsonBlobRepository repo = mock(JsonBlobRepository.class);
        AiConfigController ctrl = new AiConfigController(repo, testCrypto(), k -> null);

        Context ctx1 = mock(Context.class);
        when(ctx1.body()).thenReturn("{\"provider\":\"unknown\"}");
        ctrl.putAdminConfig(ctx1);
        verify(ctx1).status(HttpStatus.BAD_REQUEST);

        Context ctx2 = mock(Context.class);
        when(ctx2.body())
                .thenReturn(
                        "{\"provider\":\"openai_compatible\",\"baseUrl\":\"http://169.254.169.254\"}");
        ctrl.putAdminConfig(ctx2);
        verify(ctx2).status(HttpStatus.BAD_REQUEST);

        // Localhost http:// is allowed for Ollama/local LLMs
        assertNull(AiConfigController.validateBaseUrl("http://localhost:11434"));
        assertNull(AiConfigController.validateBaseUrl("https://llm.example.com/v1"));
    }
}
