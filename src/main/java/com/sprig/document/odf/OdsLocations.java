package com.sprig.document.odf;

import com.sprig.application.SprigException;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODS 定位语法：sheet:名称、sheet:名称!A1:D20、sheet:名称!B7@offset、sheet:名称!C8。 */
final class OdsLocations {

    private static final Pattern CELL = Pattern.compile("^sheet:(.+)!([A-Za-z]{1,3}[1-9]\\d{0,6})$");
    private static final Pattern SHEET_ONLY = Pattern.compile("^sheet:([^!@]+)$");

    private OdsLocations() {
    }

    record Parsed(String sheetName, String refPart) {
    }

    record Range(int startRow, int startCol, int endRow, int endCol, int offset, boolean whole, boolean emptySheet) {
    }

    record CellTarget(String sheetName, int row, int col) {
    }

    static Parsed parse(String location) {
        String text = location == null ? "" : location.trim();
        if (!text.startsWith("sheet:")) {
            throw new SprigException("工作表定位需以 sheet: 开头（示例：sheet:Sheet1!A1:D20 或 sheet:Sheet1）: " + location);
        }
        String rest = text.substring("sheet:".length());
        int bang = rest.lastIndexOf('!');
        String name = (bang >= 0 ? rest.substring(0, bang) : rest).trim();
        String refPart = bang >= 0 ? rest.substring(bang + 1).trim() : null;
        if (name.isEmpty()) {
            throw new SprigException("缺少工作表名称（示例：sheet:Sheet1!A1:D20）: " + location);
        }
        if (bang >= 0 && (refPart == null || refPart.isEmpty())) {
            throw new SprigException("缺少单元格范围（示例：sheet:Sheet1!A1:D20）: " + location);
        }
        return new Parsed(name, refPart);
    }

    static Range parseRange(String refPart, OdsSheet.Layout layout, String locationForError) {
        if (refPart == null) {
            if (layout.empty()) {
                return new Range(1, 1, 1, 1, 0, true, true);
            }
            return new Range(1, 1, layout.usedRows(), layout.usedCols(), 0, true, false);
        }
        String cellPart = refPart;
        int offset = 0;
        int at = cellPart.lastIndexOf('@');
        if (at >= 0) {
            String offsetText = cellPart.substring(at + 1);
            cellPart = cellPart.substring(0, at);
            if (!offsetText.matches("\\d{1,9}")) {
                throw new SprigException("偏移量不合法: " + locationForError + "（@ 后应为非负整数）");
            }
            offset = Integer.parseInt(offsetText);
        }
        String[] bounds = cellPart.split(":", -1);
        if (bounds.length > 2 || cellPart.isBlank()) {
            throw new SprigException("单元格范围不合法: " + locationForError + "（示例：sheet:Sheet1!A1:D20）");
        }
        OdfDom.CellRef start = parseRef(bounds[0], locationForError);
        OdfDom.CellRef end = bounds.length == 2 ? parseRef(bounds[1], locationForError) : start;
        if (start.row() > end.row() || start.col() > end.col()) {
            throw new SprigException("单元格范围起止颠倒: " + locationForError);
        }
        if (offset > 0 && (start.row() != end.row() || start.col() != end.col())) {
            throw new SprigException("只有单个单元格支持 @offset 续读（如 sheet:数据!B7@120），范围读取请用 continuation 续读: "
                    + locationForError);
        }
        return new Range(start.row(), start.col(), end.row(), end.col(), offset, false, false);
    }

    private static OdfDom.CellRef parseRef(String raw, String locationForError) {
        OdfDom.CellRef ref;
        try {
            ref = OdfDom.parseCellRef(raw);
        } catch (SprigException ex) {
            throw new SprigException("单元格坐标不合法: " + locationForError + "（" + ex.getMessage() + "）", ex);
        }
        if (ref.row() > OdsSheet.ABS_MAX_ROWS || ref.col() > OdsSheet.ABS_MAX_COLS) {
            throw new SprigException("单元格坐标 " + raw + " 超出支持范围（最多 " + OdsSheet.ABS_MAX_ROWS + " 行、"
                    + OdsSheet.ABS_MAX_COLS + " 列）: " + locationForError);
        }
        return ref;
    }

    static CellTarget parseCell(String location) {
        Matcher matcher = CELL.matcher(location == null ? "" : location.trim());
        if (!matcher.matches()) {
            throw new SprigException("set_cell 需要 location=sheet:工作表名!C8（单个单元格，不含范围、@offset 或首尾空格），当前: " + location);
        }
        String name = matcher.group(1).trim();
        if (name.isEmpty()) {
            throw new SprigException("set_cell 缺少工作表名称: " + location);
        }
        OdfDom.CellRef ref = OdfDom.parseCellRef(matcher.group(2));
        if (ref.row() > OdsSheet.ABS_MAX_ROWS || ref.col() > OdsSheet.ABS_MAX_COLS) {
            throw new SprigException("单元格坐标超出支持范围: " + location);
        }
        return new CellTarget(name, ref.row(), ref.col());
    }

    static String parseSheetOnly(String location) {
        Matcher matcher = SHEET_ONLY.matcher(location == null ? "" : location.trim());
        if (!matcher.matches()) {
            throw new SprigException("append_row 需要 location=sheet:工作表名（不含 !范围 或 @offset），当前: " + location);
        }
        String name = matcher.group(1).trim();
        if (name.isEmpty()) {
            throw new SprigException("append_row 缺少工作表名称: " + location);
        }
        return name;
    }
}
