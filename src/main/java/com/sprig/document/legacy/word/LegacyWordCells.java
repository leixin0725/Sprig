package com.sprig.document.legacy.word;

import com.sprig.application.SprigException;

import java.util.Locale;

/**
 * 旧版 DOC 表格地址辅助：A1 列字母与 1 起行列号互转（物理单元格顺序，按 HWPF Table API 的列数计数）。
 */
final class LegacyWordCells {

    private LegacyWordCells() {
    }

    static String address(int row, int column) {
        return columnLetters(column) + row;
    }

    static String columnLetters(int column) {
        if (column < 1) {
            throw new IllegalArgumentException("column must be positive: " + column);
        }
        StringBuilder letters = new StringBuilder();
        int value = column;
        while (value > 0) {
            value--;
            letters.append((char) ('A' + value % 26));
            value /= 26;
        }
        return letters.reverse().toString();
    }

    static int columnIndex(String letters, String location) {
        if (letters == null || letters.isEmpty() || letters.length() > 4) {
            throw new SprigException("无法解析列字母 '" + letters + "'（" + location + "）；仅支持 A-Z，如 B2、AA10");
        }
        String upper = letters.toUpperCase(Locale.ROOT);
        long value = 0;
        for (int i = 0; i < upper.length(); i++) {
            char ch = upper.charAt(i);
            if (ch < 'A' || ch > 'Z') {
                throw new SprigException("无法解析列字母 '" + letters + "'（" + location + "）；仅支持 A-Z");
            }
            value = value * 26 + (ch - 'A' + 1);
        }
        if (value > 16384) {
            throw new SprigException("列字母过大: " + letters + "（" + location + "）");
        }
        return (int) value;
    }
}
