package com.report.server.pdf;

import static com.report.server.pdf.FormTableStyleResolver.CELL_PADDING_PT;
import static com.report.server.pdf.FormTableStyleResolver.estimateTextWidth;
import static com.report.server.pdf.PdfUtils.textOf;

import com.fasterxml.jackson.databind.JsonNode;
import java.awt.Color;
import java.io.IOException;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDFont;

/**
 * Draws non-text formTable cell widgets ({@code checkbox} and {@code eraSelect}) mirroring the
 * frontend {@code CellContent} geometry (#373). Package-private collaborator extracted from {@link
 * FormTablePdfRenderer}.
 */
final class FormTableCellWidgetDrawer {

    private static final float MM_TO_PT = SectionRenderHelper.MM_TO_PT;
    private static final String[] DEFAULT_ERAS = {"明", "大", "昭", "平", "令"};
    private static final float CHECKBOX_SIZE_PT = 3f * MM_TO_PT;
    private static final float CHECKBOX_BORDER_PT = 0.25f * MM_TO_PT;
    private static final float CHECKMARK_FONT_PT = 2.2f * MM_TO_PT;
    private static final float CHECKBOX_GAP_PT = 0.5f * MM_TO_PT;
    private static final float ERA_FONT_PT = 2f * MM_TO_PT;
    private static final float ERA_GAP_PT = 0.2f * MM_TO_PT;

    private FormTableCellWidgetDrawer() {}

    /** Bordered box, centered checkmark when checked, then the optional label to its right. */
    static void drawCheckboxCell(
            PDPageContentStream cs,
            PDFont font,
            JsonNode cell,
            JsonNode rowData,
            FormTablePdfRenderer.CellBounds bounds,
            float labelSize)
            throws IOException {
        boolean checked = cell.path("checked").asBoolean(false);
        String ds = textOf(cell, "checkboxDataSource", "");
        if (!ds.isEmpty() && rowData != null) {
            JsonNode val = SectionRenderHelper.resolveDataPath(rowData, ds);
            checked = val != null && !val.isNull() && !val.asText("").isEmpty();
        }

        float boxX = bounds.x() + CELL_PADDING_PT;
        float centerY = bounds.y() - bounds.h() / 2;
        float boxBottom = centerY - CHECKBOX_SIZE_PT / 2;

        cs.setStrokingColor(Color.BLACK);
        cs.setLineWidth(CHECKBOX_BORDER_PT);
        cs.addRect(boxX, boxBottom, CHECKBOX_SIZE_PT, CHECKBOX_SIZE_PT);
        cs.stroke();

        if (checked) {
            String mark = textOf(cell, "checkmark", "✓");
            if (!mark.isEmpty()) {
                float markW = estimateTextWidth(mark, font, CHECKMARK_FONT_PT);
                float markX = boxX + (CHECKBOX_SIZE_PT - markW) / 2;
                cs.beginText();
                cs.setFont(font, CHECKMARK_FONT_PT);
                cs.setNonStrokingColor(Color.BLACK);
                cs.newLineAtOffset(markX, centerY - CHECKMARK_FONT_PT * 0.35f);
                cs.showText(mark);
                cs.endText();
            }
        }

        String label = textOf(cell, "text", "");
        if (!label.isEmpty()) {
            float labelX = boxX + CHECKBOX_SIZE_PT + CHECKBOX_GAP_PT;
            cs.beginText();
            cs.setFont(font, labelSize);
            cs.setNonStrokingColor(Color.BLACK);
            cs.newLineAtOffset(labelX, centerY - labelSize * 0.35f);
            cs.showText(label);
            cs.endText();
        }
    }

    /**
     * Era markers spread across the cell: {@code row} layout distributes items horizontally (each
     * centered in an equal slot), {@code column} stacks them vertically. Each item is a ○/● marker
     * and the era name drawn as separate glyph runs with a 0.2mm gap (front flex gap).
     */
    static void drawEraSelectCell(
            PDPageContentStream cs,
            PDFont font,
            JsonNode cell,
            JsonNode rowData,
            FormTablePdfRenderer.CellBounds bounds)
            throws IOException {
        String ds = textOf(cell, "eraDataSource", "");
        String selected = "";
        if (!ds.isEmpty() && rowData != null) {
            JsonNode val = SectionRenderHelper.resolveDataPath(rowData, ds);
            if (val != null && !val.isNull()) selected = val.asText("");
        }
        String layout = textOf(cell, "eraLayout", "column");
        boolean rowLayout = "row".equals(layout);
        int count = DEFAULT_ERAS.length;

        cs.setNonStrokingColor(Color.BLACK);
        for (int i = 0; i < count; i++) {
            String era = DEFAULT_ERAS[i];
            String marker = era.equals(selected) ? "●" : "○";
            float markerW = estimateTextWidth(marker, font, ERA_FONT_PT);
            float eraW = estimateTextWidth(era, font, ERA_FONT_PT);
            float itemW = markerW + ERA_GAP_PT + eraW;

            float itemX;
            float centerY;
            if (rowLayout) {
                float slotW = bounds.w() / count;
                itemX = bounds.x() + slotW * i + Math.max(0, (slotW - itemW) / 2);
                centerY = bounds.y() - bounds.h() / 2;
            } else {
                float slotH = bounds.h() / count;
                itemX = bounds.x() + CELL_PADDING_PT;
                centerY = bounds.y() - slotH * i - slotH / 2;
            }
            float baselineY = centerY - ERA_FONT_PT * 0.35f;

            cs.beginText();
            cs.setFont(font, ERA_FONT_PT);
            cs.newLineAtOffset(itemX, baselineY);
            cs.showText(marker);
            cs.endText();

            cs.beginText();
            cs.setFont(font, ERA_FONT_PT);
            cs.newLineAtOffset(itemX + markerW + ERA_GAP_PT, baselineY);
            cs.showText(era);
            cs.endText();
        }
    }
}
