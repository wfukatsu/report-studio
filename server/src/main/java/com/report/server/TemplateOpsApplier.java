package com.report.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Pure server-side semantic op applier, invariant checker, and compact outline projector for V2
 * ReportDefinition documents.
 *
 * <p>Single source of truth shared across CLI, MCP, and future browser UI AI chat (Phase 4).
 * Enforces the 4 authoring invariants previously checked only in {@code scripts/cli/lib/ops.mjs}:
 *
 * <ol>
 *   <li>No elements in deprecated {@code page.elements} (must live in {@code
 *       page.sections[].elements})
 *   <li>Schema binding paths at most 2 levels ({@code dataKey.fieldKey})
 *   <li>Element types must belong to {@code schemas/element-types.json} (explicit hint for retired
 *       types {@code label} → {@code text}, {@code table} → {@code formTable})
 *   <li>Schema identifier format ({@code schemas/shared-constants.json}) + unknown-key warnings
 * </ol>
 */
public final class TemplateOpsApplier {

    private static final Logger log = LoggerFactory.getLogger(TemplateOpsApplier.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final int MAX_OPS_PER_REQUEST = 200;

    private static final String ELEMENT_TYPES_RESOURCE = "/element-types.json";
    private static final String SHARED_CONSTANTS_RESOURCE = "/shared-constants.json";

    private static final Set<String> ELEMENT_TYPES = loadElementTypes();
    private static final Pattern DB_IDENTIFIER_RE = loadDbIdentifierPattern();
    private static final Pattern TOKEN_RE = Pattern.compile("\\{\\{([^}]+)\\}\\}");

    private static final Map<String, String> RETIRED_TYPES =
            Map.of("label", "text", "table", "formTable");

    private static final Set<String> SCHEMA_FIELD_KEYS =
            Set.of(
                    "id",
                    "key",
                    "label",
                    "type",
                    "itemType",
                    "dbColumnName",
                    "computed",
                    "expression");
    private static final Set<String> SCHEMA_GROUP_KEYS =
            Set.of("id", "label", "role", "dataKey", "fields", "tableMeta", "linkedMasterGroupId");
    private static final Set<String> TABLE_META_KEYS = Set.of("namespace", "tableName");

    private static final Map<String, int[]> PAPER_PRESETS =
            Map.of(
                    "A4P", new int[] {210, 297},
                    "A4L", new int[] {297, 210},
                    "A3P", new int[] {297, 420},
                    "A3L", new int[] {420, 297});

    private TemplateOpsApplier() {}

    public record AppliedOp(String op, String elementId, String summary) {}

    public record ApplyResult(
            boolean ok,
            ObjectNode definition,
            List<AppliedOp> applied,
            List<String> errors,
            List<String> warnings) {}

    public record InvariantResult(List<String> errors, List<String> warnings) {}

    private record ElementLocation(
            int pageIndex, ObjectNode section, int index, ObjectNode element) {}

    // ── Op application ────────────────────────────────────────────────────────

    /**
     * Applies {@code opsNode} to a deep copy of {@code originalDefinition}, checks all invariants
     * and structural limits, and returns an immutable {@link ApplyResult}. Never mutates {@code
     * originalDefinition}.
     */
    public static ApplyResult apply(JsonNode originalDefinition, JsonNode opsNode) {
        if (originalDefinition == null || !originalDefinition.isObject()) {
            return new ApplyResult(
                    false,
                    null,
                    List.of(),
                    List.of("Template definition is not a JSON object"),
                    List.of());
        }
        if (opsNode == null || !opsNode.isArray() || opsNode.isEmpty()) {
            return new ApplyResult(
                    false,
                    null,
                    List.of(),
                    List.of("ops must be a non-empty JSON array"),
                    List.of());
        }
        if (opsNode.size() > MAX_OPS_PER_REQUEST) {
            return new ApplyResult(
                    false,
                    null,
                    List.of(),
                    List.of("Too many ops in one request (max " + MAX_OPS_PER_REQUEST + ")"),
                    List.of());
        }

        ObjectNode def = (ObjectNode) originalDefinition.deepCopy();
        List<AppliedOp> applied = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        for (int i = 0; i < opsNode.size(); i++) {
            JsonNode op = opsNode.get(i);
            String opName = op != null ? op.path("op").asText("") : "";
            String at = "ops[" + i + "] " + (opName.isEmpty() ? "(no op)" : opName);
            switch (opName) {
                case "addElement" -> applyAddElement(def, op, at, applied, errors);
                case "updateElement" -> applyUpdateElement(def, op, at, applied, errors);
                case "removeElement" -> applyRemoveElement(def, op, at, applied, errors);
                case "moveElement" -> applyMoveElement(def, op, at, applied, errors);
                case "resizeElement" -> applyResizeElement(def, op, at, applied, errors);
                case "addPage" -> applyAddPage(def, op, at, applied, errors);
                case "removePage" -> applyRemovePage(def, op, at, applied, errors);
                case "setSchemaGroup" -> applySetSchemaGroup(def, op, at, applied, errors);
                case "setSchemaField" -> applySetSchemaField(def, op, at, applied, errors);
                case "setRule" -> applySetRule(def, op, at, applied, errors);
                case "setVariant" -> applySetVariant(def, op, at, applied, errors);
                case "setPointer" -> applySetPointer(def, op, at, applied, errors);
                default ->
                        errors.add(
                                at
                                        + ": unknown op. Supported: addElement, updateElement,"
                                        + " removeElement, moveElement, resizeElement, addPage,"
                                        + " removePage, setSchemaGroup, setSchemaField, setRule,"
                                        + " setVariant, setPointer");
            }
        }

        if (!errors.isEmpty()) {
            return new ApplyResult(false, null, List.of(), errors, List.of());
        }

        InvariantResult inv = checkInvariants(def);
        if (!inv.errors().isEmpty()) {
            return new ApplyResult(false, null, List.of(), inv.errors(), inv.warnings());
        }

        Optional<String> structuralErr = ReportDefinitionValidator.validate(def);
        if (structuralErr.isPresent()) {
            return new ApplyResult(
                    false, null, List.of(), List.of(structuralErr.get()), inv.warnings());
        }

        return new ApplyResult(true, def, applied, List.of(), inv.warnings());
    }

    // ── Individual op handlers ────────────────────────────────────────────────

    private static void applyAddElement(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        int pageIndex = op.path("pageIndex").asInt(0);
        ArrayNode pages = ensureArray(def, "pages");
        if (pageIndex < 0 || pageIndex >= pages.size() || !pages.get(pageIndex).isObject()) {
            errors.add(at + ": page[" + pageIndex + "] does not exist");
            return;
        }
        ObjectNode page = (ObjectNode) pages.get(pageIndex);
        ArrayNode sections = ensureArray(page, "sections");
        ObjectNode section = findTargetSection(sections, op);
        if (section == null) {
            errors.add(
                    at
                            + ": no target section on page["
                            + pageIndex
                            + "] (elements must be placed in sections[].elements)");
            return;
        }
        JsonNode rawEl = op.get("element");
        if (rawEl == null || !rawEl.isObject()) {
            errors.add(at + ": element object is required");
            return;
        }
        ObjectNode el = normalizeElement((ObjectNode) rawEl);
        ArrayNode elements = ensureArray(section, "elements");
        elements.add(el);

        String id = el.path("id").asText();
        String type = el.path("type").asText("");
        double x = el.path("position").path("x").asDouble();
        double y = el.path("position").path("y").asDouble();
        double w = el.path("size").path("width").asDouble();
        double h = el.path("size").path("height").asDouble();
        applied.add(
                new AppliedOp(
                        "addElement",
                        id,
                        String.format(
                                Locale.ROOT,
                                "+ %s %s @%s,%s %sx%s -> page[%d]/%s",
                                shortId(id),
                                type,
                                fmtNum(x),
                                fmtNum(y),
                                fmtNum(w),
                                fmtNum(h),
                                pageIndex,
                                section.path("sectionType").asText("body"))));
    }

    private static void applyUpdateElement(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        ElementLocation loc = requireElement(def, op.path("elementId").asText(""), at, errors);
        if (loc == null) return;
        JsonNode patch = op.get("patch");
        if (patch == null || !patch.isObject()) {
            errors.add(at + ": patch object is required");
            return;
        }
        List<String> keys = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> it = patch.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> entry = it.next();
            String k = entry.getKey();
            JsonNode v = entry.getValue();
            if ("id".equals(k)) continue; // keep element ID immutable
            JsonNode existing = loc.element().get(k);
            if (v != null && v.isObject() && existing != null && existing.isObject()) {
                ObjectNode targetObj = (ObjectNode) existing;
                Iterator<Map.Entry<String, JsonNode>> sub = v.fields();
                while (sub.hasNext()) {
                    Map.Entry<String, JsonNode> se = sub.next();
                    targetObj.set(se.getKey(), se.getValue().deepCopy());
                }
            } else {
                loc.element().set(k, v == null ? MAPPER.nullNode() : v.deepCopy());
            }
            keys.add(k);
        }
        String id = loc.element().path("id").asText();
        applied.add(
                new AppliedOp(
                        "updateElement",
                        id,
                        "~ " + shortId(id) + " updated [" + String.join(", ", keys) + "]"));
    }

    private static void applyRemoveElement(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        ElementLocation loc = requireElement(def, op.path("elementId").asText(""), at, errors);
        if (loc == null) return;
        ArrayNode elements = (ArrayNode) loc.section().get("elements");
        elements.remove(loc.index());
        String id = loc.element().path("id").asText();
        applied.add(
                new AppliedOp(
                        "removeElement",
                        id,
                        "- " + shortId(id) + " " + loc.element().path("type").asText("")));
    }

    private static void applyMoveElement(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        ElementLocation loc = requireElement(def, op.path("elementId").asText(""), at, errors);
        if (loc == null) return;
        ObjectNode el = loc.element();
        ObjectNode pos = ensureObject(el, "position");
        ObjectNode size = ensureObject(el, "size");
        if (op.has("x") && op.get("x").isNumber()) pos.put("x", op.get("x").asDouble());
        if (op.has("y") && op.get("y").isNumber()) pos.put("y", op.get("y").asDouble());
        if (op.has("width") && op.get("width").isNumber())
            size.put("width", op.get("width").asDouble());
        if (op.has("height") && op.get("height").isNumber())
            size.put("height", op.get("height").asDouble());

        String toSectionId = op.path("toSectionId").asText("");
        if (!toSectionId.isEmpty()) {
            ObjectNode targetSection = findSectionById(def, toSectionId);
            if (targetSection == null) {
                errors.add(at + ": target section not found: " + toSectionId);
                return;
            }
            ((ArrayNode) loc.section().get("elements")).remove(loc.index());
            ensureArray(targetSection, "elements").add(el);
        }
        String id = el.path("id").asText();
        applied.add(
                new AppliedOp(
                        "moveElement",
                        id,
                        "~ "
                                + shortId(id)
                                + " rect -> "
                                + rectOf(el)
                                + (toSectionId.isEmpty()
                                        ? ""
                                        : " section=" + shortId(toSectionId))));
    }

    private static void applyResizeElement(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        ElementLocation loc = requireElement(def, op.path("elementId").asText(""), at, errors);
        if (loc == null) return;
        if (!op.has("width") && !op.has("height")) {
            errors.add(at + ": width or height is required");
            return;
        }
        ObjectNode el = loc.element();
        ObjectNode size = ensureObject(el, "size");
        if (op.has("width") && op.get("width").isNumber()) {
            double w = op.get("width").asDouble();
            if (w <= 0) {
                errors.add(at + ": width must be positive");
                return;
            }
            size.put("width", w);
        }
        if (op.has("height") && op.get("height").isNumber()) {
            double h = op.get("height").asDouble();
            if (h <= 0) {
                errors.add(at + ": height must be positive");
                return;
            }
            size.put("height", h);
        }
        String id = el.path("id").asText();
        applied.add(
                new AppliedOp("resizeElement", id, "~ " + shortId(id) + " size -> " + rectOf(el)));
    }

    private static void applyAddPage(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        String presetKey = op.path("preset").asText("A4P");
        int[] dims = PAPER_PRESETS.get(presetKey);
        if (dims == null) {
            errors.add(at + ": preset must be one of A4P, A4L, A3P, A3L");
            return;
        }
        ArrayNode pages = ensureArray(def, "pages");
        ObjectNode page = MAPPER.createObjectNode();
        String pageId = UUID.randomUUID().toString();
        String name = op.path("name").asText("").strip();
        if (name.isEmpty()) name = "ページ " + (pages.size() + 1);
        page.put("id", pageId);
        page.put("name", name);
        page.put("background", "#ffffff");
        page.put("width", dims[0]);
        page.put("height", dims[1]);
        ArrayNode sections = page.putArray("sections");
        ObjectNode body = sections.addObject();
        body.put("id", UUID.randomUUID().toString());
        body.put("sectionType", "body");
        body.put("height", dims[1]);
        body.putArray("elements");

        int insertAt = pages.size();
        if (op.has("afterIndex") && op.get("afterIndex").isInt()) {
            insertAt = Math.max(0, Math.min(pages.size(), op.get("afterIndex").asInt() + 1));
        }
        pages.insert(insertAt, page);
        applied.add(
                new AppliedOp(
                        "addPage",
                        pageId,
                        "+ page[" + insertAt + "] " + name + " " + dims[0] + "x" + dims[1] + "mm"));
    }

    private static void applyRemovePage(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        if (!op.has("pageIndex") || !op.get("pageIndex").isInt()) {
            errors.add(at + ": integer pageIndex is required");
            return;
        }
        int idx = op.get("pageIndex").asInt();
        ArrayNode pages = ensureArray(def, "pages");
        if (idx < 0 || idx >= pages.size()) {
            errors.add(at + ": page[" + idx + "] does not exist");
            return;
        }
        JsonNode removed = pages.remove(idx);
        applied.add(
                new AppliedOp(
                        "removePage",
                        removed.path("id").asText(null),
                        "- page[" + idx + "] " + removed.path("name").asText("")));
    }

    private static void applySetSchemaGroup(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        String dataKey = op.path("dataKey").asText("").strip();
        if (dataKey.isEmpty()) {
            errors.add(at + ": dataKey is required");
            return;
        }
        ObjectNode schema = ensureObject(def, "schema");
        ArrayNode groups = ensureArray(schema, "groups");
        ObjectNode group = findByField(groups, "dataKey", dataKey);
        boolean created = false;
        if (group == null) {
            if (!op.has("role") && !(op.has("patch") && op.get("patch").has("role"))) {
                errors.add(
                        at
                                + ": schema group \""
                                + dataKey
                                + "\" not found (provide role to create)");
                return;
            }
            group = groups.addObject();
            group.put("id", UUID.randomUUID().toString());
            group.put("dataKey", dataKey);
            group.put("label", op.path("label").asText(dataKey));
            group.put("role", op.path("role").asText("header"));
            group.putArray("fields");
            created = true;
        }
        if (op.has("patch") && op.get("patch").isObject()) {
            copyFields((ObjectNode) op.get("patch"), group);
        }
        for (String directKey :
                List.of("label", "role", "fields", "tableMeta", "linkedMasterGroupId")) {
            if (op.has(directKey)) {
                group.set(directKey, op.get(directKey).deepCopy());
            }
        }
        applied.add(
                new AppliedOp(
                        "setSchemaGroup",
                        group.path("id").asText(null),
                        (created ? "+ " : "~ ") + "schema." + dataKey));
    }

    private static void applySetSchemaField(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        String dataKey = op.path("dataKey").asText("").strip();
        String fieldKey = op.path("fieldKey").asText("").strip();
        if (dataKey.isEmpty() || fieldKey.isEmpty()) {
            errors.add(at + ": dataKey and fieldKey are required");
            return;
        }
        JsonNode groupsNode = def.path("schema").path("groups");
        ObjectNode group =
                groupsNode.isArray()
                        ? findByField((ArrayNode) groupsNode, "dataKey", dataKey)
                        : null;
        if (group == null) {
            errors.add(at + ": schema group \"" + dataKey + "\" not found");
            return;
        }
        ArrayNode fields = ensureArray(group, "fields");
        ObjectNode field = findByField(fields, "key", fieldKey);
        boolean created = false;
        if (field == null) {
            if (!op.has("type") && !(op.has("patch") && op.get("patch").has("type"))) {
                errors.add(
                        at
                                + ": field \""
                                + dataKey
                                + "."
                                + fieldKey
                                + "\" not found (provide type to create)");
                return;
            }
            field = fields.addObject();
            field.put("id", UUID.randomUUID().toString());
            field.put("key", fieldKey);
            field.put("label", op.path("label").asText(fieldKey));
            field.put("type", op.path("type").asText("string"));
            created = true;
        }
        if (op.has("patch") && op.get("patch").isObject()) {
            copyFields((ObjectNode) op.get("patch"), field);
        }
        for (String directKey :
                List.of("label", "type", "itemType", "dbColumnName", "computed", "expression")) {
            if (op.has(directKey)) {
                field.set(directKey, op.get(directKey).deepCopy());
            }
        }
        applied.add(
                new AppliedOp(
                        "setSchemaField",
                        field.path("id").asText(null),
                        (created ? "+ " : "~ ") + "schema." + dataKey + "." + fieldKey));
    }

    private static void applySetRule(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        String kind = op.path("kind").asText("calculation");
        String arrayKey = "validation".equals(kind) ? "validationRules" : "calculationRules";
        ArrayNode rules = ensureArray(def, arrayKey);
        String ruleId = op.path("ruleId").asText("").strip();
        ObjectNode existing = ruleId.isEmpty() ? null : findByField(rules, "id", ruleId);
        if (existing != null) {
            if (op.has("patch") && op.get("patch").isObject()) {
                copyFields((ObjectNode) op.get("patch"), existing);
            }
            copyRuleDirectFields(op, existing);
            applied.add(
                    new AppliedOp(
                            "setRule", ruleId, "~ " + arrayKey + "[" + shortId(ruleId) + "]"));
        } else {
            ObjectNode rule = rules.addObject();
            String id = ruleId.isEmpty() ? UUID.randomUUID().toString() : ruleId;
            rule.put("id", id);
            if (op.has("patch") && op.get("patch").isObject()) {
                copyFields((ObjectNode) op.get("patch"), rule);
            }
            copyRuleDirectFields(op, rule);
            applied.add(new AppliedOp("setRule", id, "+ " + arrayKey + "[" + shortId(id) + "]"));
        }
    }

    private static void copyRuleDirectFields(JsonNode op, ObjectNode rule) {
        Iterator<Map.Entry<String, JsonNode>> it = op.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String k = e.getKey();
            if ("op".equals(k) || "kind".equals(k) || "ruleId".equals(k) || "patch".equals(k)) {
                continue;
            }
            rule.set(k, e.getValue().deepCopy());
        }
    }

    private static void applySetVariant(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        ArrayNode variants = ensureArray(def, "outputVariants");
        boolean remove = op.path("remove").asBoolean(false);
        String variantId = op.path("variantId").asText("").strip();
        if (remove) {
            if (variantId.isEmpty()) {
                errors.add(at + ": variantId is required when remove=true");
                return;
            }
            for (int i = 0; i < variants.size(); i++) {
                if (variantId.equals(variants.get(i).path("id").asText(""))) {
                    variants.remove(i);
                    applied.add(
                            new AppliedOp(
                                    "setVariant",
                                    variantId,
                                    "- outputVariants[" + variantId + "]"));
                    return;
                }
            }
            errors.add(at + ": variant not found: " + variantId);
            return;
        }
        JsonNode rawVariant = op.get("variant");
        if (rawVariant == null || !rawVariant.isObject()) {
            errors.add(at + ": variant object is required");
            return;
        }
        ObjectNode variant = (ObjectNode) rawVariant.deepCopy();
        String id = variantId.isEmpty() ? variant.path("id").asText("").strip() : variantId;
        if (id.isEmpty()) id = UUID.randomUUID().toString();
        variant.put("id", id);

        for (int i = 0; i < variants.size(); i++) {
            if (id.equals(variants.get(i).path("id").asText(""))) {
                variants.set(i, variant);
                applied.add(new AppliedOp("setVariant", id, "~ outputVariants[" + id + "]"));
                return;
            }
        }
        variants.add(variant);
        applied.add(new AppliedOp("setVariant", id, "+ outputVariants[" + id + "]"));
    }

    private static void applySetPointer(
            ObjectNode def, JsonNode op, String at, List<AppliedOp> applied, List<String> errors) {
        String pointer = op.path("pointer").asText("");
        if (!pointer.startsWith("/") || pointer.length() < 2) {
            errors.add(at + ": pointer must start with '/' (RFC 6901): " + pointer);
            return;
        }
        String[] rawParts = pointer.substring(1).split("/", -1);
        String[] parts = new String[rawParts.length];
        for (int i = 0; i < rawParts.length; i++) {
            parts[i] = rawParts[i].replace("~1", "/").replace("~0", "~");
        }
        JsonNode node = def;
        for (int i = 0; i < parts.length - 1; i++) {
            if (node == null) {
                errors.add(at + ": pointer path does not exist: " + pointer);
                return;
            }
            if (node.isArray()) {
                Integer idx = parseIndex(parts[i]);
                if (idx == null || idx < 0 || idx >= node.size()) {
                    errors.add(at + ": pointer array index out of bounds: " + pointer);
                    return;
                }
                node = node.get(idx);
            } else if (node.isObject()) {
                if (!node.has(parts[i])) {
                    errors.add(
                            at + ": pointer path does not exist at '" + parts[i] + "': " + pointer);
                    return;
                }
                node = node.get(parts[i]);
            } else {
                errors.add(at + ": pointer parent is not a container: " + pointer);
                return;
            }
        }
        JsonNode value = op.has("value") ? op.get("value").deepCopy() : MAPPER.nullNode();
        String last = parts[parts.length - 1];
        if (node.isObject()) {
            ((ObjectNode) node).set(last, value);
        } else if (node.isArray()) {
            Integer idx = parseIndex(last);
            ArrayNode arr = (ArrayNode) node;
            if (idx == null || idx < 0 || idx > arr.size()) {
                errors.add(at + ": pointer array index out of bounds: " + pointer);
                return;
            }
            if (idx == arr.size()) arr.add(value);
            else arr.set(idx, value);
        } else {
            errors.add(at + ": pointer target parent is not object/array: " + pointer);
            return;
        }
        applied.add(new AppliedOp("setPointer", null, "~ " + pointer));
    }

    // ── Invariant checking ────────────────────────────────────────────────────

    public static InvariantResult checkInvariants(JsonNode definition) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        JsonNode pages = definition.path("pages");
        if (pages.isArray()) {
            for (int i = 0; i < pages.size(); i++) {
                JsonNode page = pages.get(i);
                JsonNode stray = page.get("elements");
                if (stray != null && stray.isArray() && !stray.isEmpty()) {
                    errors.add(
                            "page["
                                    + i
                                    + "].elements has "
                                    + stray.size()
                                    + " item(s). page.elements is @deprecated and ignored by the"
                                    + " renderer — move them into page["
                                    + i
                                    + "].sections[N].elements.");
                }
                JsonNode sections = page.path("sections");
                if (!sections.isArray()) continue;
                for (JsonNode section : sections) {
                    String secType = section.path("sectionType").asText("?");
                    JsonNode elements = section.path("elements");
                    if (!elements.isArray()) continue;
                    for (JsonNode el : elements) {
                        String where =
                                "page["
                                        + i
                                        + "]/"
                                        + secType
                                        + "/"
                                        + el.path("id").asText("(no id)");
                        String type = el.path("type").asText("");
                        if (!ELEMENT_TYPES.contains(type)) {
                            String replacement = RETIRED_TYPES.get(type);
                            if (replacement != null) {
                                errors.add(
                                        where
                                                + ": element type \""
                                                + type
                                                + "\" is retired; use \""
                                                + replacement
                                                + "\".");
                            } else {
                                errors.add(
                                        where
                                                + ": unknown element type \""
                                                + type
                                                + "\" (not in schemas/element-types.json).");
                            }
                        }
                        if (el.has("fieldKey") && el.get("fieldKey").isTextual()) {
                            String fk = el.get("fieldKey").asText();
                            if (fk.split("\\.", -1).length > 2) {
                                errors.add(
                                        where
                                                + ": fieldKey \""
                                                + fk
                                                + "\" exceeds 2 levels; schema paths must be"
                                                + " dataKey.fieldKey.");
                            }
                        }
                    }
                }
            }
        }

        JsonNode groups = definition.path("schema").path("groups");
        if (groups.isArray()) {
            for (JsonNode group : groups) {
                String dataKey = group.path("dataKey").asText("");
                String gWhere = "schema." + (dataKey.isEmpty() ? "(no dataKey)" : dataKey);
                if (group.isObject()) {
                    Iterator<String> names = group.fieldNames();
                    while (names.hasNext()) {
                        String k = names.next();
                        if (!SCHEMA_GROUP_KEYS.contains(k)) {
                            warnings.add(
                                    gWhere
                                            + ": unknown key \""
                                            + k
                                            + "\" is not in SchemaGroupSchema and will be stripped"
                                            + " on import.");
                        }
                    }
                }
                if (group.has("dataKey") && !DB_IDENTIFIER_RE.matcher(dataKey).matches()) {
                    errors.add(gWhere + ": dataKey must match " + DB_IDENTIFIER_RE.pattern());
                }
                JsonNode tableMeta = group.get("tableMeta");
                if (tableMeta != null && tableMeta.isObject()) {
                    Iterator<String> tmNames = tableMeta.fieldNames();
                    while (tmNames.hasNext()) {
                        String k = tmNames.next();
                        if (!TABLE_META_KEYS.contains(k)) {
                            warnings.add(
                                    gWhere
                                            + ".tableMeta: unknown key \""
                                            + k
                                            + "\" will be stripped on import.");
                        }
                    }
                }
                JsonNode fields = group.path("fields");
                if (fields.isArray()) {
                    for (JsonNode field : fields) {
                        String fKey = field.path("key").asText("");
                        String fWhere = gWhere + "." + (fKey.isEmpty() ? "(no key)" : fKey);
                        if (field.isObject()) {
                            Iterator<String> fNames = field.fieldNames();
                            while (fNames.hasNext()) {
                                String k = fNames.next();
                                if (!SCHEMA_FIELD_KEYS.contains(k)) {
                                    warnings.add(
                                            fWhere
                                                    + ": unknown key \""
                                                    + k
                                                    + "\" is not in SchemaFieldSchema and will be"
                                                    + " stripped on import.");
                                }
                            }
                        }
                        if (field.has("key") && !DB_IDENTIFIER_RE.matcher(fKey).matches()) {
                            errors.add(
                                    fWhere
                                            + ": field key must match "
                                            + DB_IDENTIFIER_RE.pattern());
                        }
                    }
                }
            }
        }

        return new InvariantResult(errors, warnings);
    }

    // ── Compact outline projection ────────────────────────────────────────────

    public static ObjectNode buildOutline(
            String id, JsonNode storedEnvelope, JsonNode def, Integer pageFilter) {
        ObjectNode out = MAPPER.createObjectNode();
        out.put("id", id);
        out.put("name", storedEnvelope.path("name").asText(""));
        out.put("visibility", storedEnvelope.path("visibility").asText("private"));
        out.put("updatedAt", TemplateController.toIso(storedEnvelope.path("updated_at").asLong()));
        out.put("formatVersion", TemplateEnvelope.CURRENT_FORMAT_VERSION);

        JsonNode ps = def.path("pageSettings");
        String paperSize = ps.path("paperSize").asText("");
        String orientation = ps.path("orientation").asText("portrait");
        out.put(
                "paper",
                paperSize.isEmpty()
                        ? "-"
                        : paperSize + ("landscape".equals(orientation) ? "L" : "P"));

        ArrayNode pagesSummary = out.putArray("pages");
        ArrayNode groupsOut = out.putArray("groups");
        ObjectNode handleMap = MAPPER.createObjectNode();
        Map<String, Integer> byType = new LinkedHashMap<>();
        ArrayNode strayOut = out.putArray("strayPageElements");

        JsonNode pages = def.path("pages");
        int pageCount = pages.isArray() ? pages.size() : 0;
        out.put("pageCount", pageCount);

        int seq = 0;
        int boundCount = 0;
        if (pages.isArray()) {
            for (int pIdx = 0; pIdx < pages.size(); pIdx++) {
                JsonNode page = pages.get(pIdx);
                JsonNode stray = page.get("elements");
                if (stray != null && stray.isArray() && !stray.isEmpty()) {
                    ObjectNode s = strayOut.addObject();
                    s.put("pageIndex", pIdx);
                    s.put("count", stray.size());
                }

                ObjectNode pSum = pagesSummary.addObject();
                pSum.put("index", pIdx);
                pSum.put("name", page.path("name").asText(""));
                pSum.put(
                        "size",
                        fmtNum(page.path("width").asDouble())
                                + "x"
                                + fmtNum(page.path("height").asDouble())
                                + "mm");
                ArrayNode secTypes = pSum.putArray("sections");
                int pageElements = 0;

                JsonNode sections = page.path("sections");
                if (sections.isArray()) {
                    for (int sIdx = 0; sIdx < sections.size(); sIdx++) {
                        JsonNode section = sections.get(sIdx);
                        String secType = section.path("sectionType").asText("?");
                        secTypes.add(secType);
                        JsonNode elements = section.path("elements");
                        if (!elements.isArray()) continue;
                        pageElements += elements.size();

                        ObjectNode grp = null;
                        for (JsonNode el : elements) {
                            seq++;
                            String handle = "e" + seq;
                            String elId = el.path("id").asText("");
                            handleMap.put(handle, elId);
                            String type = el.path("type").asText("");
                            byType.merge(type, 1, Integer::sum);
                            String bind = bindingOf(el);
                            if (!"-".equals(bind)) boundCount++;

                            if (pageFilter != null && pIdx != pageFilter) continue;
                            if (grp == null) {
                                grp = groupsOut.addObject();
                                grp.put("pageIndex", pIdx);
                                grp.put("sectionIndex", sIdx);
                                grp.put("sectionId", section.path("id").asText(""));
                                grp.put("sectionType", secType);
                                grp.putArray("entries");
                            }
                            ObjectNode entry = ((ArrayNode) grp.get("entries")).addObject();
                            entry.put("handle", handle);
                            entry.put("id", elId);
                            entry.put("type", type);
                            entry.put("rect", rectOf(el));
                            entry.put("bind", bind);
                            entry.put("name", el.path("name").asText(""));
                            entry.put(
                                    "hidden",
                                    el.has("visible") && !el.get("visible").asBoolean(true));
                            entry.put("locked", el.path("locked").asBoolean(false));
                        }
                    }
                }
                pSum.put("elements", pageElements);
            }
        }

        ObjectNode elementsStats = out.putObject("elements");
        elementsStats.put("total", seq);
        elementsStats.put("bound", boundCount);
        elementsStats.put("unbound", seq - boundCount);
        ObjectNode byTypeNode = elementsStats.putObject("byType");
        byType.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .forEach(e -> byTypeNode.put(e.getKey(), e.getValue()));

        out.set("handleMap", handleMap);

        ArrayNode schemaOut = out.putArray("schema");
        JsonNode schemaGroups = def.path("schema").path("groups");
        if (schemaGroups.isArray()) {
            for (JsonNode g : schemaGroups) {
                ObjectNode sg = schemaOut.addObject();
                sg.put("dataKey", g.path("dataKey").asText(""));
                sg.put("role", g.path("role").asText(""));
                sg.put("label", g.path("label").asText(""));
                sg.put("fields", g.path("fields").isArray() ? g.path("fields").size() : 0);
                JsonNode tm = g.get("tableMeta");
                sg.put(
                        "table",
                        (tm != null && tm.isObject())
                                ? tm.path("namespace").asText("")
                                        + "."
                                        + tm.path("tableName").asText("")
                                : "-");
            }
        }

        ObjectNode rules = out.putObject("rules");
        rules.put(
                "calculation",
                def.path("calculationRules").isArray() ? def.path("calculationRules").size() : 0);
        rules.put(
                "validation",
                def.path("validationRules").isArray() ? def.path("validationRules").size() : 0);

        ArrayNode variantsOut = out.putArray("outputVariants");
        JsonNode variants = def.path("outputVariants");
        if (variants.isArray()) {
            for (JsonNode v : variants) {
                ObjectNode vo = variantsOut.addObject();
                vo.put("id", v.path("id").asText(""));
                vo.put("name", v.path("name").asText(""));
            }
        }

        return out;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static ObjectNode normalizeElement(ObjectNode input) {
        ObjectNode el = MAPPER.createObjectNode();
        String id = input.path("id").asText("").strip();
        el.put("id", id.isEmpty() ? UUID.randomUUID().toString() : id);

        Set<String> special =
                Set.of(
                        "x",
                        "y",
                        "width",
                        "height",
                        "position",
                        "size",
                        "id",
                        "zIndex",
                        "locked",
                        "visible",
                        "style");
        Iterator<Map.Entry<String, JsonNode>> it = input.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            if (!special.contains(e.getKey())) {
                el.set(e.getKey(), e.getValue().deepCopy());
            }
        }

        if (input.has("position") && input.get("position").isObject()) {
            el.set("position", input.get("position").deepCopy());
        } else {
            ObjectNode pos = el.putObject("position");
            pos.put("x", input.path("x").asDouble(0));
            pos.put("y", input.path("y").asDouble(0));
        }

        if (input.has("size") && input.get("size").isObject()) {
            el.set("size", input.get("size").deepCopy());
        } else {
            ObjectNode size = el.putObject("size");
            size.put("width", input.path("width").asDouble(40));
            size.put("height", input.path("height").asDouble(8));
        }

        el.put("zIndex", input.path("zIndex").asInt(1));
        el.put("locked", input.path("locked").asBoolean(false));
        el.put("visible", input.has("visible") ? input.get("visible").asBoolean(true) : true);
        if (input.has("style") && input.get("style").isObject()) {
            el.set("style", input.get("style").deepCopy());
        } else {
            el.putObject("style");
        }
        return el;
    }

    private static ObjectNode findTargetSection(ArrayNode sections, JsonNode op) {
        String sectionId = op.path("sectionId").asText("").strip();
        if (!sectionId.isEmpty()) {
            for (JsonNode s : sections) {
                if (s.isObject() && sectionId.equals(s.path("id").asText(""))) {
                    return (ObjectNode) s;
                }
            }
            return null;
        }
        String sectionType = op.path("sectionType").asText("").strip();
        String desiredType = sectionType.isEmpty() ? "body" : sectionType;
        for (JsonNode s : sections) {
            if (s.isObject() && desiredType.equals(s.path("sectionType").asText(""))) {
                return (ObjectNode) s;
            }
        }
        if (sectionType.isEmpty() && !sections.isEmpty() && sections.get(0).isObject()) {
            return (ObjectNode) sections.get(0);
        }
        return null;
    }

    private static ObjectNode findSectionById(ObjectNode def, String sectionId) {
        JsonNode pages = def.path("pages");
        if (!pages.isArray()) return null;
        for (JsonNode page : pages) {
            JsonNode sections = page.path("sections");
            if (!sections.isArray()) continue;
            for (JsonNode s : sections) {
                if (s.isObject() && sectionId.equals(s.path("id").asText(""))) {
                    return (ObjectNode) s;
                }
            }
        }
        return null;
    }

    private static ElementLocation requireElement(
            ObjectNode def, String elementId, String at, List<String> errors) {
        if (elementId == null || elementId.isBlank()) {
            errors.add(at + ": elementId is required");
            return null;
        }
        JsonNode pages = def.path("pages");
        if (pages.isArray()) {
            for (int p = 0; p < pages.size(); p++) {
                JsonNode sections = pages.get(p).path("sections");
                if (!sections.isArray()) continue;
                for (JsonNode sec : sections) {
                    if (!sec.isObject()) continue;
                    JsonNode elements = sec.path("elements");
                    if (!elements.isArray()) continue;
                    for (int idx = 0; idx < elements.size(); idx++) {
                        JsonNode el = elements.get(idx);
                        if (el.isObject() && elementId.equals(el.path("id").asText(""))) {
                            return new ElementLocation(p, (ObjectNode) sec, idx, (ObjectNode) el);
                        }
                    }
                }
            }
        }
        errors.add(at + ": element not found (" + elementId + ")");
        return null;
    }

    private static ArrayNode ensureArray(ObjectNode parent, String field) {
        JsonNode existing = parent.get(field);
        if (existing != null && existing.isArray()) return (ArrayNode) existing;
        return parent.putArray(field);
    }

    private static ObjectNode ensureObject(ObjectNode parent, String field) {
        JsonNode existing = parent.get(field);
        if (existing != null && existing.isObject()) return (ObjectNode) existing;
        return parent.putObject(field);
    }

    private static ObjectNode findByField(ArrayNode arr, String field, String value) {
        for (JsonNode item : arr) {
            if (item.isObject() && value.equals(item.path(field).asText(""))) {
                return (ObjectNode) item;
            }
        }
        return null;
    }

    private static void copyFields(ObjectNode from, ObjectNode to) {
        Iterator<Map.Entry<String, JsonNode>> it = from.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            to.set(e.getKey(), e.getValue().deepCopy());
        }
    }

    private static Integer parseIndex(String s) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String bindingOf(JsonNode el) {
        String fk = el.path("fieldKey").asText("");
        if (!fk.isEmpty()) return fk;
        String ds = el.path("dataSource").asText("");
        if (!ds.isEmpty()) return ds + "[]";
        if (el.has("content") && el.get("content").isTextual()) {
            Matcher m = TOKEN_RE.matcher(el.get("content").asText());
            List<String> tokens = new ArrayList<>();
            while (m.find()) tokens.add(m.group(1).trim());
            if (!tokens.isEmpty()) return String.join(",", tokens);
        }
        if (el.path("type").asText("").startsWith("tenant")) return "(tenant)";
        return "-";
    }

    private static String rectOf(JsonNode el) {
        return fmtNum(el.path("position").path("x").asDouble())
                + ","
                + fmtNum(el.path("position").path("y").asDouble())
                + ","
                + fmtNum(el.path("size").path("width").asDouble())
                + ","
                + fmtNum(el.path("size").path("height").asDouble());
    }

    private static String fmtNum(double n) {
        double rounded = Math.round(n * 10.0) / 10.0;
        if (rounded == (long) rounded) return Long.toString((long) rounded);
        return Double.toString(rounded);
    }

    private static String shortId(String id) {
        return id.length() > 8 ? id.substring(0, 8) : id;
    }

    private static Set<String> loadElementTypes() {
        try (InputStream in =
                TemplateOpsApplier.class.getResourceAsStream(ELEMENT_TYPES_RESOURCE)) {
            if (in != null) {
                JsonNode root = MAPPER.readTree(in);
                JsonNode arr = root.get("elementTypes");
                if (arr != null && arr.isArray()) {
                    Set<String> set = new LinkedHashSet<>();
                    for (JsonNode n : arr) set.add(n.asText());
                    return Set.copyOf(set);
                }
            }
        } catch (Exception e) {
            log.warn("Failed to load {}: {}", ELEMENT_TYPES_RESOURCE, e.getMessage());
        }
        return Set.of(
                "text",
                "dataField",
                "chart",
                "repeatingBand",
                "repeatingList",
                "formTable",
                "shape",
                "image",
                "barcode",
                "manualEntry",
                "checkbox",
                "eraSelect",
                "hanko",
                "approvalStampRow",
                "revenueStamp",
                "pageNumber",
                "currentDate",
                "divider",
                "tenantCompanyName",
                "tenantAddress",
                "tenantPhone",
                "tenantRepresentative",
                "tenantLogo",
                "tenantCustom");
    }

    private static Pattern loadDbIdentifierPattern() {
        try (InputStream in =
                TemplateOpsApplier.class.getResourceAsStream(SHARED_CONSTANTS_RESOURCE)) {
            if (in != null) {
                JsonNode root = MAPPER.readTree(in);
                String pattern = root.path("dbIdentifierPattern").asText("");
                if (!pattern.isEmpty()) return Pattern.compile(pattern);
            }
        } catch (Exception e) {
            log.warn("Failed to load {}: {}", SHARED_CONSTANTS_RESOURCE, e.getMessage());
        }
        return Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]*$");
    }
}
