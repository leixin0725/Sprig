package com.sprig.ui;

import org.commonmark.renderer.html.HtmlWriter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmojiRendererTest {
    @Test
    void keepsEachUnicodeClusterIntactUnderOneLocalImage() {
        String source = "🎯🗺️⚠️👨‍👩‍👧‍👦👍🏽🇨🇳1️⃣🏳️‍🌈";
        String html = render(source);
        assertEquals(8, html.split("class=\"sprig-emoji\"", -1).length - 1);
        assertEquals(8, html.split("data:image/png;base64,iVBOR", -1).length - 1);
        assertEquals(source, html.replaceAll("<[^>]+>", ""));
        assertTrue(html.contains(">👨‍👩‍👧‍👦</span>"));
    }

    @Test
    void respectsTextPresentationAndEscapesSurroundingText() {
        String html = render("<©™字母 ABC 123 ⚠\uFE0E>&🎯<script>");
        assertTrue(html.startsWith("&lt;©™字母 ABC 123 ⚠\uFE0E&gt;&amp;<span "));
        assertTrue(html.endsWith(">🎯</span>&lt;script&gt;"));
    }

    private String render(String text) {
        StringBuilder output = new StringBuilder();
        EmojiRenderer.write(new HtmlWriter(output), text);
        return output.toString();
    }
}
