package com.sprig.ui;

import org.commonmark.Extension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MathExtensionTest {
    private final List<Extension> extensions = List.of(new MathExtension());
    private final Parser parser = Parser.builder().extensions(extensions).build();
    private final HtmlRenderer renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).build();

    private String render(String markdown) {
        return renderer.render(parser.parse(markdown));
    }

    @Test
    void preservesTexBeforeMarkdownEscapesAndEmphasis() {
        for (String source : List.of("$a_i * b_j * c$", "\\(\\frac{x}{y}\\)", "$a+\\$b$")) {
            String html = render("公式" + source + "。");
            assertTrue(html.contains("<span class=\"sprig-math\">" + source + "</span>"), html);
        }
    }

    @Test
    void preservesMultilineDisplaySource() {
        for (String source : List.of("$$\na\n+ b\n- c\n$$", "$$\n\\begin{matrix}a & b\\\\c & d\\end{matrix}\n$$",
                "\\[\n\\int_0^1 x dx\n\\]")) {
            String html = render(source);
            assertTrue(html.contains("<span class=\"sprig-math display\">" + source.replace("&", "&amp;") + "</span>"), html);
        }
    }

    @Test
    void ignoresCodeCurrencyEscapedAndIncompleteDelimiters() {
        for (String source : List.of("花费 $5 到 $10", "\\$x\\$", "示例 $x", "$$x$", "`$x$`",
                "```tex\n$$x$$\n```")) {
            assertFalse(render(source).contains("sprig-math"), source);
        }
    }

    @Test
    void keepsUnclosedDelimitersWhileStreaming() {
        assertTrue(render("\\(a").contains("\\(a"));
        assertTrue(render("$$\na * b * c\n\n# heading").contains("$$\na * b * c</p>\n<h1>heading</h1>"));
    }

    @Test
    void escapesMarkupInsideFormula() {
        String html = render("$<script>alert(1)</script>$");
        assertTrue(html.contains("&lt;script&gt;"));
        assertFalse(html.contains("<script>"));
    }
}
