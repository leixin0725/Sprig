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
            TablesExtension.create(),
            StrikethroughExtension.builder().requireTwoTildes(true).build(),
            TaskListItemsExtension.create(),
            new MathExtension());
    private static final Pattern BLOCKQUOTE_PREFIX = Pattern.compile("^([ ]{0,3}(?:>[ ]?)*)");
    private static final Pattern FENCE_OPEN = Pattern.compile("^[ ]{0,3}(`{3,}|~{3,})(.*)$");
    private static final Pattern TABLE_SEPARATOR = Pattern.compile(
            "^[ ]{0,3}\\|?[ \\t]*:?-{1,}:?[ \\t]*(?:\\|[ \\t]*:?-{1,}:?[ \\t]*)*\\|?[ \\t]*$");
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
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        return renderer.render(parser.parse(separateTablesFromParagraphs(markdown)));
    }

    // commonmark-ext-gfm-tables 0.24.0 仅在段落只有一行时才允许表头启动表格，
    // 紧跟正文且缺少空行的 GFM 表格会被降级为普通文本。
    private static String separateTablesFromParagraphs(String markdown) {
        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        StringBuilder out = new StringBuilder(normalized.length() + 16);
        char fenceChar = 0;
        int fenceLength = 0;
        String mathClose = null;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i > 0) {
                out.append('\n');
            }
            LineParts parts = splitBlockquote(line);
            if (fenceChar != 0) {
                if (isFenceClose(parts.content(), fenceChar, fenceLength)) {
                    fenceChar = 0;
                    fenceLength = 0;
                }
                out.append(line);
                continue;
            }
            if (mathClose != null) {
                if (parts.content().isBlank() || parts.content().stripTrailing().endsWith(mathClose)) {
                    mathClose = null;
                }
                out.append(line);
                continue;
            }
            var fence = FENCE_OPEN.matcher(parts.content());
            if (fence.matches()) {
                String marker = fence.group(1);
                String info = fence.group(2);
                if (marker.charAt(0) != '`' || info.indexOf('`') < 0) {
                    fenceChar = marker.charAt(0);
                    fenceLength = marker.length();
                }
                out.append(line);
                continue;
            }
            String stripped = parts.content().strip();
            if (stripped.equals("$$") || stripped.equals("\\[")) {
                mathClose = stripped.equals("$$") ? "$$" : "\\]";
                out.append(line);
                continue;
            }
            if (i > 0 && i + 1 < lines.length && needsBlankLineBeforeTable(lines[i - 1], parts, lines[i + 1])) {
                out.append(parts.prefix().stripTrailing()).append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    private record LineParts(String prefix, String content, int quoteDepth) {}

    private static LineParts splitBlockquote(String line) {
        var matcher = BLOCKQUOTE_PREFIX.matcher(line);
        matcher.find();
        String prefix = matcher.group(1);
        int depth = 0;
        for (int i = 0; i < prefix.length(); i++) {
            if (prefix.charAt(i) == '>') {
                depth++;
            }
        }
        return new LineParts(prefix, line.substring(prefix.length()), depth);
    }

    private static boolean isFenceClose(String content, char fenceChar, int fenceLength) {
        int index = 0;
        while (index < content.length() && index < 3 && content.charAt(index) == ' ') {
            index++;
        }
        int count = 0;
        while (index < content.length() && content.charAt(index) == fenceChar) {
            count++;
            index++;
        }
        return count >= fenceLength && content.substring(index).isBlank();
    }

    private static boolean needsBlankLineBeforeTable(String previousLine, LineParts header, String nextLine) {
        LineParts previous = splitBlockquote(previousLine);
        if (previous.quoteDepth() != header.quoteDepth() || previous.content().isBlank()) {
            return false;
        }
        LineParts separator = splitBlockquote(nextLine);
        if (separator.quoteDepth() != header.quoteDepth()) {
            return false;
        }
        if (leadingSpaces(header.content()) >= 4 || leadingSpaces(separator.content()) >= 4) {
            return false;
        }
        if (!isTableHeaderAndSeparator(header.content(), separator.content())) {
            return false;
        }
        return !isTableLine(previous.content());
    }

    private static boolean isTableHeaderAndSeparator(String header, String separator) {
        if (header.indexOf('|') < 0 || separator.indexOf('|') < 0) {
            return false;
        }
        if (!TABLE_SEPARATOR.matcher(separator).matches() || TABLE_SEPARATOR.matcher(header).matches()) {
            return false;
        }
        int headerCols = countTableCells(header);
        int sepCols = countTableCells(separator);
        return headerCols > 0 && sepCols >= headerCols;
    }

    private static boolean isTableLine(String content) {
        String trimmed = content.strip();
        return (trimmed.startsWith("|") && trimmed.endsWith("|"))
                || (content.indexOf('|') >= 0 && TABLE_SEPARATOR.matcher(content).matches());
    }

    private static int leadingSpaces(String text) {
        int count = 0;
        while (count < text.length()) {
            char ch = text.charAt(count);
            if (ch == ' ') {
                count++;
            } else if (ch == '\t') {
                return 4;
            } else {
                break;
            }
        }
        return count;
    }

    private static int countTableCells(String row) {
        String trimmed = row.strip();
        int start = trimmed.startsWith("|") ? 1 : 0;
        int end = trimmed.endsWith("|") && !isEscaped(trimmed, trimmed.length() - 1)
                ? trimmed.length() - 1 : trimmed.length();
        if (start >= end) {
            return 0;
        }
        int count = 1;
        for (int i = start; i < end; i++) {
            if (trimmed.charAt(i) == '|' && !isEscaped(trimmed, i)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isEscaped(String text, int index) {
        int backslashes = 0;
        for (int i = index - 1; i >= 0 && text.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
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
