package com.sprig.ui;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Node;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

/**
 * 阶段 00 Markdown 渲染服务：使用 commonmark-java + GFM 表格扩展，转义原始 HTML 并内联双主题样式。
 */
public final class MarkdownRenderService {

    public enum Theme {
        LIGHT("/styles/markdown-light.css"),
        DARK("/styles/markdown-dark.css");

        private final String resourcePath;

        Theme(String resourcePath) {
            this.resourcePath = resourcePath;
        }

        public String resourcePath() {
            return resourcePath;
        }
    }

    private final Parser parser;
    private final HtmlRenderer renderer;
    private final String lightCss;
    private final String darkCss;

    public MarkdownRenderService() {
        List<Extension> extensions = List.of(TablesExtension.create());
        this.parser = Parser.builder().extensions(extensions).build();
        this.renderer = HtmlRenderer.builder()
                .extensions(extensions)
                .escapeHtml(true)
                .sanitizeUrls(true)
                .build();
        this.lightCss = loadCss(Theme.LIGHT.resourcePath());
        this.darkCss = loadCss(Theme.DARK.resourcePath());
    }

    public String renderToBodyHtml(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        Node document = parser.parse(markdown);
        return renderer.render(document);
    }

    public String renderFullDocument(String markdown, Theme theme) {
        Objects.requireNonNull(theme, "theme must not be null");
        String css = theme == Theme.DARK ? darkCss : lightCss;
        String bodyHtml = renderToBodyHtml(markdown);
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                <meta charset="UTF-8">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline';">
                <style>
                %s
                </style>
                </head>
                <body>
                %s
                </body>
                </html>
                """.formatted(css, bodyHtml);
    }

    private static String loadCss(String resourcePath) {
        try (InputStream in = MarkdownRenderService.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                throw new IllegalStateException("Missing CSS resource on classpath: " + resourcePath);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load CSS resource: " + resourcePath, ex);
        }
    }
}
