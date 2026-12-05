package com.report.server.pdf;

import static com.report.server.pdf.PdfUtils.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.awt.Color;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.font.PDFont;

/**
 * Pure style, text, color, alignment, and JSON lookup helpers for {@link FormTablePdfRenderer}.
 * Package-private collaborator keeping cell-style cascade rules in one cohesive unit.
 */
final class FormTableStyleResolver {

    static final float CELL_PADDING_PT = 2f;
    // Front default cell font size (constants.ts DEFAULT_CELL_FONT_SIZE_PT); server matches (#353)
    static final float DEFAULT_FONT_SIZE = 8f;
    private static final String DEFAULT_HEADER_BG = "#f3f4f6";
    private static final String DEFAULT_FOOTER_BG = "#f9fafb";

    private FormTableStyleResolver() {}

    static boolean isMergedInto(JsonNode cell) {
        JsonNode mergedInto = cell.get("mergedInto");
        return mergedInto != null && !mergedInto.isNull() && !mergedInto.asText("").isEmpty();
    }

    static String resolveCellText(JsonNode cell, JsonNode formData) {
        String cellType = textOf(cell, "type", "label");
        if ("dataField".equals(cellType)) {
            String fieldKey = textOf(cell, "fieldKey", "");
            if (!fieldKey.isEmpty() && formData != null) {
                // Dot-notation keys traverse nested objects (frontend parity)
                JsonNode value = SectionRenderHelper.resolveDataPath(formData, fieldKey);
                if (value != null && !value.isNull()) {
                    if (value.isTextual()) return value.asText();
                    if (value.isNumber())
                        return value.isInt()
                                ? String.valueOf(value.asInt())
                                : String.valueOf(value.asDouble());
                    if (value.isBoolean()) return String.valueOf(value.asBoolean());
                    return value.asText("");
                }
            }
            return "";
        }
        if ("input".equals(cellType)) {
            // Front renders the placeholder as faint gray-italic filler text.
            return textOf(cell, "placeholder", "");
        }
        // checkbox / eraSelect are drawn as widgets, not here (see FormTableCellWidgetDrawer).
        return textOf(cell, "text", "");
    }

    /**
     * Cell background, mirroring the frontend {@code resolveBackground} (#353): cell style wins;
     * header falls back to {@code headerStyle.backgroundColor} then {@code #f3f4f6}; footer to
     * {@code #f9fafb}; repeated body rows use zebra {@code odd/evenRowColor} by record index.
     * Non-repeated body rows ({@code recordIdx < 0}) get no background.
     */
    static String resolveBgColor(
            JsonNode cell,
            String role,
            JsonNode headerStyle,
            int recordIdx,
            String oddRowColor,
            String evenRowColor) {
        JsonNode style = cell.get("style");
        if (style != null) {
            String bg = textOf(style, "backgroundColor", "");
            if (!bg.isEmpty()) return bg;
        }
        if ("header".equals(role)) {
            String hb = headerStyle != null ? textOf(headerStyle, "backgroundColor", "") : "";
            return hb.isEmpty() ? DEFAULT_HEADER_BG : hb;
        }
        if ("footer".equals(role)) {
            return DEFAULT_FOOTER_BG;
        }
        if ("body".equals(role) && recordIdx >= 0) {
            return recordIdx % 2 == 0 ? oddRowColor : evenRowColor;
        }
        return "";
    }

    /**
     * Element-level sub-style object ({@code headerStyle}/{@code bodyStyle}), top level or props.
     */
    static JsonNode elementSubStyle(JsonNode el, String key) {
        if (el.has(key)) return el.get(key);
        JsonNode props = el.get("props");
        return props != null ? props.get(key) : null;
    }

    /** Alignment: cell.style.textAlign → column.align → "left". */
    static String resolveTextAlign(JsonNode cellStyle, JsonNode col) {
        if (cellStyle != null) {
            String a = textOf(cellStyle, "textAlign", "");
            if (!a.isEmpty()) return a;
        }
        if (col != null) {
            String a = textOf(col, "align", "");
            if (!a.isEmpty()) return a;
        }
        return "left";
    }

    /** Font size: cell.style → column.style → headerStyle (header rows) → default 8pt. */
    static float resolveFontSize(
            JsonNode cellStyle, JsonNode col, JsonNode headerStyle, String role) {
        if (cellStyle != null && cellStyle.hasNonNull("fontSize")) {
            return floatOf(cellStyle, "fontSize", DEFAULT_FONT_SIZE);
        }
        JsonNode colStyle = col != null ? col.get("style") : null;
        if (colStyle != null && colStyle.hasNonNull("fontSize")) {
            return floatOf(colStyle, "fontSize", DEFAULT_FONT_SIZE);
        }
        if ("header".equals(role) && headerStyle != null && headerStyle.hasNonNull("fontSize")) {
            return floatOf(headerStyle, "fontSize", DEFAULT_FONT_SIZE);
        }
        return DEFAULT_FONT_SIZE;
    }

    /** Text color: cell.style → column.style → headerStyle (header rows) → black. */
    static Color resolveTextColor(
            JsonNode cellStyle, JsonNode col, JsonNode headerStyle, String role) {
        String c = cellStyle != null ? textOf(cellStyle, "color", "") : "";
        if (c.isEmpty() && col != null) {
            JsonNode colStyle = col.get("style");
            if (colStyle != null) c = textOf(colStyle, "color", "");
        }
        if (c.isEmpty() && "header".equals(role) && headerStyle != null) {
            c = textOf(headerStyle, "color", "");
        }
        return parseHexColor(c, Color.BLACK);
    }

    /**
     * Bold: header/footer default to bold (unless {@code headerStyle.fontWeight} says otherwise);
     * body follows {@code bodyStyle.fontWeight}. Mirrors the frontend {@code resolveFontWeight}.
     */
    static boolean resolveBold(JsonNode headerStyle, JsonNode bodyStyle, String role) {
        if ("header".equals(role) || "footer".equals(role)) {
            if (headerStyle != null && headerStyle.hasNonNull("fontWeight")) {
                return isBold(headerStyle);
            }
            return true;
        }
        return isBold(bodyStyle);
    }

    static Color parseHexColor(String hex, Color defaultColor) {
        if (hex == null || hex.isEmpty()) return defaultColor;
        try {
            if (hex.startsWith("#") && hex.length() == 7) {
                return new Color(
                        Integer.parseInt(hex.substring(1, 3), 16),
                        Integer.parseInt(hex.substring(3, 5), 16),
                        Integer.parseInt(hex.substring(5, 7), 16));
            }
        } catch (NumberFormatException e) {
            // fall through
        }
        return defaultColor;
    }

    static float computeTextX(float cellX, float cellW, float textW, String align) {
        return switch (align) {
            case "center" -> cellX + (cellW - textW) / 2;
            case "right" -> cellX + cellW - textW - CELL_PADDING_PT;
            default -> cellX + CELL_PADDING_PT;
        };
    }

    static float computeTextY(float cellY, float cellH, float fontSize, String verticalAlign) {
        return switch (verticalAlign) {
            case "top" -> cellY - fontSize - CELL_PADDING_PT;
            case "bottom" -> cellY - cellH + CELL_PADDING_PT;
            default -> cellY - (cellH + fontSize) / 2; // middle
        };
    }

    static float estimateTextWidth(String text, PDFont font, float fontSize) {
        try {
            return font.getStringWidth(text) / 1000f * fontSize;
        } catch (IOException e) {
            return text.length() * fontSize * 0.5f;
        }
    }

    /**
     * Resolve an array field that may exist at element top level or in props. V2 elements store
     * columns/rows at top level; props-wrapped format is also supported.
     */
    static JsonNode resolveArray(JsonNode el, String fieldName) {
        JsonNode node = el.get(fieldName);
        if (node != null && node.isArray()) return node;
        JsonNode props = el.get("props");
        if (props != null) {
            node = props.get(fieldName);
            if (node != null && node.isArray()) return node;
        }
        return null;
    }
}
