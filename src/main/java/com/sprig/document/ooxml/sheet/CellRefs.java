package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电子表格 A1 地址与矩形范围工具，供 XLSX 与旧版 XLS 共用。
 * 内部行列均为 0 基，对外显示为 Excel 习惯的 1 基地址；越界输入直接报中文错误，不做静默截断。
 */
public final class CellRefs {

    public static final int MAX_ROWS = 1_048_576;
    public static final int MAX_COLS = 16_384;

    private static final Pattern CELL = Pattern.compile("^\\$?([A-Za-z]{1,3})\\$?(\\d{1,7})$");
    private static final Pattern RANGE = Pattern.compile(
            "^\\$?[A-Za-z]{1,3}\\$?\\d{1,7}(:\\$?[A-Za-z]{1,3}\\$?\\d{1,7})?$");

    private CellRefs() {
    }

    public record CellPos(int row, int col) {
    }

    /** 0 基闭区间矩形；构造时自动规范化颠倒的起止行列。 */
    public record Range(int r1, int c1, int r2, int c2) {
        public Range {
            int top = Math.min(r1, r2);
            int bottom = Math.max(r1, r2);
            int left = Math.min(c1, c2);
            int right = Math.max(c1, c2);
            r1 = top;
            r2 = bottom;
            c1 = left;
            c2 = right;
            if (r1 < 0 || c1 < 0 || r2 >= MAX_ROWS || c2 >= MAX_COLS) {
                throw new SprigException("范围超出工作表边界: " + CellRefs.rangeRef(r1, c1, r2, c2)
                        + "（最大 " + MAX_ROWS + " 行、" + MAX_COLS + " 列）");
            }
        }

        public boolean contains(int row, int col) {
            return row >= r1 && row <= r2 && col >= c1 && col <= c2;
        }

        public boolean intersects(Range other) {
            return r1 <= other.r2 && r2 >= other.r1 && c1 <= other.c2 && c2 >= other.c1;
        }

        public int rowCount() {
            return r2 - r1 + 1;
        }

        public int colCount() {
            return c2 - c1 + 1;
        }

        public String ref() {
            return CellRefs.rangeRef(r1, c1, r2, c2);
        }
    }

    public static String columnName(int col) {
        if (col < 0 || col >= MAX_COLS) {
            throw new SprigException("列号超出工作表边界: " + (col + 1));
        }
        StringBuilder sb = new StringBuilder(3);
        int value = col + 1;
        while (value > 0) {
            int rem = (value - 1) % 26;
            sb.append((char) ('A' + rem));
            value = (value - 1) / 26;
        }
        return sb.reverse().toString();
    }

    public static int columnIndex(String letters) {
        if (letters == null || letters.isBlank()) {
            throw new SprigException("列字母不能为空");
        }
        String upper = letters.trim().toUpperCase(Locale.ROOT);
        if (upper.length() > 3) {
            throw new SprigException("无效的列字母: " + letters);
        }
        int value = 0;
        for (int i = 0; i < upper.length(); i++) {
            char ch = upper.charAt(i);
            if (ch < 'A' || ch > 'Z') {
                throw new SprigException("无效的列字母: " + letters);
            }
            value = value * 26 + (ch - 'A' + 1);
        }
        if (value < 1 || value > MAX_COLS) {
            throw new SprigException("列号超出工作表边界: " + letters + "（最大 XFD 列）");
        }
        return value - 1;
    }

    public static String cellRef(int row, int col) {
        if (row < 0 || row >= MAX_ROWS || col < 0 || col >= MAX_COLS) {
            throw new SprigException("单元格地址超出工作表边界: row=" + (row + 1) + ", col=" + (col + 1));
        }
        return columnName(col) + (row + 1);
    }

    public static String rangeRef(int r1, int c1, int r2, int c2) {
        return cellRef(r1, c1) + ":" + cellRef(r2, c2);
    }

    public static CellPos parseCell(String text) {
        if (text == null || text.isBlank()) {
            throw new SprigException("单元格地址不能为空");
        }
        Matcher m = CELL.matcher(text.trim());
        if (!m.matches()) {
            throw new SprigException("无效的单元格地址: " + text + "（应形如 C8）");
        }
        int col = columnIndex(m.group(1));
        int row;
        try {
            row = Integer.parseInt(m.group(2)) - 1;
        } catch (NumberFormatException ex) {
            throw new SprigException("无效的单元格地址: " + text);
        }
        if (row < 0 || row >= MAX_ROWS) {
            throw new SprigException("行号超出工作表边界: " + text + "（最大 " + MAX_ROWS + " 行）");
        }
        return new CellPos(row, col);
    }

    public static Range parseRange(String text) {
        if (text == null || text.isBlank()) {
            throw new SprigException("单元格范围不能为空");
        }
        String raw = text.trim();
        int colon = raw.indexOf(':');
        if (colon < 0) {
            CellPos pos = parseCell(raw);
            return new Range(pos.row(), pos.col(), pos.row(), pos.col());
        }
        if (raw.indexOf(':', colon + 1) >= 0) {
            throw new SprigException("无效的单元格范围: " + text + "（应形如 A1:D20）");
        }
        CellPos start = parseCell(raw.substring(0, colon));
        CellPos end = parseCell(raw.substring(colon + 1));
        return new Range(start.row(), start.col(), end.row(), end.col());
    }

    public static boolean looksLikeRange(String text) {
        return text != null && RANGE.matcher(text.trim()).matches();
    }

    /** 解析工作表 XML 中可选的 dimension ref；无法识别时返回 null，由调用方回退到流式统计。 */
    public static Range tryParseRange(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return parseRange(text);
        } catch (SprigException ex) {
            return null;
        }
    }
}
