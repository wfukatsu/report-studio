package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.report.server.auth.Principal;
import com.report.server.auth.RateLimiter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles {@code POST /api/v2/templates/{id}/render-preview}.
 *
 * <p>Renders a V2 template with optional live data and output variant to PDF, then rasterizes the
 * requested 1-based page as JPEG or PNG so AI agents (and visual verification workflows) can
 * inspect actual rendered output for clipping, overlap, blank pages, or variant masking.
 */
public final class RenderPreviewController {

    private static final Logger log = LoggerFactory.getLogger(RenderPreviewController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final int TIMEOUT_SECONDS = 30;
    static final int MIN_DPI = 72;
    static final int MAX_DPI = 200;
    static final int DEFAULT_DPI = 150;
    private static final float JPEG_QUALITY = 0.85f;

    private final JsonBlobRepository definitionsRepo;
    private final ExecutorService pdfExecutor;
    private final RateLimiter rateLimiter;

    public RenderPreviewController(
            JsonBlobRepository definitionsRepo,
            ExecutorService pdfExecutor,
            RateLimiter rateLimiter) {
        this.definitionsRepo = definitionsRepo;
        this.pdfExecutor = pdfExecutor;
        this.rateLimiter = rateLimiter;
    }

    /**
     * POST /api/v2/templates/{id}/render-preview Body (optional JSON): {@code { data?: object,
     * testData?: object, variantId?: string, page?: 1, dpi?: 150, format?: "jpeg"|"png" }}.
     */
    public void renderPreview(Context ctx) throws Exception {
        String templateId = RequestValidator.validateId(ctx);
        if (templateId == null) return;

        String rateKey = rateLimitKey(ctx);
        if (rateLimiter != null && !rateLimiter.isAllowed(rateKey)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "RATE_LIMITED",
                    "Too many preview requests; please wait a moment");
            return;
        }

        var stored = definitionsRepo.get(templateId);
        if (stored.isEmpty() || !TemplateController.canRead(ctx, stored.get())) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        JsonNode envelope;
        try {
            envelope = MAPPER.readTree(stored.get());
        } catch (Exception e) {
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to read template");
            return;
        }
        JsonNode definition = envelope.path("definition");
        if (definition.isMissingNode() || !definition.isObject()) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        JsonNode data = null;
        String variantId = null;
        int page = 1;
        int dpi = DEFAULT_DPI;
        String format = "jpeg";

        String body = ctx.body();
        if (body != null && !body.isBlank()) {
            JsonNode req;
            try {
                req = MAPPER.readTree(body);
            } catch (Exception e) {
                ApiError.respond(
                        ctx,
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "Invalid JSON in request body");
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
            if (req.has("data") && !req.get("data").isNull()) {
                data = req.get("data");
            } else if (req.has("testData") && !req.get("testData").isNull()) {
                data = req.get("testData");
            }
            String vid = req.path("variantId").asText(null);
            if (vid != null && !vid.isBlank()) variantId = vid;
            if (req.has("page")) {
                if (!req.get("page").isInt()) {
                    ApiError.respond(
                            ctx,
                            HttpStatus.BAD_REQUEST,
                            "VALIDATION_ERROR",
                            "page must be a positive integer");
                    return;
                }
                page = req.get("page").asInt();
            }
            if (req.has("dpi")) {
                if (!req.get("dpi").isInt()) {
                    ApiError.respond(
                            ctx,
                            HttpStatus.BAD_REQUEST,
                            "VALIDATION_ERROR",
                            "dpi must be an integer between " + MIN_DPI + " and " + MAX_DPI);
                    return;
                }
                dpi = req.get("dpi").asInt();
            }
            if (req.has("format") && !req.get("format").isNull()) {
                format = req.get("format").asText("").toLowerCase(Locale.ROOT).trim();
                if ("jpg".equals(format)) format = "jpeg";
            }
        }

        if (page < 1) {
            ApiError.respond(ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "page must be >= 1");
            return;
        }
        if (dpi < MIN_DPI || dpi > MAX_DPI) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "dpi must be between " + MIN_DPI + " and " + MAX_DPI);
            return;
        }
        if (!"jpeg".equals(format) && !"png".equals(format)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "format must be 'jpeg' or 'png'");
            return;
        }

        if (variantId != null && !hasVariant(definition, variantId)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Unknown variantId: " + variantId);
            return;
        }

        final String definitionJson;
        try {
            definitionJson = V2RenderSupport.prepare(definition, data, variantId);
        } catch (Exception e) {
            log.error(
                    "Failed to prepare preview definition for template {}: {}",
                    templateId,
                    e.getMessage());
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to prepare definition");
            return;
        }

        final int reqPage = page;
        final int reqDpi = dpi;
        final String reqFormat = format;
        try {
            PreviewResult rendered =
                    CompletableFuture.supplyAsync(
                                    () -> renderPdfPage(definitionJson, reqPage, reqDpi, reqFormat),
                                    pdfExecutor)
                            .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);

            if (rendered.pageOutOfRange()) {
                ApiError.respond(
                        ctx,
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "Page " + reqPage + " out of range (1.." + rendered.totalPages() + ")");
                return;
            }

            ctx.contentType("png".equals(reqFormat) ? "image/png" : "image/jpeg");
            ctx.header("X-Total-Pages", Integer.toString(rendered.totalPages()));
            ctx.header("X-Page-Number", Integer.toString(reqPage));
            ctx.header("X-Pdf-Bytes", Integer.toString(rendered.pdfBytes()));
            ctx.header("Cache-Control", "no-store");
            ctx.result(rendered.imageBytes());
        } catch (TimeoutException e) {
            log.error("Preview render timed out for template {}", templateId);
            ApiError.respond(
                    ctx,
                    HttpStatus.GATEWAY_TIMEOUT,
                    "TIMEOUT",
                    "Preview generation timed out (30s limit)");
        } catch (Exception e) {
            log.error("Preview render failed for template {}", templateId, e);
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Preview generation failed");
        }
    }

    private record PreviewResult(
            byte[] imageBytes, int totalPages, int pdfBytes, boolean pageOutOfRange) {}

    private static PreviewResult renderPdfPage(
            String definitionJson, int page, int dpi, String format) {
        try {
            byte[] pdfBytes = PdfRenderer.renderDefinition(definitionJson);
            try (PDDocument doc = Loader.loadPDF(pdfBytes)) {
                int totalPages = doc.getNumberOfPages();
                if (totalPages == 0 || page > totalPages) {
                    return new PreviewResult(new byte[0], totalPages, pdfBytes.length, true);
                }
                PDFRenderer renderer = new PDFRenderer(doc);
                BufferedImage img = renderer.renderImageWithDPI(page - 1, dpi, ImageType.RGB);
                byte[] imageBytes =
                        "png".equals(format) ? encodePng(img) : encodeJpeg(img, JPEG_QUALITY);
                return new PreviewResult(imageBytes, totalPages, pdfBytes.length, false);
            }
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static byte[] encodePng(BufferedImage img) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }

    private static byte[] encodeJpeg(BufferedImage img, float quality) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            ImageIO.write(img, "jpeg", baos);
            return baos.toByteArray();
        }
        ImageWriter writer = writers.next();
        try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(baos)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(img, null, null), param);
        } finally {
            writer.dispose();
        }
        return baos.toByteArray();
    }

    private static boolean hasVariant(JsonNode definition, String variantId) {
        JsonNode variants = definition.path("outputVariants");
        if (!variants.isArray()) return false;
        for (JsonNode v : variants) {
            if (variantId.equals(v.path("id").asText(null))) return true;
        }
        return false;
    }

    private static String rateLimitKey(Context ctx) {
        Principal principal = ctx.attribute("principal");
        if (principal != null && !principal.isAnonymous() && principal.userId() != null) {
            return "user:" + principal.userId();
        }
        return "ip:" + ctx.ip();
    }
}
