package com.sprig.ui;

import org.commonmark.renderer.html.HtmlWriter;

import java.io.IOException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

/** 在普通文本节点中按完整字素显示 Twemoji，保留供查找和复制的原文。 */
final class EmojiRenderer {
    private static final Pattern EMOJI = Pattern.compile(
            "(?=[\\p{IsExtended_Pictographic}\\p{IsEmoji_Presentation}]|[#*0-9]\\uFE0F?\\u20E3)\\X");
    private static final String ASSETS = "/reading/twemoji/72x72.zip";

    private EmojiRenderer() {
    }

    static void write(HtmlWriter writer, String text) {
        var matches = EMOJI.matcher(text);
        int start = 0;
        while (matches.find()) {
            String glyph = matches.group();
            if (glyph.length() == 1 && !Character.isEmojiPresentation(glyph.charAt(0))) continue;
            String image = Images.BY_GLYPH.get(glyph.replace("\uFE0F", ""));
            if (image == null) continue;

            writer.text(text.substring(start, matches.start()));
            writer.tag("span", Map.of("class", "sprig-emoji",
                    "style", "background-image:url(data:image/png;base64," + image + ")"));
            writer.text(glyph);
            writer.tag("/span");
            start = matches.end();
        }
        writer.text(text.substring(start));
    }

    // 纯文本阅读不加载图片。Twemoji 的文件名有时省略变体选择符，只在查找时归一化。
    private static final class Images {
        private static final Map<String, String> BY_GLYPH = load();

        private static Map<String, String> load() {
            var input = EmojiRenderer.class.getResourceAsStream(ASSETS);
            if (input == null) throw new IllegalStateException("缺少 Twemoji 资源 " + ASSETS);
            Map<String, String> images = new HashMap<>();
            try (var zip = new ZipInputStream(input)) {
                for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    StringBuilder glyph = new StringBuilder();
                    for (String hex : entry.getName().replace(".png", "").split("-")) {
                        if (!hex.equals("fe0f")) glyph.appendCodePoint(Integer.parseInt(hex, 16));
                    }
                    images.put(glyph.toString(), Base64.getEncoder().encodeToString(zip.readAllBytes()));
                }
            } catch (IOException ex) {
                throw new IllegalStateException("读取 Twemoji 资源失败", ex);
            }
            return images;
        }
    }
}
