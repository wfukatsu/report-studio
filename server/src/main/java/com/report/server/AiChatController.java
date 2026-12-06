package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.report.server.auth.Principal;
import com.report.server.auth.RateLimiter;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Handles {@code POST /api/v2/ai/chat} — browser editor built-in AI assistant (Phase 4).
 *
 * <p>Pipeline:
 *
 * <ol>
 *   <li>Verify configured BYOK LLM provider + per-user rate limit
 *   <li>Build compact outline + selected-element context from the live editor definition (or stored
 *       template if {@code templateId} is passed)
 *   <li>Call {@link LlmClient} with the compact element catalog and 4 authoring invariants
 *   <li>Resolve any short handles ({@code e1..}) to UUIDs and pre-validate generated {@code ops[]}
 *       via {@link TemplateOpsApplier#apply} (with 1 automatic self-repair retry on validation
 *       errors)
 *   <li>Return {@code { reply, ops, preview }} — NEVER mutates the database directly; the browser
 *       shows the diff preview and lets the user apply (with Zustand Undo) or dismiss
 * </ol>
 */
public final class AiChatController {

    private static final Logger log = LoggerFactory.getLogger(AiChatController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern HANDLE_RE = Pattern.compile("^e\\d+$");
    private static final int MAX_HISTORY_TURNS = 10;
    private static final int MAX_MESSAGE_CHARS = 4000;
    private static final String CATALOG_SUMMARY = loadCompactCatalogSummary();

    private final AiConfigController configCtrl;
    private final JsonBlobRepository definitionsRepo;
    private final LlmClient llmClient;
    private final RateLimiter rateLimiter;

    public AiChatController(
            AiConfigController configCtrl,
            JsonBlobRepository definitionsRepo,
            LlmClient llmClient,
            RateLimiter rateLimiter) {
        this.configCtrl = configCtrl;
        this.definitionsRepo = definitionsRepo;
        this.llmClient = llmClient;
        this.rateLimiter = rateLimiter;
    }

    /**
     * POST /api/v2/ai/chat Body: {@code { message: string, history?: [{role, content}],
     * definition?: ReportDefinition, templateId?: string, activePageIndex?: number,
     * selectedElementIds?: string[] }}.
     */
    public void chat(Context ctx) throws Exception {
        String rateKey = rateLimitKey(ctx);
        if (rateLimiter != null && !rateLimiter.isAllowed(rateKey)) {
            ApiError.respond(
                    ctx,
                    HttpStatus.TOO_MANY_REQUESTS,
                    "RATE_LIMITED",
                    "Too many AI chat requests; please wait a moment");
            return;
        }

        AiConfigController.ResolvedConfig cfg = configCtrl.resolve();
        if (!cfg.enabled()) {
            ApiError.respond(
                    ctx,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI_NOT_CONFIGURED",
                    "AI provider is not configured. Configure an LLM provider in Admin -> AI Settings or via AI_PROVIDER / AI_API_KEY env vars.");
            return;
        }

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

        String message = req.path("message").asText("").trim();
        if (message.isEmpty()) {
            ApiError.respond(
                    ctx, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "message is required");
            return;
        }
        if (message.length() > MAX_MESSAGE_CHARS) {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "message exceeds max length (" + MAX_MESSAGE_CHARS + " chars)");
            return;
        }

        // Resolve working definition: prefer live editor definition (supports unsaved drafts)
        JsonNode definition = req.get("definition");
        String templateId = req.path("templateId").asText("").trim();
        ObjectNode syntheticEnvelope = MAPPER.createObjectNode();
        if (definition != null && definition.isObject()) {
            syntheticEnvelope.put("name", TemplateController.resolveTemplateName(definition));
            syntheticEnvelope.put("visibility", "private");
            syntheticEnvelope.put("updated_at", System.currentTimeMillis());
        } else if (!templateId.isEmpty()) {
            var stored = definitionsRepo.get(templateId);
            if (stored.isEmpty() || !TemplateController.canRead(ctx, stored.get())) {
                ApiError.respond(ctx, HttpStatus.NOT_FOUND, "NOT_FOUND", "Template not found");
                return;
            }
            JsonNode env = MAPPER.readTree(stored.get());
            syntheticEnvelope = (ObjectNode) env;
            definition = env.path("definition");
        } else {
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Either definition or templateId is required");
            return;
        }

        int activePageIndex = req.path("activePageIndex").asInt(0);
        List<String> selectedIds = new ArrayList<>();
        JsonNode selNode = req.get("selectedElementIds");
        if (selNode != null && selNode.isArray()) {
            for (JsonNode s : selNode) {
                String id = s.asText("").trim();
                if (!id.isEmpty()) selectedIds.add(id);
            }
        }

        ObjectNode outline =
                TemplateOpsApplier.buildOutline(
                        templateId.isEmpty() ? definition.path("id").asText("draft") : templateId,
                        syntheticEnvelope,
                        definition,
                        null);
        Map<String, String> handleMap = extractHandleMap(outline);
        String systemPrompt = buildSystemPrompt(outline, definition, activePageIndex, selectedIds);

        List<LlmClient.ChatMessage> conversation = new ArrayList<>();
        JsonNode historyNode = req.get("history");
        if (historyNode != null && historyNode.isArray()) {
            int start = Math.max(0, historyNode.size() - MAX_HISTORY_TURNS);
            for (int i = start; i < historyNode.size(); i++) {
                JsonNode h = historyNode.get(i);
                String role = h.path("role").asText("");
                String content = h.path("content").asText("").trim();
                if (("user".equals(role) || "assistant".equals(role)) && !content.isEmpty()) {
                    conversation.add(new LlmClient.ChatMessage(role, content));
                }
            }
        }
        conversation.add(new LlmClient.ChatMessage("user", message));

        JsonNode parsed;
        try {
            String raw = llmClient.complete(cfg, systemPrompt, conversation);
            parsed = LlmClient.parseStructuredJson(raw);
        } catch (Exception e) {
            log.warn("AI chat LLM call failed (provider={}): {}", cfg.provider(), e.getMessage());
            ApiError.respond(
                    ctx,
                    HttpStatus.BAD_GATEWAY,
                    "AI_PROVIDER_ERROR",
                    "AI provider request failed: " + e.getMessage());
            return;
        }

        String reply = parsed.path("reply").asText("").trim();
        JsonNode rawOps = parsed.get("ops");
        ArrayNode resolvedOps = resolveHandlesInOps(rawOps, handleMap);

        ObjectNode preview = null;
        if (resolvedOps != null && !resolvedOps.isEmpty()) {
            TemplateOpsApplier.ApplyResult applied =
                    TemplateOpsApplier.apply(definition, resolvedOps);
            // One automatic self-repair pass if the model produced an invalid op/invariant
            if (!applied.ok()) {
                try {
                    List<LlmClient.ChatMessage> repairConv = new ArrayList<>(conversation);
                    repairConv.add(new LlmClient.ChatMessage("assistant", parsed.toString()));
                    repairConv.add(
                            new LlmClient.ChatMessage(
                                    "user",
                                    "Your ops failed server validation with error(s): "
                                            + String.join("; ", applied.errors())
                                            + "\nPlease return corrected JSON {\"reply\": ..., \"ops\": [...]} only."));
                    String repairedRaw = llmClient.complete(cfg, systemPrompt, repairConv);
                    JsonNode repaired = LlmClient.parseStructuredJson(repairedRaw);
                    ArrayNode repairedOps = resolveHandlesInOps(repaired.get("ops"), handleMap);
                    if (repairedOps != null && !repairedOps.isEmpty()) {
                        TemplateOpsApplier.ApplyResult retryRes =
                                TemplateOpsApplier.apply(definition, repairedOps);
                        if (retryRes.ok()) {
                            applied = retryRes;
                            resolvedOps = repairedOps;
                            String repairedReply = repaired.path("reply").asText("").trim();
                            if (!repairedReply.isEmpty()) reply = repairedReply;
                        }
                    }
                } catch (Exception ignored) {
                    /* fall through and report original validation errors */
                }
            }
            preview = buildPreviewNode(applied);
        }

        ObjectNode out = MAPPER.createObjectNode();
        out.put("reply", reply.isEmpty() ? "変更案を作成しました。" : reply);
        out.set("ops", resolvedOps != null ? resolvedOps : MAPPER.createArrayNode());
        if (preview != null) out.set("preview", preview);
        else out.putNull("preview");
        out.put("provider", cfg.provider());
        out.put("model", cfg.model());

        ctx.contentType("application/json");
        ctx.result(MAPPER.writeValueAsString(out));
    }

    private static ObjectNode buildPreviewNode(TemplateOpsApplier.ApplyResult result) {
        ObjectNode p = MAPPER.createObjectNode();
        p.put("ok", result.ok());
        ArrayNode appliedArr = p.putArray("applied");
        for (var a : result.applied()) {
            ObjectNode item = appliedArr.addObject();
            item.put("op", a.op());
            if (a.elementId() != null) item.put("elementId", a.elementId());
            item.put("summary", a.summary());
        }
        ArrayNode errArr = p.putArray("errors");
        for (String e : result.errors()) errArr.add(e);
        ArrayNode warnArr = p.putArray("warnings");
        for (String w : result.warnings()) warnArr.add(w);
        if (result.ok() && result.definition() != null) {
            p.set("definition", result.definition());
        }
        return p;
    }

    private static Map<String, String> extractHandleMap(ObjectNode outline) {
        Map<String, String> map = new LinkedHashMap<>();
        JsonNode hm = outline.get("handleMap");
        if (hm != null && hm.isObject()) {
            var it = hm.fields();
            while (it.hasNext()) {
                var e = it.next();
                map.put(e.getKey(), e.getValue().asText(""));
            }
        }
        return map;
    }

    private static ArrayNode resolveHandlesInOps(JsonNode rawOps, Map<String, String> handleMap) {
        if (rawOps == null || !rawOps.isArray()) return MAPPER.createArrayNode();
        ArrayNode out = MAPPER.createArrayNode();
        for (JsonNode opNode : rawOps) {
            if (!opNode.isObject()) continue;
            ObjectNode copy = (ObjectNode) opNode.deepCopy();
            String elId = copy.path("elementId").asText("");
            if (HANDLE_RE.matcher(elId).matches() && handleMap.containsKey(elId)) {
                copy.put("elementId", handleMap.get(elId));
            }
            out.add(copy);
        }
        return out;
    }

    private static String buildSystemPrompt(
            ObjectNode outline,
            JsonNode definition,
            int activePageIndex,
            List<String> selectedIds) {
        ObjectNode compactOutline = outline.deepCopy();
        compactOutline.remove("handleMap"); // handles already appear inline on each entry

        ArrayNode selectedDetails = MAPPER.createArrayNode();
        if (!selectedIds.isEmpty()) {
            JsonNode pages = definition.path("pages");
            if (pages.isArray()) {
                for (JsonNode page : pages) {
                    JsonNode sections = page.path("sections");
                    if (!sections.isArray()) continue;
                    for (JsonNode sec : sections) {
                        JsonNode els = sec.path("elements");
                        if (!els.isArray()) continue;
                        for (JsonNode el : els) {
                            if (selectedIds.contains(el.path("id").asText(""))) {
                                selectedDetails.add(el);
                            }
                        }
                    }
                }
            }
        }

        return """
                You are the built-in AI assistant inside the Report Studio browser report designer.
                Respond ONLY with a valid JSON object matching:
                {"reply": "<concise response in the user's language>", "ops": [<zero or more edit ops>]}

                Supported ops (all coordinates/sizes are in mm):
                - {"op":"addPage","preset":"A4P"|"A4L"|"A3P"|"A3L","name?":"...","afterIndex?":0}
                - {"op":"removePage","pageIndex":0}
                - {"op":"addElement","pageIndex":0,"sectionType?":"header"|"body"|"footer","element":{"type":"...","x":10,"y":10,"width":60,"height":10,...}}
                - {"op":"updateElement","elementId":"e1 or uuid","patch":{"content?":"...","style?":{"fontSize":14,"fontWeight":"bold","textAlign":"right"},...}}
                - {"op":"moveElement","elementId":"e1 or uuid","x?":10,"y?":20,"width?":50,"height?":8}
                - {"op":"resizeElement","elementId":"e1 or uuid","width?":80,"height?":12}
                - {"op":"removeElement","elementId":"e1 or uuid"}
                - {"op":"setSchemaGroup","dataKey":"...","role":"master"|"detail","label?":"..."}
                - {"op":"setSchemaField","dataKey":"...","fieldKey":"...","type":"string"|"number"|"date"|"boolean"|"array"|"image","label?":"..."}
                - {"op":"setRule","kind":"calculation"|"validation","key":"...","expression":"..."}
                - {"op":"setVariant","variant":{"id?":"...","name":"...","rules":[]}}
                - {"op":"setPointer","pointer":"/metadata/documentName","value":"..."}

                Strict Authoring Rules:
                1. Never write to deprecated page.elements; always use addElement which places elements into sections[].elements.
                2. fieldKey must be at most 2 levels (dataKey.fieldKey).
                3. Use ONLY the 24 valid element types (never "label" -> use "text"; never "table" -> use "formTable").
                4. If the user only asks a question (no edit requested), return "ops": [].
                5. Never attempt destructive database or template deletion operations.

                Element Catalog Summary:
                """
                + CATALOG_SUMMARY
                + "\n\nCurrent Editor Context:\nactivePageIndex="
                + activePageIndex
                + "\nselectedElementIds="
                + selectedIds
                + "\nselectedElementsDetail="
                + selectedDetails
                + "\ntemplateOutline="
                + compactOutline;
    }

    private static String loadCompactCatalogSummary() {
        try (InputStream in = AiChatController.class.getResourceAsStream("/element-catalog.json")) {
            if (in != null) {
                JsonNode root = MAPPER.readTree(in);
                JsonNode els = root.get("elements");
                if (els != null && els.isArray()) {
                    StringBuilder sb = new StringBuilder();
                    for (JsonNode e : els) {
                        sb.append("- ")
                                .append(e.path("type").asText())
                                .append(": ")
                                .append(e.path("description").asText())
                                .append(" (required: ")
                                .append(e.path("required"))
                                .append(")\n");
                    }
                    return sb.toString();
                }
            }
        } catch (Exception e) {
            log.warn("Failed to load /element-catalog.json for AI prompt: {}", e.getMessage());
        }
        return "24 types: text, dataField, chart, repeatingBand, repeatingList, formTable, shape, image, barcode, manualEntry, checkbox, eraSelect, hanko, approvalStampRow, revenueStamp, pageNumber, currentDate, divider, tenantCompanyName, tenantAddress, tenantPhone, tenantRepresentative, tenantLogo, tenantCustom";
    }

    private static String rateLimitKey(Context ctx) {
        Principal p = ctx.attribute("principal");
        if (p != null && !p.isAnonymous() && p.userId() != null) return "ai-user:" + p.userId();
        return "ai-ip:" + ctx.ip();
    }
}
