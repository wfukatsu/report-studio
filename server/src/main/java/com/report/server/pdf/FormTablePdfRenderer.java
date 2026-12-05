package com.report.server.pdf;

import static com.report.server.pdf.FormTableStyleResolver.*;
import static com.report.server.pdf.PdfUtils.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.util.Matrix;

/**
 * Renders formTable elements to PDF.
 *
 * <p>Iterates rows and cells from the V2 FormTableElement structure ({@code columns[]}, {@code
 * rows[]}, {@code cells[]}), expanding repeated body rows when {@code dataSource} binds an array.
 * Cell style/text resolution lives in {@link FormTableStyleResolver}; checkbox/eraSelect widget
 * drawing lives in {@link FormTableCellWidgetDrawer}.
 */
public final class FormTablePdfRenderer implements ElementPdfRenderer {

    private static final float MM_TO_PT = SectionRenderHelper.MM_TO_PT;
    private static final Color DEFAULT_BORDER_COLOR = Color.BLACK;
    private static final float DEFAULT_BORDER_WIDTH = 0.3f;
    // Cell-widget parity constants (front CellContent, Renderer.tsx) — #373
    private static final Color INPUT_PLACEHOLDER_COLOR = new Color(0x9c, 0xa3, 0xaf); // #9ca3af
    private static final float ITALIC_SHEAR = 0.21f; // ~12° synthetic italic (matches #368)

    /** Immutable cell bounds in PDF points (package-private for widget drawer). */
    record CellBounds(float x, float y, float w, float h) {}

    /**
     * A row slot in the rendered table: the template {@code row}, the {@code data} object its
     * dataField cells resolve against, and its {@code recordIdx} (0-based for repeated body rows,
     * -1 for header/footer or non-repeated body).
     */
    private record RowCtx(JsonNode row, JsonNode data, int recordIdx) {}

    @Override
    public String kind() {
        return "formTable";
    }

    @Override
    public void render(
            PDPageContentStream cs,
            JsonNode el,
            float x,
            float y,
            float w,
            float h,
            float pageHeight,
            PDDocument doc,
            Map<String, PDFont> fontCache)
            throws IOException {
        JsonNode columns = resolveArray(el, "columns");
        JsonNode rows = resolveArray(el, "rows");
        if (columns == null || rows == null || columns.isEmpty() || rows.isEmpty()) {
            renderBorder(cs, x, y, w, h);
            return;
        }

        JsonNode props = el.get("props");
        Color borderColor =
                parseHexColor(
                        props != null
                                ? textOf(props, "borderColor", "")
                                : textOf(el, "borderColor", ""),
                        DEFAULT_BORDER_COLOR);
        float borderWidth =
                props != null
                        ? floatOf(props, "borderWidth", DEFAULT_BORDER_WIDTH)
                        : floatOf(el, "borderWidth", DEFAULT_BORDER_WIDTH);

        JsonNode formData = el.get("_formData");

        // Row expansion (#352): repeat body rows once per bound record (header/footer once)
        String dataSource =
                props != null ? textOf(props, "dataSource", "") : textOf(el, "dataSource", "");
        JsonNode records = null;
        if (!dataSource.isEmpty() && formData != null) {
            JsonNode arr = formData.get(dataSource);
            if (arr != null && arr.isArray()) records = arr;
        }
        int maxItems = props != null ? intOf(props, "maxItems", 0) : intOf(el, "maxItems", 0);
        List<RowCtx> plan = buildRowPlan(rows, records, maxItems, formData);

        float[] colXPt = computeColumnOffsets(columns, x);
        float[] colWidthPt = computeColumnWidths(columns);
        float[] rowYPt = computeRowOffsets(plan, y);
        float[] rowHeightPt = computeRowHeights(plan);

        cs.saveGraphicsState();
        try {
            renderCellBackgrounds(cs, el, plan, columns, colXPt, colWidthPt, rowYPt, rowHeightPt);
            renderCellText(
                    cs, el, plan, columns, colXPt, colWidthPt, rowYPt, rowHeightPt, doc, fontCache);
            renderCellWidgets(
                    cs, el, plan, columns, colXPt, colWidthPt, rowYPt, rowHeightPt, doc, fontCache);
            renderCellBorders(
                    cs,
                    plan,
                    columns,
                    colXPt,
                    colWidthPt,
                    rowYPt,
                    rowHeightPt,
                    borderColor,
                    borderWidth);
        } finally {
            cs.restoreGraphicsState();
        }
    }

    // ── Row plan (expansion) ──────────────────────────────────────────────────

    private static List<RowCtx> buildRowPlan(
            JsonNode rows, JsonNode records, int maxItems, JsonNode root) {
        List<JsonNode> header = new ArrayList<>();
        List<JsonNode> body = new ArrayList<>();
        List<JsonNode> footer = new ArrayList<>();
        for (JsonNode row : rows) {
            String role = textOf(row, "role", "body");
            if ("header".equals(role)) header.add(row);
            else if ("footer".equals(role)) footer.add(row);
            else body.add(row);
        }

        List<RowCtx> plan = new ArrayList<>();
        for (JsonNode row : header) plan.add(new RowCtx(row, root, -1));
        if (records != null) {
            int n = maxItems > 0 ? Math.min(maxItems, records.size()) : records.size();
            for (int i = 0; i < n; i++) {
                JsonNode rec = records.get(i);
                for (JsonNode row : body) plan.add(new RowCtx(row, rec, i));
            }
        } else {
            for (JsonNode row : body) plan.add(new RowCtx(row, root, -1));
        }
        for (JsonNode row : footer) plan.add(new RowCtx(row, root, -1));
        return plan;
    }

    // ── Column/Row geometry ───────────────────────────────────────────────────

    private static float[] computeColumnOffsets(JsonNode columns, float startX) {
        float[] offsets = new float[columns.size()];
        float currentX = startX;
        for (int i = 0; i < columns.size(); i++) {
            offsets[i] = currentX;
            currentX += floatOf(columns.get(i), "width", 20f) * MM_TO_PT;
        }
        return offsets;
    }

    private static float[] computeColumnWidths(JsonNode columns) {
        float[] widths = new float[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            widths[i] = floatOf(columns.get(i), "width", 20f) * MM_TO_PT;
        }
        return widths;
    }

    private static float[] computeRowOffsets(List<RowCtx> plan, float startY) {
        float[] offsets = new float[plan.size()];
        float currentY = startY;
        for (int i = 0; i < plan.size(); i++) {
            offsets[i] = currentY;
            currentY -= floatOf(plan.get(i).row(), "height", 8f) * MM_TO_PT;
        }
        return offsets;
    }

    private static float[] computeRowHeights(List<RowCtx> plan) {
        float[] heights = new float[plan.size()];
        for (int i = 0; i < plan.size(); i++) {
            heights[i] = floatOf(plan.get(i).row(), "height", 8f) * MM_TO_PT;
        }
        return heights;
    }

    private static CellBounds computeCellBounds(
            int colIdx,
            int rowIdx,
            JsonNode cell,
            int totalCols,
            int totalRows,
            float[] colXPt,
            float[] colWidthPt,
            float[] rowYPt,
            float[] rowHeightPt) {
        int colspan = Math.max(1, intOf(cell, "colspan", 1));
        int rowspan = Math.max(1, intOf(cell, "rowspan", 1));

        float cellW = 0;
        for (int c = colIdx; c < Math.min(colIdx + colspan, totalCols); c++) {
            cellW += colWidthPt[c];
        }
        float cellH = 0;
        for (int r = rowIdx; r < Math.min(rowIdx + rowspan, totalRows); r++) {
            cellH += rowHeightPt[r];
        }
        return new CellBounds(colXPt[colIdx], rowYPt[rowIdx], cellW, cellH);
    }

    // ── Rendering passes ──────────────────────────────────────────────────────

    private static void renderCellBackgrounds(
            PDPageContentStream cs,
            JsonNode el,
            List<RowCtx> plan,
            JsonNode columns,
            float[] colXPt,
            float[] colWidthPt,
            float[] rowYPt,
            float[] rowHeightPt)
            throws IOException {
        JsonNode headerStyle = elementSubStyle(el, "headerStyle");
        String oddRowColor = elementTextOf(el, "oddRowColor", "");
        String evenRowColor = elementTextOf(el, "evenRowColor", "");

        for (int rowIdx = 0; rowIdx < plan.size(); rowIdx++) {
            RowCtx ctx = plan.get(rowIdx);
            JsonNode row = ctx.row();
            String role = textOf(row, "role", "body");
            JsonNode cells = row.get("cells");
            if (cells == null || !cells.isArray()) continue;

            for (int colIdx = 0; colIdx < Math.min(cells.size(), columns.size()); colIdx++) {
                JsonNode cell = cells.get(colIdx);
                if (isMergedInto(cell)) continue;

                String bgColor =
                        resolveBgColor(
                                cell,
                                role,
                                headerStyle,
                                ctx.recordIdx(),
                                oddRowColor,
                                evenRowColor);
                if (bgColor == null || bgColor.isBlank()) continue;

                Color bg = parseHexColor(bgColor, null);
                if (bg == null) continue;

                CellBounds bounds =
                        computeCellBounds(
                                colIdx,
                                rowIdx,
                                cell,
                                columns.size(),
                                plan.size(),
                                colXPt,
                                colWidthPt,
                                rowYPt,
                                rowHeightPt);

                cs.setNonStrokingColor(bg);
                cs.addRect(bounds.x(), bounds.y() - bounds.h(), bounds.w(), bounds.h());
                cs.fill();
            }
        }
    }

    private static void renderCellText(
            PDPageContentStream cs,
            JsonNode el,
            List<RowCtx> plan,
            JsonNode columns,
            float[] colXPt,
            float[] colWidthPt,
            float[] rowYPt,
            float[] rowHeightPt,
            PDDocument doc,
            Map<String, PDFont> fontCache)
            throws IOException {
        JsonNode headerStyle = elementSubStyle(el, "headerStyle");
        JsonNode bodyStyle = elementSubStyle(el, "bodyStyle");

        for (int rowIdx = 0; rowIdx < plan.size(); rowIdx++) {
            RowCtx ctx = plan.get(rowIdx);
            JsonNode row = ctx.row();
            JsonNode rowData = ctx.data();
            String role = textOf(row, "role", "body");
            JsonNode cells = row.get("cells");
            if (cells == null || !cells.isArray()) continue;

            for (int colIdx = 0; colIdx < Math.min(cells.size(), columns.size()); colIdx++) {
                JsonNode cell = cells.get(colIdx);
                if (isMergedInto(cell)) continue;

                String cellType = textOf(cell, "type", "label");
                if ("checkbox".equals(cellType) || "eraSelect".equals(cellType)) continue;

                String text = resolveCellText(cell, rowData);
                if (text == null || text.isEmpty()) continue;

                CellBounds bounds =
                        computeCellBounds(
                                colIdx,
                                rowIdx,
                                cell,
                                columns.size(),
                                plan.size(),
                                colXPt,
                                colWidthPt,
                                rowYPt,
                                rowHeightPt);

                JsonNode style = cell.get("style");
                JsonNode col = columns.get(colIdx);
                float fontSize = resolveFontSize(style, col, headerStyle, role);
                boolean bold = resolveBold(headerStyle, bodyStyle, role);
                String fontFamily = style != null ? textOf(style, "fontFamily", "") : "";
                PDFont font = FontProvider.getFontForFamily(doc, fontCache, fontFamily, bold);

                boolean isInput = "input".equals(cellType);
                Color textColor =
                        isInput
                                ? INPUT_PLACEHOLDER_COLOR
                                : resolveTextColor(style, col, headerStyle, role);
                boolean italic =
                        isInput
                                || "italic"
                                        .equals(
                                                style != null
                                                        ? textOf(style, "fontStyle", "")
                                                        : "");
                String textAlign = resolveTextAlign(style, col);
                String verticalAlign =
                        style != null ? textOf(style, "verticalAlign", "middle") : "middle";

                float availableWidth = bounds.w() - 2 * CELL_PADDING_PT;
                if (availableWidth <= 0) continue;
                String truncated = truncateToWidth(text, font, fontSize, availableWidth);

                float textWidth = estimateTextWidth(truncated, font, fontSize);
                float textX = computeTextX(bounds.x(), bounds.w(), textWidth, textAlign);
                float textY = computeTextY(bounds.y(), bounds.h(), fontSize, verticalAlign);

                cs.beginText();
                cs.setFont(font, fontSize);
                cs.setNonStrokingColor(textColor);
                if (italic) {
                    cs.setTextMatrix(new Matrix(1, 0, ITALIC_SHEAR, 1, textX, textY));
                } else {
                    cs.newLineAtOffset(textX, textY);
                }
                cs.showText(truncated);
                cs.endText();
            }
        }
    }

    private static void renderCellWidgets(
            PDPageContentStream cs,
            JsonNode el,
            List<RowCtx> plan,
            JsonNode columns,
            float[] colXPt,
            float[] colWidthPt,
            float[] rowYPt,
            float[] rowHeightPt,
            PDDocument doc,
            Map<String, PDFont> fontCache)
            throws IOException {
        JsonNode headerStyle = elementSubStyle(el, "headerStyle");
        PDFont font = FontProvider.getFont(doc, fontCache);

        for (int rowIdx = 0; rowIdx < plan.size(); rowIdx++) {
            RowCtx ctx = plan.get(rowIdx);
            JsonNode row = ctx.row();
            JsonNode rowData = ctx.data();
            String role = textOf(row, "role", "body");
            JsonNode cells = row.get("cells");
            if (cells == null || !cells.isArray()) continue;

            for (int colIdx = 0; colIdx < Math.min(cells.size(), columns.size()); colIdx++) {
                JsonNode cell = cells.get(colIdx);
                if (isMergedInto(cell)) continue;
                String cellType = textOf(cell, "type", "label");
                boolean isCheckbox = "checkbox".equals(cellType);
                boolean isEra = "eraSelect".equals(cellType);
                if (!isCheckbox && !isEra) continue;

                CellBounds bounds =
                        computeCellBounds(
                                colIdx,
                                rowIdx,
                                cell,
                                columns.size(),
                                plan.size(),
                                colXPt,
                                colWidthPt,
                                rowYPt,
                                rowHeightPt);

                if (isCheckbox) {
                    JsonNode col = columns.get(colIdx);
                    float labelSize = resolveFontSize(cell.get("style"), col, headerStyle, role);
                    FormTableCellWidgetDrawer.drawCheckboxCell(
                            cs, font, cell, rowData, bounds, labelSize);
                } else {
                    FormTableCellWidgetDrawer.drawEraSelectCell(cs, font, cell, rowData, bounds);
                }
            }
        }
    }

    private static void renderCellBorders(
            PDPageContentStream cs,
            List<RowCtx> plan,
            JsonNode columns,
            float[] colXPt,
            float[] colWidthPt,
            float[] rowYPt,
            float[] rowHeightPt,
            Color borderColor,
            float borderWidth)
            throws IOException {
        cs.setStrokingColor(borderColor);
        cs.setLineWidth(borderWidth * MM_TO_PT);

        for (int rowIdx = 0; rowIdx < plan.size(); rowIdx++) {
            JsonNode row = plan.get(rowIdx).row();
            JsonNode cells = row.get("cells");
            if (cells == null || !cells.isArray()) continue;

            for (int colIdx = 0; colIdx < Math.min(cells.size(), columns.size()); colIdx++) {
                JsonNode cell = cells.get(colIdx);
                if (isMergedInto(cell)) continue;

                CellBounds bounds =
                        computeCellBounds(
                                colIdx,
                                rowIdx,
                                cell,
                                columns.size(),
                                plan.size(),
                                colXPt,
                                colWidthPt,
                                rowYPt,
                                rowHeightPt);

                cs.addRect(bounds.x(), bounds.y() - bounds.h(), bounds.w(), bounds.h());
            }
        }
        cs.stroke();
    }
}
