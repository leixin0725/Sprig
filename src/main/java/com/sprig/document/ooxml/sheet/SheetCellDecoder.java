package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.RichTextString;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;

import java.util.function.Supplier;

/**
 * 工作表单元格取值解码：把 OOXML 单元格的 (t, v, is, s) 原始文本转成 {@link CellView}。
 * 与事件解析状态机分离，便于单测/复用；支持共享字符串、内联字符串、布尔、错误、ISO 日期、数字格式与公式缓存。
 * 共享字符串表仍按需惰性获取；索引无效或缺失时抛中文 SprigException，不静默产出空值。
 */
final class SheetCellDecoder {

    /** 公式缓存解码结果；present=false 表示没有 &lt;v&gt; 缓存或缓存为空（数字/布尔/错误/日期），显示为（无缓存）。 */
    record Cached(String display, CellView.Kind kind, boolean present) {
    }

    private final String sheetName;
    private final Supplier<SharedStrings> sharedStrings;
    private final StylesTable styles;
    private final DataFormatter formatter;
    private final boolean date1904;

    SheetCellDecoder(String sheetName, Supplier<SharedStrings> sharedStrings, StylesTable styles,
                     DataFormatter formatter, boolean date1904) {
        this.sheetName = sheetName;
        this.sharedStrings = sharedStrings;
        this.styles = styles;
        this.formatter = formatter;
        this.date1904 = date1904;
    }

    static Cached uncached() {
        return new Cached("（无缓存）", null, false);
    }

    /**
     * 非公式单元格：空值/空字符串返回 null（调用方据此跳过该单元格）；数字按样式判定日期或数字并格式化。
     *
     * @param inlineText 解析器已累积的 &lt;is&gt; 内联文本（仅 inlineStr 使用）
     */
    CellView plainCell(int row, int col, String type, String rawValue, String inlineText, int styleIndex) {
        String display;
        CellView.Kind kind;
        switch (type) {
            case "s" -> {
                String indexText = rawValue.trim();
                if (indexText.isEmpty()) {
                    return null;
                }
                int index;
                try {
                    index = Integer.parseInt(indexText);
                } catch (NumberFormatException ex) {
                    throw new SprigException("工作表「" + sheetName + "」单元格 " + CellRefs.cellRef(row, col)
                            + " 的共享字符串索引无效: " + indexText + "（文件可能损坏）");
                }
                display = sharedString(index, row, col);
                if (display.isEmpty()) {
                    return null;
                }
                kind = CellView.Kind.TEXT;
            }
            case "inlineStr" -> {
                display = inlineText;
                if (display.isEmpty()) {
                    return null;
                }
                kind = CellView.Kind.TEXT;
            }
            case "str" -> {
                if (rawValue.isEmpty()) {
                    return null;
                }
                display = rawValue;
                kind = CellView.Kind.TEXT;
            }
            case "b" -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return null;
                }
                display = "1".equals(text) || "true".equalsIgnoreCase(text) ? "TRUE" : "FALSE";
                kind = CellView.Kind.BOOLEAN;
            }
            case "e" -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return null;
                }
                display = text;
                kind = CellView.Kind.ERROR;
            }
            case "d" -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return null;
                }
                display = isoDate(text);
                kind = CellView.Kind.DATE;
            }
            default -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return null;
                }
                double number;
                try {
                    number = Double.parseDouble(text);
                } catch (NumberFormatException ex) {
                    return new CellView(row, col, text, CellView.Kind.TEXT, null, null, false);
                }
                if (!Double.isFinite(number)) {
                    return new CellView(row, col, text, CellView.Kind.TEXT, null, null, false);
                }
                CellText.NumberDisplay formatted = formatNumber(number, styleIndex);
                display = formatted.display();
                kind = formatted.kind();
            }
        }
        if (display.isEmpty()) {
            return null;
        }
        return new CellView(row, col, display, kind, null, null, false);
    }

    /** 公式缓存：按 t 判定缓存结果类型；缓存为空/缺失时返回 present=false（不当作 0 或空串）。 */
    Cached parseCached(String type, String rawValue, String inlineText, int styleIndex) {
        switch (type) {
            case "str" -> {
                return new Cached(rawValue, CellView.Kind.TEXT, true);
            }
            case "inlineStr" -> {
                return new Cached(inlineText, CellView.Kind.TEXT, true);
            }
            case "b" -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return uncached();
                }
                return new Cached("1".equals(text) || "true".equalsIgnoreCase(text) ? "TRUE" : "FALSE",
                        CellView.Kind.BOOLEAN, true);
            }
            case "e" -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return uncached();
                }
                return new Cached(text, CellView.Kind.ERROR, true);
            }
            case "d" -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return uncached();
                }
                return new Cached(isoDate(text), CellView.Kind.DATE, true);
            }
            default -> {
                String text = rawValue.trim();
                if (text.isEmpty()) {
                    return uncached();
                }
                double number;
                try {
                    number = Double.parseDouble(text);
                } catch (NumberFormatException ex) {
                    return new Cached(text, CellView.Kind.TEXT, true);
                }
                if (!Double.isFinite(number)) {
                    return new Cached(text, CellView.Kind.TEXT, true);
                }
                CellText.NumberDisplay formatted = formatNumber(number, styleIndex);
                return new Cached(formatted.display(), formatted.kind(), true);
            }
        }
    }

    private String sharedString(int index, int row, int col) {
        SharedStrings table = sharedStrings.get();
        try {
            if (table == null || index < 0) {
                throw new IndexOutOfBoundsException("index=" + index);
            }
            RichTextString rich = table.getItemAt(index);
            return rich == null ? "" : rich.getString();
        } catch (RuntimeException ex) {
            throw new SprigException("工作表「" + sheetName + "」单元格 " + CellRefs.cellRef(row, col)
                    + " 引用的共享字符串不存在（索引 " + index + "，文件可能损坏）", ex);
        }
    }

    private CellText.NumberDisplay formatNumber(double value, int styleIndex) {
        int formatIndex = 0;
        String formatString = "General";
        if (styles != null && styleIndex >= 0 && styleIndex < styles.getNumCellStyles()) {
            XSSFCellStyle style = styles.getStyleAt(styleIndex);
            if (style != null) {
                formatIndex = style.getDataFormat();
                String candidate = style.getDataFormatString();
                if (candidate != null && !candidate.isEmpty()) {
                    formatString = candidate;
                }
            }
        }
        return CellText.numberDisplay(formatter, value, formatIndex, formatString, date1904);
    }

    /** ISO 日期（t="d"）：仅日期或带非零时间；保留原始文本作为回退，不抛错。 */
    static String isoDate(String text) {
        String value = text.trim();
        if (value.length() >= 10 && value.charAt(4) == '-' && value.charAt(7) == '-') {
            String date = value.substring(0, 10);
            if (value.length() >= 19 && (value.charAt(10) == 'T' || value.charAt(10) == ' ')) {
                String time = value.substring(11, 19);
                if (!"00:00:00".equals(time)) {
                    return date + " " + time;
                }
            }
            return date;
        }
        return value;
    }
}
