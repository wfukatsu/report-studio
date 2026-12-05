package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.util.Set;

/**
 * Handles AI-friendly partial template operations and compact outline projections:
 *
 * <ul>
 *   <li>{@code PATCH /api/v2/templates/{id}/ops} — atomic op-based editing with optimistic locking,
 *       invariant checking, optional {@code dryRun}, and automatic pre-edit version snapshots
 *   <li>{@code GET /api/v2/templates/{id}/outline} — low-token structural outline with short
 *       handles ({@code e1..eN})
 * </ul>
 */
public final class TemplateOpsController {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> VALID_VISIBILITY = Set.of("private", "shared", "public");

    private final JsonBlobRepository definitionsRepo;
    private final VersionController versionCtrl;

    public TemplateOpsController(
            JsonBlobRepository definitionsRepo, VersionController versionCtrl) {
        this.definitionsRepo = definitionsRepo;
        this.versionCtrl = versionCtrl;
    }

    /**
     * GET /api/v2/templates/{id}/outline?page={0-based} Returns a compact outline projection
     * without transferring the full 25–65KB definition JSON.
     */
    public void outline(Context ctx) throws Exception {
        String id = RequestValidator.validateId(ctx);
        if (id == null) return;

        var stored = definitionsRepo.get(id);
        if (stored.isEmpty() || !TemplateController.canRead(ctx, stored.get())) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        JsonNode storedEnvelope;
        try {
            storedEnvelope = MAPPER.readTree(stored.get());
        } catch (Exception e) {
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to read template");
            return;
        }
        JsonNode definition = storedEnvelope.path("definition");
        if (definition.isMissingNode() || !definition.isObject()) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        Integer pageFilter = null;
        String pageParam = ctx.queryParam("page");
        if (pageParam != null && !pageParam.isBlank()) {
            try {
                pageFilter = Integer.parseInt(pageParam.trim());
                if (pageFilter < 0) {
                    ApiError.respond(
                            ctx,
                            HttpStatus.BAD_REQUEST,
                            "VALIDATION_ERROR",
                            "page query parameter must be >= 0");
                    return;
                }
            } catch (NumberFormatException e) {
                ApiError.respond(
                        ctx,
                        HttpStatus.BAD_REQUEST,
                        "VALIDATION_ERROR",
                        "page query parameter must be an integer");
                return;
            }
        }

        ObjectNode outline =
                TemplateOpsApplier.buildOutline(id, storedEnvelope, definition, pageFilter);
        ctx.contentType("application/json");
        ctx.result(MAPPER.writeValueAsString(outline));
    }

    /**
     * PATCH /api/v2/templates/{id}/ops Body: {@code { expectedUpdatedAt?, dryRun?, autoSnapshot?,
     * includeDefinition?, ops: [...] }}.
     */
    public void patchOps(Context ctx) throws Exception {
        String id = RequestValidator.validateId(ctx);
        if (id == null) return;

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

        var stored = definitionsRepo.get(id);
        if (stored.isEmpty() || !TemplateController.isOwner(ctx, stored.get())) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        JsonNode existingEnvelope;
        try {
            existingEnvelope = MAPPER.readTree(stored.get());
        } catch (Exception e) {
            ApiError.respond(
                    ctx,
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "INTERNAL_ERROR",
                    "Failed to read template");
            return;
        }
        JsonNode existingDef = existingEnvelope.path("definition");
        if (existingDef.isMissingNode() || !existingDef.isObject()) {
            ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
            return;
        }

        // Optimistic locking check
        String currentUpdatedAt =
                TemplateController.toIso(existingEnvelope.path("updated_at").asLong(0));
        String expectedUpdatedAt = TemplateController.resolveExpectedUpdatedAt(ctx, req);
        if (expectedUpdatedAt != null && !expectedUpdatedAt.equals(currentUpdatedAt)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.CONFLICT,
                    "VERSION_CONFLICT",
                    "Template has been modified (expected updatedAt="
                            + expectedUpdatedAt
                            + ", current="
                            + currentUpdatedAt
                            + ")");
            return;
        }

        boolean dryRun = req.path("dryRun").asBoolean(false);
        boolean autoSnapshot = !req.has("autoSnapshot") || req.path("autoSnapshot").asBoolean(true);
        boolean includeDefinition = req.path("includeDefinition").asBoolean(false);

        TemplateOpsApplier.ApplyResult result =
                TemplateOpsApplier.apply(existingDef, req.get("ops"));
        if (!result.ok()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    String.join("; ", result.errors()));
            return;
        }

        String snapshotVersionId = null;
        String finalUpdatedAt = currentUpdatedAt;

        if (!dryRun) {
            if (autoSnapshot && versionCtrl != null) {
                snapshotVersionId = versionCtrl.createSnapshot(id, existingDef);
            }

            long createdAt = existingEnvelope.path("created_at").asLong(System.currentTimeMillis());
            String createdBy = existingEnvelope.path("created_by").asText(null);
            String visibility = existingEnvelope.path("visibility").asText("private");
            if (!VALID_VISIBILITY.contains(visibility)) visibility = "private";

            long now = System.currentTimeMillis();
            String name = TemplateController.resolveTemplateName(result.definition());
            ObjectNode newEnvelope =
                    TemplateController.buildEnvelope(id, name, createdAt, now, result.definition());
            if (createdBy != null && !createdBy.isBlank()) {
                newEnvelope.put("created_by", createdBy);
            }
            newEnvelope.put("visibility", visibility);
            definitionsRepo.put(id, MAPPER.writeValueAsString(newEnvelope));
            finalUpdatedAt = TemplateController.toIso(now);
        }

        ObjectNode resp = MAPPER.createObjectNode();
        resp.put("id", id);
        resp.put("updatedAt", finalUpdatedAt);
        if (snapshotVersionId != null) {
            resp.put("snapshotVersionId", snapshotVersionId);
        } else {
            resp.putNull("snapshotVersionId");
        }
        ArrayNode appliedArr = resp.putArray("applied");
        for (var a : result.applied()) {
            ObjectNode item = appliedArr.addObject();
            item.put("op", a.op());
            if (a.elementId() != null) item.put("elementId", a.elementId());
            item.put("summary", a.summary());
        }
        ArrayNode warningsArr = resp.putArray("warnings");
        for (String w : result.warnings()) warningsArr.add(w);
        resp.put("dryRun", dryRun);
        if (includeDefinition) {
            resp.set("definition", result.definition());
        }

        ctx.contentType("application/json");
        ctx.result(MAPPER.writeValueAsString(resp));
    }
}
