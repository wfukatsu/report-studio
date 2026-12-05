package com.report.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.report.server.auth.AuthController;
import com.report.server.auth.Principal;
import com.report.server.auth.UserRecord;
import com.report.server.auth.UserRepository;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;

/** Unit tests for Phase 2 scoped PATs and AI actor audit metadata. */
class TokenScopeTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void validateRequested_acceptsValidAndDeduplicates() {
        List<String> out =
                TokenScope.validateRequested(
                        List.of("templates:read", "render:execute", "templates:read"));
        assertEquals(List.of("templates:read", "render:execute"), out);
    }

    @Test
    void validateRequested_rejectsEmptyAndUnknown() {
        assertThrows(IllegalArgumentException.class, () -> TokenScope.validateRequested(List.of()));
        assertThrows(
                IllegalArgumentException.class,
                () -> TokenScope.validateRequested(List.of("admin")));
        assertThrows(
                IllegalArgumentException.class,
                () -> TokenScope.validateRequested(List.of("templates:read", "bogus:scope")));
    }

    @Test
    void requiredScope_mapsAllRouteFamiliesCorrectly() {
        assertNull(TokenScope.requiredScope("GET", "/api/v1/health"));
        assertNull(TokenScope.requiredScope("POST", "/api/v1/auth/login"));
        assertNull(TokenScope.requiredScope("POST", "/api/v1/public/forms/f1/submit"));

        assertEquals(TokenScope.ADMIN_ONLY, TokenScope.requiredScope("GET", "/api/v1/admin/users"));
        assertNotNull(
                TokenScope.missingScope(
                        "GET", "/api/v1/admin/users", Set.copyOf(TokenScope.ALL_SCOPES)),
                "PATs must never access /api/v1/admin/*");

        assertEquals(
                TokenScope.TEMPLATES_READ, TokenScope.requiredScope("GET", "/api/v2/templates"));
        assertEquals(
                TokenScope.TEMPLATES_READ,
                TokenScope.requiredScope("GET", "/api/v2/templates/t1/outline"));
        assertEquals(
                TokenScope.TEMPLATES_WRITE,
                TokenScope.requiredScope("PATCH", "/api/v2/templates/t1/ops"));
        assertEquals(
                TokenScope.TEMPLATES_DELETE,
                TokenScope.requiredScope("DELETE", "/api/v2/templates/t1"));

        assertEquals(
                TokenScope.RENDER_EXECUTE,
                TokenScope.requiredScope("POST", "/api/v2/templates/t1/render-preview"));
        assertEquals(
                TokenScope.RENDER_EXECUTE,
                TokenScope.requiredScope("POST", "/api/v2/templates/t1/pdf"));
        assertEquals(
                TokenScope.RENDER_EXECUTE,
                TokenScope.requiredScope("POST", "/api/v2/excel/generate"));
        assertEquals(
                TokenScope.RENDER_EXECUTE,
                TokenScope.requiredScope("POST", "/api/v2/pdf-jobs/batch"));

        assertEquals(
                TokenScope.TEMPLATES_READ,
                TokenScope.requiredScope("GET", "/api/v2/templates/t1/responses"));
        assertEquals(
                TokenScope.RESPONSES_WRITE,
                TokenScope.requiredScope("PATCH", "/api/v2/templates/t1/responses/r1/status"));

        assertEquals(
                TokenScope.DB_READ, TokenScope.requiredScope("GET", "/api/v2/scalardb/catalog"));
        assertEquals(
                TokenScope.DB_READ,
                TokenScope.requiredScope("POST", "/api/v2/templates/t1/resolve-bindings"));
        assertEquals(
                TokenScope.DB_WRITE,
                TokenScope.requiredScope("POST", "/api/v2/scalardb/tables/ns/t/rows"));
    }

    @Test
    void apiTokenController_persistsScopesAndSetsContextAttributesOnBearer() throws Exception {
        AuthController authCtrl = mock(AuthController.class);
        UserRepository userRepo = mock(UserRepository.class);
        JsonBlobRepository tokenRepo = mock(JsonBlobRepository.class);
        ApiTokenController ctrl = new ApiTokenController(authCtrl, userRepo, tokenRepo);

        Context createCtx = mock(Context.class);
        when(authCtrl.resolveFromRequest(createCtx))
                .thenReturn(new Principal("u1", "User 1", Set.of("user")));
        when(createCtx.body())
                .thenReturn(
                        "{\"label\":\"claude-desktop\",\"scopes\":[\"templates:read\",\"render:execute\"]}");

        ctrl.create(createCtx);

        var idCap = ArgumentCaptor.forClass(String.class);
        var jsonCap = ArgumentCaptor.forClass(String.class);
        verify(tokenRepo).put(idCap.capture(), jsonCap.capture(), eq("u1"));
        JsonNode stored = MAPPER.readTree(jsonCap.getValue());
        assertEquals(2, stored.path("scopes").size());
        assertEquals("templates:read", stored.path("scopes").get(0).asText());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> respCap = ArgumentCaptor.forClass(Map.class);
        verify(createCtx).json(respCap.capture());
        String plaintext = (String) respCap.getValue().get("token");
        assertEquals(List.of("templates:read", "render:execute"), respCap.getValue().get("scopes"));

        // Verify resolveFromBearer populates tokenScopes and actorToken attributes
        when(tokenRepo.get(idCap.getValue())).thenReturn(Optional.of(jsonCap.getValue()));
        when(userRepo.findById("u1"))
                .thenReturn(Optional.of(new UserRecord("u1", "User 1", "hash", Set.of("user"))));
        Context bearerCtx = mock(Context.class);
        when(bearerCtx.header("Authorization")).thenReturn("Bearer " + plaintext);

        Principal p = ctrl.resolveFromBearer(bearerCtx);
        assertEquals("u1", p.userId());
        verify(bearerCtx).attribute("tokenScopes", Set.of("templates:read", "render:execute"));
        verify(bearerCtx).attribute("actorToken", "claude-desktop");
    }

    @Test
    void apiTokenController_rejectsInvalidScopeWith400() {
        AuthController authCtrl = mock(AuthController.class);
        UserRepository userRepo = mock(UserRepository.class);
        JsonBlobRepository tokenRepo = mock(JsonBlobRepository.class);
        ApiTokenController ctrl = new ApiTokenController(authCtrl, userRepo, tokenRepo);

        Context ctx = mock(Context.class);
        when(authCtrl.resolveFromRequest(ctx))
                .thenReturn(new Principal("u1", "User 1", Set.of("user")));
        when(ctx.body()).thenReturn("{\"label\":\"bad\",\"scopes\":[\"admin\"]}");

        ctrl.create(ctx);

        verify(ctx).status(HttpStatus.BAD_REQUEST);
        verify(tokenRepo, never()).put(any(), any(), any());
    }

    @Test
    void statusAuditRepository_recordsViaTokenFromMdc() {
        JsonBlobRepository repo = mock(JsonBlobRepository.class);
        StatusAuditRepository audit = new StatusAuditRepository(repo);

        MDC.put("actorToken", "claude-mcp");
        try {
            audit.append("r1", "t1", "draft", "issued", "u1");
        } finally {
            MDC.remove("actorToken");
        }

        var jsonCap = ArgumentCaptor.forClass(String.class);
        verify(repo).put(anyString(), jsonCap.capture(), eq("r1"));
        when(repo.listByGroupKey("r1")).thenReturn(List.of(jsonCap.getValue()));

        var entries = audit.listForResponse("r1");
        assertEquals(1, entries.size());
        assertEquals("claude-mcp", entries.get(0).get("viaToken"));
    }
}
