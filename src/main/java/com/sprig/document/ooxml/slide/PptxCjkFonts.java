package com.sprig.document.ooxml.slide;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 渲染期的中文字体回退探测。POI 5.5.1 的 XSLFSlide.draw 在 run 未显式指定字体时会使用主题 Calibri，
 * 而物理字体 Calibri 不含 CJK 字形，Java2D 在 Windows 上直接画出方框（实测 2026-12-19）。
 * 这里只负责挑选本机可用中文字体；替换仅发生在内存中的临时演示文稿，不回写文件。
 */
final class PptxCjkFonts {

    private static final List<String> CANDIDATES = List.of(
            "Microsoft YaHei", "Microsoft YaHei UI", "Microsoft JhengHei", "SimSun", "NSimSun", "DengXian",
            "PingFang SC", "Hiragino Sans GB", "Noto Sans CJK SC", "Noto Sans SC", "Source Han Sans SC",
            "WenQuanYi Micro Hei", "WenQuanYi Zen Hei", "Microsoft YaHei Light", "MS Gothic", "Malgun Gothic",
            "SansSerif", "Dialog");

    private static final char[] PROBE = {'年', '中', '文'};

    private PptxCjkFonts() {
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
            if (isCjk(codePoint)) {
                return true;
            }
            i += Character.charCount(codePoint);
        }
        return false;
    }

    private static boolean isCjk(int codePoint) {
        return (codePoint >= 0x2E80 && codePoint <= 0x9FFF)
                || (codePoint >= 0xAC00 && codePoint <= 0xD7AF)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF)
                || (codePoint >= 0xFE30 && codePoint <= 0xFE4F)
                || (codePoint >= 0xFF00 && codePoint <= 0xFFEF);
    }
}
