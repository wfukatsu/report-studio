package com.report.server;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.report.server.auth.Principal;
import com.report.server.auth.RateLimiter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RenderPreviewControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonBlobRepository definitionsRepo;
    private ExecutorService executor;
    private RenderPreviewController controller;
    private Context ctx;

    @BeforeEach
    void setUp() {
        definitionsRepo = mock(JsonBlobRepository.class);
        executor = Executors.newSingleThreadExecutor();
        controller =
                new RenderPreviewController(
                        definitionsRepo, executor, new RateLimiter(10, 60_000L));
        ctx = mock(Context.class);
        when(ctx.pathParam("id")).thenReturn("t1");
        when(ctx.ip()).thenReturn("127.0.0.1");
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    private static String minimalRenderableEnvelope(String owner, String visibility)
            throws Exception {
        ObjectNode def = TemplateController.buildDefaultDefinition("t1", "Preview Test");
        ArrayNode pages = (ArrayNode) def.get("pages");
        ObjectNode page = pages.addObject();
        page.put("id", "p1");
        page.put("name", "Page 1");
        page.put("width", 210);
        page.put("height", 297);
        ArrayNode sections = page.putArray("sections");
        ObjectNode body = sections.addObject();
        body.put("id", "s1");
        body.put("sectionType", "body");
        body.put("height", 297);
        ArrayNode elements = body.putArray("elements");
        ObjectNode text = elements.addObject();
        text.put("id", "e1");
        text.put("type", "text");
        text.put("content", "Hello {{customer.name}}");
        text.putObject("position").put("x", 15).put("y", 15);
        text.putObject("size").put("width", 80).put("height", 12);
        text.putObject("style").put("fontSize", 12);

        ArrayNode variants = (ArrayNode) def.get("outputVariants");
        variants.addObject().put("id", "v-mask").put("name", "Masked");

        ObjectNode env = TemplateController.buildEnvelope("t1", "Preview Test", 1000L, 2000L, def);
        if (owner != null) env.put("created_by", owner);
        env.put("visibility", visibility);
        return MAPPER.writeValueAsString(env);
    }

    @Test
    void renderPreview_returnsJpegAndHeadersByDefault() throws Exception {
        when(definitionsRepo.get("t1"))
                .thenReturn(Optional.of(minimalRenderableEnvelope("u1", "private")));
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("u1");
        when(ctx.attribute("principal")).thenReturn(principal);
        when(ctx.body()).thenReturn("{\"data\":{\"customer\":{\"name\":\"ACME\"}},\"dpi\":96}");

        controller.renderPreview(ctx);

        verify(ctx).contentType("image/jpeg");
        verify(ctx).header("X-Total-Pages", "1");
        verify(ctx).header("X-Page-Number", "1");
        verify(ctx).header("Cache-Control", "no-store");
        var bytesCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(ctx).result(bytesCaptor.capture());
        byte[] img = bytesCaptor.getValue();
        assertTrue(img.length > 100, "JPEG image should be non-empty");
        // JPEG magic bytes FF D8
        assertEquals((byte) 0xFF, img[0]);
        assertEquals((byte) 0xD8, img[1]);
    }

    @Test
    void renderPreview_supportsPngAndVariant() throws Exception {
        when(definitionsRepo.get("t1"))
                .thenReturn(Optional.of(minimalRenderableEnvelope(null, "private")));
        when(ctx.body()).thenReturn("{\"variantId\":\"v-mask\",\"format\":\"png\",\"dpi\":72}");

        controller.renderPreview(ctx);

        verify(ctx).contentType("image/png");
        var bytesCaptor = ArgumentCaptor.forClass(byte[].class);
        verify(ctx).result(bytesCaptor.capture());
        byte[] img = bytesCaptor.getValue();
        // PNG magic bytes 89 50 4E 47
        assertEquals((byte) 0x89, img[0]);
        assertEquals((byte) 0x50, img[1]);
    }

    @Test
    void renderPreview_returns400ForPageOutOfRange() throws Exception {
        when(definitionsRepo.get("t1"))
                .thenReturn(Optional.of(minimalRenderableEnvelope(null, "private")));
        when(ctx.body()).thenReturn("{\"page\":5,\"dpi\":72}");

        controller.renderPreview(ctx);

        verify(ctx).status(HttpStatus.BAD_REQUEST);
    }

    @Test
    void renderPreview_returns400ForInvalidDpiFormatOrUnknownVariant() throws Exception {
        when(definitionsRepo.get("t1"))
                .thenReturn(Optional.of(minimalRenderableEnvelope(null, "private")));

        when(ctx.body()).thenReturn("{\"dpi\":300}");
        controller.renderPreview(ctx);
        verify(ctx).status(HttpStatus.BAD_REQUEST);

        reset(ctx);
        when(ctx.pathParam("id")).thenReturn("t1");
        when(ctx.ip()).thenReturn("127.0.0.1");
        when(ctx.body()).thenReturn("{\"format\":\"webp\"}");
        controller.renderPreview(ctx);
        verify(ctx).status(HttpStatus.BAD_REQUEST);

        reset(ctx);
        when(ctx.pathParam("id")).thenReturn("t1");
        when(ctx.ip()).thenReturn("127.0.0.1");
        when(ctx.body()).thenReturn("{\"variantId\":\"nonexistent\"}");
        controller.renderPreview(ctx);
        verify(ctx).status(HttpStatus.BAD_REQUEST);
    }

    @Test
    void renderPreview_enforcesRateLimit() throws Exception {
        var tightController =
                new RenderPreviewController(definitionsRepo, executor, new RateLimiter(1, 60_000L));
        when(definitionsRepo.get("t1"))
                .thenReturn(Optional.of(minimalRenderableEnvelope(null, "private")));
        when(ctx.body()).thenReturn("{\"dpi\":72}");

        tightController.renderPreview(ctx);
        tightController.renderPreview(ctx);

        verify(ctx).status(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void renderPreview_returns404ForOtherUsersPrivateTemplate() throws Exception {
        when(definitionsRepo.get("t1"))
                .thenReturn(Optional.of(minimalRenderableEnvelope("owner", "private")));
        var principal = mock(Principal.class);
        when(principal.userId()).thenReturn("other");
        when(ctx.attribute("principal")).thenReturn(principal);

        controller.renderPreview(ctx);

        verify(ctx).status(HttpStatus.NOT_FOUND);
    }
}
