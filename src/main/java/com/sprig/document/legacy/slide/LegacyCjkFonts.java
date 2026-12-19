package com.sprig.document.legacy.slide;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 旧版 PPT 渲染期的中文字体探测。HSLFSlide.draw 对未显式指定字体的中文 run 同样使用 Arial/Calibri 而画出方框
 * （实测 2026-12-19），因此仅在内存中把含 CJK 的 run 临时映射到本机可用中文字体，不回写文件。
 */
final class LegacyCjkFonts {

    private static final List<String> CANDIDATES = List.of(
            "Microsoft YaHei", "Microsoft YaHei UI", "Microsoft JhengHei", "SimSun", "NSimSun", "DengXian",
            "PingFang SC", "Hiragino Sans GB", "Noto Sans CJK SC", "Noto Sans SC", "Source Han Sans SC",
            "WenQuanYi Micro Hei", "WenQuanYi Zen Hei", "Microsoft YaHei Light", "MS Gothic", "Malgun Gothic",
            "SansSerif", "Dialog");

    private static final char[] PROBE = {'年', '中', '文'};

    private LegacyCjkFonts() {
    }

    static String findCjkFamily() {
        String[] installed = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getAvailableFontFamilyNames(Locale.ROOT);
        Set<String> names = new HashSet<>(Arrays.asList(installed));
        for (String candidate : CANDIDATES) {
            if (names.contains(candidate) && supportsCjk(candidate)) {
                return candidate;
            }
        }
        for (String candidate : CANDIDATES) {
            if (supportsCjk(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    static boolean supportsCjk(String family) {
        if (family == null || family.isBlank()) {
            return false;
        }
        try {
            Font font = new Font(family, Font.PLAIN, 12);
            for (char value : PROBE) {
                if (!font.canDisplay(value)) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static boolean hasCjk(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            if ((codePoint >= 0x2E80 && codePoint <= 0x9FFF)
                    || (codePoint >= 0xAC00 && codePoint <= 0xD7AF)
                    || (codePoint >= 0xF900 && codePoint <= 0xFAFF)
                    || (codePoint >= 0xFE30 && codePoint <= 0xFE4F)
                    || (codePoint >= 0xFF00 && codePoint <= 0xFFEF)) {
                return true;
            }
            i += Character.charCount(codePoint);
        }
        return false;
    }
}
