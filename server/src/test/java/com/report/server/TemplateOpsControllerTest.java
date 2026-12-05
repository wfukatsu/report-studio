package com.report.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.report.server.auth.Principal;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TemplateOpsControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long INITIAL_TS = 1_700_000_000_000L;
    private static final String INITIAL_ISO = Instant.ofEpochMilli(INITIAL_TS).toString();

    private JsonBlobRepository definitionsRepo;
    private VersionController versionCtrl;
    private TemplateOpsController controller;
    private Context ctx;

    @BeforeEach
    void setUp() {
        definitionsRepo = mock(JsonBlobRepository.class);
        versionCtrl = mock(VersionController.class);
        controller = new TemplateOpsController(definitionsRepo, versionCtrl);
        ctx = mock(Context.class);
        when(ctx.pathParam("id")).thenReturn("t1");
    }

    private static String sampleEnvelope(String owner, String visibility) throws Exception {
        ObjectNode def = TemplateController.buildDefaultDefinition("t1", "請求書");
        ArrayNode pages = (ArrayNode) def.get("pages");
        ObjectNode page = pages.addObject();
        page.put("id", "p1");
        page.put("name", "ページ 1");
        page.put("width", 210);
        page.put("height", 297);
        ArrayNode sections = page.putArray("sections");
        ObjectNode body = sections.addObject();
        body.put("id", "sec-body");
        body.put("sectionType", "body");
        body.put("height", 297);
        ArrayNode elements = body.putArray("elements");
        ObjectNode el = elements.addObject();
        el.put("id", "el-1");
        el.put("type", "text");
        el.put("name", "タイトル");
        el.put("content", "{{customer.name}}様");
        el.putObject("position").put("x", 10).put("y", 12);
        el.putObject("size").put("width", 80).put("height", 10);
        el.putObject("style").put("fontSize", 14);

        ObjectNode schema = def.putObject("schema");
        ArrayNode groups = schema.putArray("groups");
        ObjectNode g = groups.addObject();
        g.put("id", "g1");
        g.put("dataKey", "customer");
        g.put("label", "顧客");
        g.put("role", "header");
        ArrayNode fields = g.putArray("fields");
        ObjectNode f = fields.addObject();
        f.put("id", "f1");
        f.put("key", "name");
        f.put("label", "顧客名");
        f.put("type", "string");

        ObjectNode env =
                TemplateController.buildEnvelope("t1", "請求書", 1_600_000_000_000L, INITIAL_TS, def);
        if (owner != null) env.put("created_by", owner);
        env.put("visibility", visibility);
        return MAPPER.writeValueAsString(env);
    }

    // ── outline ───────────────────────────────────────────────────────────────

    @Test
    void outline_returnsCompactProjectionWithHandles() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope("u1", "private")));
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("u1");
        when(ctx.attribute("principal")).thenReturn(principal);

        controller.outline(ctx);

        var captor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(captor.capture());
        JsonNode out = MAPPER.readTree(captor.getValue());
        assertEquals("t1", out.path("id").asText());
        assertEquals("A4P", out.path("paper").asText());
        assertEquals(1, out.path("pageCount").asInt());
        assertEquals(1, out.path("elements").path("total").asInt());
        assertEquals(1, out.path("elements").path("bound").asInt());
        assertEquals("el-1", out.path("handleMap").path("e1").asText());
        JsonNode entry = out.path("groups").get(0).path("entries").get(0);
        assertEquals("e1", entry.path("handle").asText());
        assertEquals("10,12,80,10", entry.path("rect").asText());
        assertEquals("customer.name", entry.path("bind").asText());
    }

    @Test
    void outline_allowsSharedTemplateReadByOtherUser() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope("owner", "shared")));
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("other");
        when(ctx.attribute("principal")).thenReturn(principal);

        controller.outline(ctx);

        verify(ctx).contentType("application/json");
    }

    @Test
    void outline_returns404ForPrivateTemplateOfOtherUser() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope("owner", "private")));
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("other");
        when(ctx.attribute("principal")).thenReturn(principal);

        controller.outline(ctx);

        verify(ctx).status(HttpStatus.NOT_FOUND);
    }

    @Test
    void outline_rejectsNegativePageFilter() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope(null, "private")));
        when(ctx.queryParam("page")).thenReturn("-1");

        controller.outline(ctx);

        verify(ctx).status(HttpStatus.BAD_REQUEST);
    }

    // ── patchOps ──────────────────────────────────────────────────────────────

    @Test
    void patchOps_appliesMultipleOpsAndAutoSnapshots() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope("u1", "private")));
        when(versionCtrl.createSnapshot(eq("t1"), any())).thenReturn("ver-123");
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("u1");
        when(ctx.attribute("principal")).thenReturn(principal);
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "expectedUpdatedAt": "%s",
                          "ops": [
                            { "op": "addElement", "pageIndex": 0, "sectionType": "body", "element": { "id": "el-2", "type": "dataField", "x": 15, "y": 30, "width": 50, "height": 8, "fieldKey": "customer.name" } },
                            { "op": "updateElement", "elementId": "el-1", "patch": { "style": { "fontWeight": "bold" } } },
                            { "op": "moveElement", "elementId": "el-1", "x": 20, "y": 25 },
                            { "op": "resizeElement", "elementId": "el-2", "width": 70, "height": 12 },
                            { "op": "setSchemaGroup", "dataKey": "items", "role": "detail", "label": "明細" },
                            { "op": "setSchemaField", "dataKey": "items", "fieldKey": "amount", "type": "number", "label": "金額" },
                            { "op": "setRule", "kind": "calculation", "ruleId": "r1", "key": "total", "expression": "sum(items, 'amount')" },
                            { "op": "setVariant", "variant": { "id": "v-copy", "name": "顧客控" } },
                            { "op": "addPage", "preset": "A4L", "name": "別紙" },
                            { "op": "setPointer", "pointer": "/metadata/documentName", "value": "請求書 v2" }
                          ]
                        }
                        """
                                .formatted(INITIAL_ISO));

        controller.patchOps(ctx);

        verify(versionCtrl).createSnapshot(eq("t1"), any());
        var savedCaptor = ArgumentCaptor.forClass(String.class);
        verify(definitionsRepo).put(eq("t1"), savedCaptor.capture());

        JsonNode savedEnv = MAPPER.readTree(savedCaptor.getValue());
        assertEquals("請求書 v2", savedEnv.path("name").asText());
        assertEquals(2, savedEnv.path("definition").path("pages").size());
        assertEquals(2, savedEnv.path("definition").path("schema").path("groups").size());
        assertEquals(1, savedEnv.path("definition").path("calculationRules").size());
        assertEquals(1, savedEnv.path("definition").path("outputVariants").size());

        // Verify shallow merge preserved fontSize while adding fontWeight
        JsonNode el1 =
                savedEnv.path("definition")
                        .path("pages")
                        .get(0)
                        .path("sections")
                        .get(0)
                        .path("elements")
                        .get(0);
        assertEquals(14, el1.path("style").path("fontSize").asInt());
        assertEquals("bold", el1.path("style").path("fontWeight").asText());
        assertEquals(20.0, el1.path("position").path("x").asDouble());

        var respCaptor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(respCaptor.capture());
        JsonNode resp = MAPPER.readTree(respCaptor.getValue());
        assertEquals("ver-123", resp.path("snapshotVersionId").asText());
        assertEquals(10, resp.path("applied").size());
        assertFalse(resp.path("dryRun").asBoolean());
        assertFalse(resp.has("definition"));
    }

    @Test
    void patchOps_dryRunDoesNotPersistAndSupportsIncludeDefinition() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope(null, "private")));
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "dryRun": true,
                          "includeDefinition": true,
                          "ops": [
                            { "op": "removeElement", "elementId": "el-1" }
                          ]
                        }
                        """);

        controller.patchOps(ctx);

        verify(definitionsRepo, never()).put(any(), any());
        verify(versionCtrl, never()).createSnapshot(any(), any());

        var respCaptor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(respCaptor.capture());
        JsonNode resp = MAPPER.readTree(respCaptor.getValue());
        assertTrue(resp.path("dryRun").asBoolean());
        assertTrue(resp.path("snapshotVersionId").isNull());
        assertTrue(resp.has("definition"));
        assertEquals(
                0,
                resp.path("definition")
                        .path("pages")
                        .get(0)
                        .path("sections")
                        .get(0)
                        .path("elements")
                        .size());
    }

    @Test
    void patchOps_returns409OnVersionConflict() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope(null, "private")));
        when(ctx.header("If-Match")).thenReturn("\"2020-01-01T00:00:00Z\"");
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "ops": [ { "op": "removeElement", "elementId": "el-1" } ]
                        }
                        """);

        controller.patchOps(ctx);

        verify(ctx).status(HttpStatus.CONFLICT);
        verify(definitionsRepo, never()).put(any(), any());
    }

    @Test
    void patchOps_rejectsRetiredElementTypeAndDeepFieldKeyAndPageElements() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope(null, "private")));

        // 1. Retired element type
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "ops": [
                            { "op": "addElement", "element": { "type": "label", "x": 0, "y": 0 } }
                          ]
                        }
                        """);
        controller.patchOps(ctx);
        verify(ctx).status(HttpStatus.BAD_REQUEST);
        verify(definitionsRepo, never()).put(any(), any());

        // 2. 3-level fieldKey
        reset(ctx);
        when(ctx.pathParam("id")).thenReturn("t1");
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "ops": [
                            { "op": "updateElement", "elementId": "el-1", "patch": { "fieldKey": "a.b.c" } }
                          ]
                        }
                        """);
        controller.patchOps(ctx);
        verify(ctx).status(HttpStatus.BAD_REQUEST);

        // 3. Deprecated page.elements via setPointer
        reset(ctx);
        when(ctx.pathParam("id")).thenReturn("t1");
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "ops": [
                            { "op": "setPointer", "pointer": "/pages/0/elements", "value": [{"id":"x","type":"text"}] }
                          ]
                        }
                        """);
        controller.patchOps(ctx);
        verify(ctx).status(HttpStatus.BAD_REQUEST);
    }

    @Test
    void patchOps_emitsWarningOnUnknownSchemaKey() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope(null, "private")));
        when(ctx.body())
                .thenReturn(
                        """
                        {
                          "dryRun": true,
                          "ops": [
                            { "op": "setSchemaField", "dataKey": "customer", "fieldKey": "name", "patch": { "extraUnknown": true } }
                          ]
                        }
                        """);

        controller.patchOps(ctx);

        var respCaptor = ArgumentCaptor.forClass(String.class);
        verify(ctx).result(respCaptor.capture());
        JsonNode resp = MAPPER.readTree(respCaptor.getValue());
        assertEquals(1, resp.path("warnings").size());
        assertTrue(resp.path("warnings").get(0).asText().contains("extraUnknown"));
    }

    @Test
    void patchOps_returns404ForNonOwner() throws Exception {
        when(definitionsRepo.get("t1")).thenReturn(Optional.of(sampleEnvelope("owner", "shared")));
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("other");
        when(ctx.attribute("principal")).thenReturn(principal);
        when(ctx.body())
                .thenReturn("{\"ops\":[{\"op\":\"removeElement\",\"elementId\":\"el-1\"}]}");

        controller.patchOps(ctx);

        verify(ctx).status(HttpStatus.NOT_FOUND);
        verify(definitionsRepo, never()).put(any(), any());
    }
}
