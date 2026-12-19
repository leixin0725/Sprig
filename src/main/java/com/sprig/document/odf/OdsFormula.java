package com.sprig.document.odf;

import com.sprig.application.SprigException;

import java.util.Locale;

/**
 * 公式规范化：用户可用 OpenFormula 原文（of:=...）或受支持的 A1 写法（=SUM(B2:B5)）。
 * A1 写法只转换单元格/区域引用、函数名、数字、字符串与基本运算符；遇到无法安全转换的语法直接拒绝，
 * 避免写出语义不同或 LibreOffice 无法解析的公式。
 */
final class OdsFormula {

    static final int MAX_FORMULA_CHARS = 8192;

    private OdsFormula() {
    }

    static String toOpenFormula(String raw, String what) {
        if (raw == null || raw.isBlank()) {
            throw new SprigException(what + " 的公式不能为空");
        }
        String text = raw.trim();
        if (text.length() > MAX_FORMULA_CHARS) {
            throw new SprigException(what + " 的公式超过 " + MAX_FORMULA_CHARS + " 字符上限");
        }
        if (text.regionMatches(true, 0, "of:=", 0, 4)) {
            String expression = text.substring(4).trim();
            if (expression.isEmpty()) {
                throw new SprigException(what + " 的 OpenFormula 不能为空（应为 of:=... 形式）");
            }
            return "of:=" + expression;
        }
        if (!text.startsWith("=")) {
            throw new SprigException(what + " 的公式需以 = 开头（如 =SUM(B2:B5)），或直接提供 OpenFormula（以 of:= 开头）: " + raw);
        }
        String expression = text.substring(1).trim();
        if (expression.isEmpty()) {
            throw new SprigException(what + " 的公式不能为空");
        }
        StringBuilder out = new StringBuilder("of:=");
        int i = 0;
        while (i < expression.length()) {
            char ch = expression.charAt(i);
            if (Character.isWhitespace(ch)) {
                out.append(' ');
                i++;
                continue;
            }
            if (ch == '"') {
                int end = stringLiteralEnd(expression, i, raw);
                out.append(expression, i, end);
                i = end;
                continue;
            }
            if (Character.isDigit(ch) || (ch == '.' && i + 1 < expression.length() && Character.isDigit(expression.charAt(i + 1)))) {
                int end = numberEnd(expression, i);
                out.append(expression, i, end);
                i = end;
                continue;
            }
            if (ch == '$' || (Character.isLetter(ch) && !isIdentifierContinuationBefore(expression, i))) {
                int end = refEnd(expression, i);
                if (end > i) {
                    String first = expression.substring(i, end).toUpperCase(Locale.ROOT);
                    if (end < expression.length() && expression.charAt(end) == ':') {
                        int secondEnd = refEnd(expression, end + 1);
                        if (secondEnd > end + 1) {
                            String second = expression.substring(end + 1, secondEnd).toUpperCase(Locale.ROOT);
                            out.append("[.").append(first).append(":.").append(second).append(']');
                            i = secondEnd;
                            continue;
                        }
                    }
                    out.append("[.").append(first).append(']');
                    i = end;
                    continue;
                }
            }
            if (Character.isLetter(ch) || ch == '_') {
                int end = i + 1;
                while (end < expression.length()
                        && (Character.isLetterOrDigit(expression.charAt(end)) || expression.charAt(end) == '_')) {
                    end++;
                }
                String word = expression.substring(i, end);
                int look = end;
                while (look < expression.length() && Character.isWhitespace(expression.charAt(look))) {
                    look++;
                }
                boolean function = look < expression.length() && expression.charAt(look) == '(';
                if (function || word.equalsIgnoreCase("TRUE") || word.equalsIgnoreCase("FALSE")) {
                    out.append(word);
                    i = end;
                    continue;
                }
                throw new SprigException("无法识别的公式片段「" + word + "」：仅支持 A1 单元格/区域（如 B2、B2:B5）、函数、数字与字符串；"
                        + "复杂公式请直接提供 OpenFormula（以 of:= 开头）: " + raw);
            }
            if (ch == ':') {
                throw new SprigException("公式区域写法不合法（冒号两侧需为单元格引用，如 B2:B5）: " + raw);
            }
            if (ch == ',') {
                out.append(';');
                i++;
                continue;
            }
            if ("+-*/^&=<>()%;".indexOf(ch) >= 0) {
                out.append(ch);
                i++;
                continue;
            }
            throw new SprigException("公式包含不支持的字符「" + ch + "」；请改用 A1 引用或直接提供 OpenFormula（of:=...）: " + raw);
        }
        return out.toString();
    }

    private static int stringLiteralEnd(String expression, int start, String raw) {
        int i = start + 1;
        while (i < expression.length()) {
            if (expression.charAt(i) == '"') {
                if (i + 1 < expression.length() && expression.charAt(i + 1) == '"') {
                    i += 2;
                    continue;
                }
                return i + 1;
            }
            i++;
        }
        throw new SprigException("公式字符串缺少结束引号: " + raw);
    }

    private static int numberEnd(String expression, int start) {
        int i = start;
        while (i < expression.length() && (Character.isDigit(expression.charAt(i)) || expression.charAt(i) == '.')) {
            i++;
        }
        if (i < expression.length() && (expression.charAt(i) == 'e' || expression.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < expression.length() && (expression.charAt(j) == '+' || expression.charAt(j) == '-')) {
                j++;
            }
            if (j < expression.length() && Character.isDigit(expression.charAt(j))) {
                while (j < expression.length() && Character.isDigit(expression.charAt(j))) {
                    j++;
                }
                i = j;
            }
        }
        return i;
    }

    private static boolean isIdentifierContinuationBefore(String expression, int index) {
        if (index == 0) {
            return false;
        }
        char previous = expression.charAt(index - 1);
        return Character.isLetterOrDigit(previous) || previous == '_' || previous == '$' || previous == '.';
    }

    /** 尝试识别 $?[A-Za-z]{1,3}$?[1-9][0-9]*；不是合法引用时返回 -1。 */
    private static int refEnd(String expression, int start) {
        int i = start;
        if (i >= expression.length()) {
            return -1;
        }
        if (expression.charAt(i) == '$') {
            i++;
        }
        int letters = 0;
        while (i < expression.length() && Character.isLetter(expression.charAt(i)) && letters < 3) {
            i++;
            letters++;
        }
        if (letters == 0) {
            return -1;
        }
        if (i < expression.length() && Character.isLetter(expression.charAt(i))) {
            return -1;
        }
        if (i < expression.length() && expression.charAt(i) == '$') {
            i++;
        }
        int digitsStart = i;
        while (i < expression.length() && Character.isDigit(expression.charAt(i))) {
            i++;
        }
        if (i == digitsStart || expression.charAt(digitsStart) == '0') {
            return -1;
        }
        if (i < expression.length()) {
            char next = expression.charAt(i);
            if (Character.isLetterOrDigit(next) || next == '_' || next == '$' || next == '(') {
                return -1;
            }
        }
        try {
            int row = Integer.parseInt(expression.substring(digitsStart, i));
            if (row < 1 || row > 1_048_576) {
                return -1;
            }
        } catch (NumberFormatException ex) {
            return -1;
        }
        return i;
    }
}
