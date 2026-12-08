package com.sprig.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkdownRenderProbeTest {

    private final MarkdownRenderService service = new MarkdownRenderService();

    @Test
    void rendersGfmTableAndEscapesRawHtml() {
        String md = """
                | 列A | 列B |
                | --- | --- |
                | 值1 | 值2 |

                <script>alert('xss')</script>
                [危险链接](javascript:alert(1))
                """;
        String html = service.renderToBodyHtml(md);

        assertTrue(html.contains("<table>"));
        assertTrue(html.contains("<td>值1</td>"));
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertFalse(html.contains("javascript:alert"));
    }

    @Test
    void embedsLightAndDarkThemesWithStrictCsp() {
        String lightDoc = service.renderFullDocument("# 标题", MarkdownRenderService.Theme.LIGHT);
        assertTrue(lightDoc.contains("#E5E2DA"));
        assertTrue(lightDoc.contains("Content-Security-Policy"));

        String darkDoc = service.renderFullDocument("# 标题", MarkdownRenderService.Theme.DARK);
        assertTrue(darkDoc.contains("#262626"));
        assertTrue(darkDoc.contains("#FFE6B7"));
    }
}
