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

    @Test
    void supportsInlineFormattingAndKeepsCodeLiteral() {
        String html = service.renderToBodyHtml("""
                ~~删除~~ ==高亮== <a onclick="alert(1)">危险</a>
                第二行

                - [x] 已完成
                - [ ] 待办

                ~~~javascript
                const str = "==原文==";
                ~~~
                """);
        assertTrue(html.contains("<del>删除</del>"));
        assertTrue(html.contains("<mark>高亮</mark>"));
        assertTrue(html.contains("==原文=="));
        assertTrue(html.contains("language-javascript"));
        assertTrue(html.contains("<br>"));
        assertTrue(html.contains("type=\"checkbox\""));
        assertTrue(html.contains("checked"));
        assertFalse(html.contains("<a onclick"));
    }

    @Test
    void doesNotExposeContentUrlsToWebKit() {
        String html = service.renderToBodyHtml("""
                ![本地](files/a.png)
                ![外链](https://example.com/a.png)
                ![伪造](data:image/png;base64,AAAA)
                [跳转](file:///C:/windows/win.ini)

                <button data-action="accept" data-id="1">恶意操作</button>
                """);
        assertTrue(html.contains("data-image=\"files/a.png\""));
        assertFalse(html.contains(" src="));
        assertFalse(html.contains(" href="));
        assertFalse(html.contains("example.com"));
        assertFalse(html.contains("data:image"));
        assertFalse(html.contains("<button"));
    }

    @Test
    void usesOnlyPackagedScriptsAndReferenceHeadingColors() {
        String page = service.readingDocument(MarkdownRenderService.Theme.DARK);
        String csp = page.substring(page.indexOf("default-src"), page.indexOf("<style>"));
        assertTrue(csp.contains("default-src 'none'"));
        assertTrue(csp.contains("script-src 'sha256-"));
        assertFalse(csp.contains("'unsafe-eval'"));
        assertFalse(csp.contains("script-src 'unsafe-inline'"));
        for (String color : "#D04255 #D5763F #E5B567 #A8C373 #6C99BB #9E86C8".split(" ")) {
            assertTrue(MarkdownRenderService.palette(MarkdownRenderService.Theme.DARK).contains(color));
        }
        for (String color : "#9B4050 #A24A32 #845B00 #506D35 #3D6683 #77558E".split(" ")) {
            assertTrue(MarkdownRenderService.palette(MarkdownRenderService.Theme.LIGHT).contains(color));
        }
    }

    @Test
    void rendersTableImmediatelyFollowingParagraphAndInsideBlockquote() {
        String md = """
                常见统计量（p24–25）：
                | 名称 | 定义 | 反映 |
                |---|---|---|
                | 样本均值 | $\\bar{X} = \\frac{1}{n}\\sum X_i$ | 总体均值 |
                > 关系：$A_1 = \\bar{X}$。

                > 引用内说明：
                > | 列1 | 列2 |
                > |---|---|
                > | 值1 | 值2 |
                """;
        String html = service.renderToBodyHtml(md);

        assertTrue(html.contains("<p>常见统计量（p24–25）：</p>"), html);
        assertTrue(html.contains("<table>"), html);
        assertTrue(html.contains("<th>名称</th>"), html);
        assertTrue(html.contains("class=\"sprig-math\">$\\bar{X} = \\frac{1}{n}\\sum X_i$</span>"), html);
        assertTrue(html.contains("<blockquote>\n<p>关系："), html);
        assertTrue(html.contains("<blockquote>\n<p>引用内说明：</p>\n<table>"), html);
    }

    @Test
    void doesNotAlterTablesInsideCodeBlocksOrUnclosedMath() {
        String md = """
                ```markdown
                标题：
                | A | B |
                |---|---|
                | 1 | 2 |
                ```

                $$
                x + y

                说明：
                | C | D |
                |---|---|
                | 3 | 4 |
                """;
        String html = service.renderToBodyHtml(md);

        assertTrue(html.contains("标题：\n| A | B |\n|---|---|\n| 1 | 2 |"), html);
        assertTrue(html.contains("<table>"), html);
        assertTrue(html.contains("<th>C</th>"), html);
    }

    @Test
    void requiresTwoTildesForStrikethrough() {
        String html = service.renderToBodyHtml("例1：X~N(μ,σ²)的联合密度；例2：X~B(1,p)；~~删除~~");

        assertTrue(html.contains("X~N(μ,σ²)的联合密度；例2：X~B(1,p)"), html);
        assertTrue(html.contains("<del>删除</del>"), html);
        assertFalse(html.contains("<del>N("), html);
    }
}
