package com.sprig.ui;

import com.sprig.domain.AppTheme;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.html.HtmlRenderer;
import org.commonmark.renderer.html.HtmlWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** 聊天与文档共用 Markdown 解析和受限阅读页面。 */
public final class MarkdownRenderService {
    public enum Theme {
        LIGHT,
        DARK
    }

    private static final List<Extension> EXTENSIONS = List.of(
            TablesExtension.create(), StrikethroughExtension.create(), TaskListItemsExtension.create(), new MathExtension());
    private static final String BASE_CSS = ReadingFonts.css() + resource("/styles/markdown.css");
    private static final String LIGHT_CSS = resource("/styles/markdown-light.css");
    private static final String DARK_CSS = resource("/styles/markdown-dark.css");
    private final Parser parser = Parser.builder().extensions(EXTENSIONS).build();
    private final HtmlRenderer renderer = HtmlRenderer.builder()
            .extensions(EXTENSIONS)
            .escapeHtml(true)
            .sanitizeUrls(true)
            .softbreak("<br>\n")
            .attributeProviderFactory(context -> MarkdownRenderService::restrictResources)
            .nodeRendererFactory(context -> new HighlightRenderer(context.getWriter()))
            .build();

    private static void restrictResources(Node node, String tag, Map<String, String> attributes) {
        // 解析后的 URL 也不能直接交给 WebKit，图片稍后由 Java 校验工作区边界。
        if (node instanceof Image) {
            String src = attributes.remove("src");
            if (src != null && !src.isBlank() && !src.contains(":") && !src.startsWith("/")) {
                attributes.put("data-image", src);
            }
        } else if (node instanceof Link) {
            String href = attributes.remove("href");
            if (href != null && !href.isBlank()) {
                attributes.putIfAbsent("title", href);
            }
        }
    }

    public String renderToBodyHtml(String markdown) {
        return markdown == null || markdown.isEmpty() ? "" : renderer.render(parser.parse(markdown));
    }

    public String renderFullDocument(String markdown, Theme theme) {
        ThemePalette.Resolved resolved = ThemePalette.resolve(appTheme(theme), (String) null);
        return document(renderToBodyHtml(markdown), resolved, "", "", "", colors(resolved));
    }

    String readingDocument(Theme theme) {
        return readingDocument(ThemePalette.resolve(appTheme(theme), (String) null));
    }

    String readingDocument(ThemePalette.Resolved palette) {
        return document("", palette, Assets.SCRIPT_POLICY, Assets.FONT, Assets.SCRIPTS, colors(palette));
    }

    private static String document(String body, ThemePalette.Resolved palette, String policy, String font,
                                   String scripts, String colors) {
        return """
                <!DOCTYPE html>
                <html lang="zh-CN" data-theme="%s">
                <head>
                <meta charset="UTF-8">
                <meta http-equiv="Content-Security-Policy" content="default-src 'none'; base-uri 'none'; form-action 'none'; style-src 'unsafe-inline'; font-src data:; img-src data:; %s">
                <style>%s%s%s</style>
                </head>
                <body><main>%s</main>%s</body>
                </html>
                """.formatted(palette.theme().name(), policy, font, BASE_CSS, colors, body, scripts);
    }

    static String palette(Theme theme) {
        return colors(ThemePalette.resolve(appTheme(Objects.requireNonNull(theme)), (String) null));
    }

    private static String colors(ThemePalette.Resolved palette) {
        return Assets.PALETTES + ":root{ " + palette.webStyle() + " }";
    }

    private static AppTheme appTheme(Theme theme) {
        return theme == Theme.DARK ? AppTheme.DARK : AppTheme.LIGHT;
    }

    private static String resource(String path) {
        return new String(bytes(path), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static byte[] bytes(String path) {
        try (var in = MarkdownRenderService.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("缺少阅读区资源 " + path);
            }
            return in.readAllBytes();
        } catch (IOException ex) {
            throw new IllegalStateException("加载阅读区资源失败 " + path, ex);
        }
    }

    private static final class Assets {
        // 切换根节点属性会切换中性色板；强调色变量由 ThemeManager 以根节点内联变量同步。
        static final String PALETTES = LIGHT_CSS.replace(":root", ":root[data-theme=LIGHT]")
                + DARK_CSS.replace(":root", ":root[data-theme=DARK]");
        private static final List<String> SOURCES = List.of("highlight.min.js", "katex/katex.min.js",
                        "math.js", "selection.js", "reader.js").stream()
                .map(name -> resource("/reading/" + name)).toList();
        static final String SCRIPTS = "<script>" + String.join("</script><script>", SOURCES) + "</script>";
        static final String SCRIPT_POLICY = "script-src "
                + String.join(" ", SOURCES.stream().map(Assets::hash).toList()) + ";";
        static final String FONT = resource("/reading/katex/katex.css")
                + "@font-face{font-family:Lucide;src:url(data:font/ttf;base64,"
                + Base64.getEncoder().encodeToString(bytes("/icons/lucide.ttf")) + ") format('truetype')}";

        private static String hash(String script) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(script.getBytes(StandardCharsets.UTF_8));
                return "'sha256-" + Base64.getEncoder().encodeToString(digest) + "'";
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    // 只处理正文文本，代码节点和 HTML 转义由 CommonMark 负责。
    private record HighlightRenderer(HtmlWriter writer) implements NodeRenderer {
        private static final Pattern MARK = Pattern.compile("==([^=\\n]+)==");

        @Override
        public Set<Class<? extends Node>> getNodeTypes() {
            return Set.of(Text.class);
        }

        @Override
        public void render(Node node) {
            String text = ((Text) node).getLiteral();
            var match = MARK.matcher(text);
            int start = 0;
            while (match.find()) {
                EmojiRenderer.write(writer, text.substring(start, match.start()));
                writer.tag("mark");
                EmojiRenderer.write(writer, match.group(1));
                writer.tag("/mark");
                start = match.end();
            }
            EmojiRenderer.write(writer, text.substring(start));
        }
    }
}
