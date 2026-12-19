package com.sprig.document.legacy.word;

import org.apache.poi.hwpf.usermodel.Range;

/**
 * 旧版 DOC 文本清理：先按 HWPF 规则去掉域代码（保留域结果），再去除 Word 控制符。
 *
 * <p>旧版 Word 把段落/单元格/行结束、图片占位、脚注引用、域起止、分页与可选连字符等编码为控制字符：
 * 段落与单元格结束符（\r、\u0007）去除；软换行/分页转 \n；图片、脚注、图形占位符去除；不换行空格转普通空格；
 * 不换行连字符转 '-'；可选连字符与其余 ISO 控制符去除。保留有效文字、普通空白与行内换行。</p>
 */
final class LegacyText {

    private LegacyText() {
    }

    static String clean(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String text;
        try {
            text = Range.stripFields(raw);
        } catch (RuntimeException ex) {
            // 极旧/损坏的域结构交回逐字符清理；不因域清理失败丢弃正文。
            text = raw;
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder cleaned = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '\n' || ch == '\t') {
                cleaned.append(ch);
            } else if (ch == '\u000B' || ch == '\u000C') {
                cleaned.append('\n');
            } else if (ch == '\u001E') {
                cleaned.append('-');
            } else if (ch == '\u00A0') {
                cleaned.append(' ');
            } else if (Character.isISOControl(ch)) {
                // 段落/单元格/行结束符、图片占位、脚注引用、域起止、可选连字符等不进入正文。
            } else {
                cleaned.append(ch);
            }
        }
        String result = cleaned.toString();
        while (result.endsWith("\n")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    /** 原始 HWPF 文本中是否含某类控制字符（用于读取 missing 的说明）。 */
    static boolean hasCode(String raw, char code) {
        return raw != null && raw.indexOf(code) >= 0;
    }
}
