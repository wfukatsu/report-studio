package com.report.server;

import static org.junit.jupiter.api.Assertions.*;

import com.report.server.testsupport.PdfProbe;
import java.io.IOException;
import org.junit.jupiter.api.Test;

/**
 * Parse-back tests for output-variant masking and visibility (issue #59). Asserts the masked/hidden
 * values that actually land in the PDF, not just the VariantContext unit behavior (covered by
 * VariantContextTest).
 */
class PdfVariantMaskingParseBackTest {

    private static final String TEMPLATE =
            """
        {"templates":[{
          "id":"t1","name":"Masking",
          "sections":[{
            "id":"s1","type":"page_base","name":"Base","y":0,"height":297,
            "elements":[
              {"id":"partial-el","kind":"text","name":"Account",
               "frame":{"x":20,"y":20,"width":100,"height":8,"rotation":0},
               "props":{"text":"1234567890","fontSize":12}},
              {"id":"replace-el","kind":"text","name":"Secret",
               "frame":{"x":20,"y":40,"width":100,"height":8,"rotation":0},
               "props":{"text":"社外秘テキスト","fontSize":12}},
              {"id":"masked-hidden-el","kind":"text","name":"MaskHidden",
               "frame":{"x":20,"y":60,"width":100,"height":8,"rotation":0},
               "props":{"text":"MASKHIDDENVALUE","fontSize":12}},
              {"id":"invisible-el","kind":"text","name":"Invisible",
               "frame":{"x":20,"y":80,"width":100,"height":8,"rotation":0},
               "props":{"text":"INVISIBLEVALUE","fontSize":12}}
            ]
          }],
          "variants":[{
            "variantId":"v-external","name":"社外向け",
            "visibilityOverrides":{"invisible-el":false},
            "maskingRules":[
              {"targetElementId":"partial-el","maskingType":"partial",
               "partialSpec":{"keepFirst":2,"keepLast":2}},
              {"targetElementId":"replace-el","maskingType":"fullReplace","replaceValue":"非公開"},
              {"targetElementId":"masked-hidden-el","maskingType":"hidden"}
            ]
          }]
        }]%s}""";

    @Test
    void withoutVariant_originalValuesRender() throws IOException {
        PdfProbe probe = PdfProbe.parse(PdfRenderer.render(TEMPLATE.formatted("")));
        assertTrue(probe.pageContains(0, "1234567890"));
        assertTrue(probe.pageContains(0, "社外秘テキスト"));
        assertTrue(probe.pageContains(0, "MASKHIDDENVALUE"));
        assertTrue(probe.pageContains(0, "INVISIBLEVALUE"));
    }

    @Test
    void partialMasking_keepsEdgesAndMasksMiddle() throws IOException {
        PdfProbe probe =
                PdfProbe.parse(
                        PdfRenderer.render(TEMPLATE.formatted(",\"_variantId\":\"v-external\"")));
        assertTrue(probe.pageContains(0, "12******90"), probe.pageText(0));
        assertFalse(probe.pageContains(0, "1234567890"));
    }

    @Test
    void fullReplaceMasking_replacesEntireValue() throws IOException {
        PdfProbe probe =
                PdfProbe.parse(
                        PdfRenderer.render(TEMPLATE.formatted(",\"_variantId\":\"v-external\"")));
        assertTrue(probe.pageContains(0, "非公開"), probe.pageText(0));
        assertFalse(probe.pageContains(0, "社外秘"));
    }

    @Test
    void hiddenMasking_andVisibilityOverride_removeTextEntirely() throws IOException {
        PdfProbe probe =
                PdfProbe.parse(
                        PdfRenderer.render(TEMPLATE.formatted(",\"_variantId\":\"v-external\"")));
        assertFalse(probe.pageContains(0, "MASKHIDDENVALUE"), probe.pageText(0));
        assertFalse(probe.pageContains(0, "INVISIBLEVALUE"), probe.pageText(0));
    }

    @Test
    void unknownVariantId_fallsBackToUnmasked() throws IOException {
        PdfProbe probe =
                PdfProbe.parse(
                        PdfRenderer.render(
                                TEMPLATE.formatted(",\"_variantId\":\"no-such-variant\"")));
        assertTrue(probe.pageContains(0, "1234567890"));
        assertTrue(probe.pageContains(0, "INVISIBLEVALUE"));
    }

    // ── V2 ReportDefinition variant masking (#554) ───────────────────────────

    @Test
    void v2Definition_masksDataFieldAndStaticTextAfterDataResolution() throws Exception {
        String v2Def =
                """
                {
                  "id": "v2-mask",
                  "metadata": {"documentName": "MaskTest"},
                  "pages": [{
                    "id": "p1", "name": "P1", "width": 210, "height": 297, "background": "#ffffff",
                    "sections": [{
                      "id": "s1", "sectionType": "body", "height": 297,
                      "elements": [
                        {
                          "id": "df-phone", "type": "dataField", "fieldKey": "customer.phone",
                          "position": {"x": 20, "y": 20}, "size": {"width": 100, "height": 10},
                          "zIndex": 0, "locked": false, "visible": true, "style": {"fontSize": 12}
                        },
                        {
                          "id": "txt-static", "type": "text", "content": "SECRET9999",
                          "position": {"x": 20, "y": 40}, "size": {"width": 100, "height": 10},
                          "zIndex": 0, "locked": false, "visible": true, "style": {"fontSize": 12}
                        },
                        {
                          "id": "txt-hidden", "type": "text", "content": "MUSTHIDE",
                          "position": {"x": 20, "y": 60}, "size": {"width": 100, "height": 10},
                          "zIndex": 0, "locked": false, "visible": true, "style": {"fontSize": 12}
                        }
                      ]
                    }]
                  }],
                  "outputVariants": [{
                    "id": "v-ext",
                    "name": "社外向け",
                    "hiddenElementIds": [],
                    "maskingRules": [
                      {"id": "r1", "targetElementId": "df-phone", "type": "partial", "keepFirst": 3, "keepLast": 2},
                      {"id": "r2", "targetElementId": "txt-static", "type": "partial", "keepFirst": 2, "keepLast": 2},
                      {"id": "r3", "targetElementId": "txt-hidden", "type": "hidden"}
                    ]
                  }]
                }
                """;
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var data = mapper.readTree("{\"customer\":{\"phone\":\"09012345678\"}}");
        String prepared = V2RenderSupport.prepare(mapper.readTree(v2Def), data, "v-ext");

        PdfProbe probe = PdfProbe.parse(PdfRenderer.renderDefinition(prepared));
        // Resolved phone value masked (NOT fieldKey "customer.phone")
        assertTrue(probe.pageContains(0, "090******78"), probe.pageText(0));
        assertFalse(probe.pageContains(0, "09012345678"));
        assertFalse(probe.pageContains(0, "customer.phone"));
        // Static V2 text element masked
        assertTrue(probe.pageContains(0, "SE******99"), probe.pageText(0));
        assertFalse(probe.pageContains(0, "SECRET9999"));
        // Hidden V2 text rule must not fall back to content
        assertFalse(probe.pageContains(0, "MUSTHIDE"), probe.pageText(0));
    }
}
