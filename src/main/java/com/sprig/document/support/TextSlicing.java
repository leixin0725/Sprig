package com.sprig.document.support;

import java.util.Locale;

/** 有界读取的公共文本切分：避免切断代理对，统一摘要摘录。 */
public final class TextSlicing {

    private TextSlicing() {
    }

    public static String clip(String text, int maxChars) {
        if (text == null) return "";
        if (maxChars <= 0) return "";
        if (text.length() <= maxChars) return text;
        int end = safeEnd(text, 0, maxChars);
        return text.substring(0, end);
    }

    public static int safeEnd(String text, int start, int maxChars) {
        int end = Math.min(text.length(), start + Math.max(0, maxChars));
        if (end > start && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    public static String snippet(String text, int matchIndex, int matchLen, int before, int after) {
        if (text == null) return "";
        int start = Math.max(0, matchIndex - Math.max(0, before));
        int end = Math.min(text.length(), matchIndex + Math.max(0, matchLen) + Math.max(0, after));
        if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start--;
        if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
        String raw = text.substring(start, end).replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").trim();
        return (start > 0 ? "..." : "") + raw + (end < text.length() ? "..." : "");
    }

    public static boolean containsIgnoreCase(String text, String keyword) {
        return text != null && keyword != null
                && text.toLowerCase(Locale.ROOT).contains(keyword.toLowerCase(Locale.ROOT));
    }

    public static String singleLine(String text, int maxChars) {
        if (text == null) return "";
        String flat = text.replace('\n', ' ').replace('\r', ' ').replaceAll("\\s+", " ").trim();
        return clip(flat, Math.max(1, maxChars));
    }

    public static String normalizeNewlines(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
    }
}
