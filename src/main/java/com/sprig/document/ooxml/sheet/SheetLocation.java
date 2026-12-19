package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;

/**
 * 表格定位语法：{@code sheet:名称}、{@code sheet:名称!A1:D20}、{@code sheet:名称!C8}。
 * 工作表名允许含空格与 !（以最后一个 ! 后是否像单元格范围来切分），也接受 Excel 公式式单引号包裹。
 * 检索允许空 location 表示全部工作表；其余操作要求显式定位。
 */
public record SheetLocation(String sheetName, CellRefs.Range range) {

    /** 检查结果 defaultLocation 的预览上限：前 20 行、前 26 列（A–Z），首表按使用范围上限截断。 */
    public static final int PREVIEW_ROWS = 20;
    public static final int PREVIEW_COLS = 26;

    /** 精确到单个单元格的变更目标。 */
    public record CellTarget(String sheetName, int row, int col) {
    }

    public boolean allSheets() {
        return sheetName == null;
    }

    public static SheetLocation all() {
        return new SheetLocation(null, null);
    }

    public static SheetLocation parseForRead(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            throw new SprigException("范围读取需要 location，例如 sheet:数据!A1:D20 或 sheet:数据");
        }
        return parse(text);
    }

    public static SheetLocation parseForSearch(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return all();
        }
        return parse(text);
    }

    public static SheetLocation parseSheetOnly(String raw) {
        SheetLocation location = parseForRead(raw);
        if (location.range != null) {
            throw new SprigException("该操作的 location 只需工作表名，不要带单元格范围，例如 sheet:数据；当前为: " + raw);
        }
        return location;
    }

    public static CellTarget parseCellLocation(String raw) {
        SheetLocation location = parseForRead(raw);
        if (location.range == null) {
            throw new SprigException("location 需精确到单个单元格，例如 sheet:数据!C8；当前为: " + raw);
        }
        if (location.range.r1() != location.range.r2() || location.range.c1() != location.range.c2()) {
            throw new SprigException("location 必须为单个单元格（例如 sheet:数据!C8），不能是范围: " + raw);
        }
        return new CellTarget(location.sheetName, location.range.r1(), location.range.c1());
    }

    private static SheetLocation parse(String raw) {
        if (!raw.regionMatches(true, 0, "sheet:", 0, 6)) {
            throw new SprigException("location 格式应为 sheet:工作表名!A1:D20 或 sheet:工作表名；当前为: " + raw);
        }
        String rest = raw.substring(6).trim();
        if (rest.isEmpty()) {
            throw new SprigException("location 缺少工作表名，例如 sheet:数据!A1:D20");
        }
        int bang = rest.lastIndexOf('!');
        if (bang > 0) {
            String namePart = rest.substring(0, bang).trim();
            String tail = rest.substring(bang + 1).trim();
            if (CellRefs.looksLikeRange(tail)) {
                String name = unquoteSheetName(namePart);
                if (name.isEmpty()) {
                    throw new SprigException("location 缺少工作表名: " + raw);
                }
                return new SheetLocation(name, CellRefs.parseRange(tail));
            }
        }
        String name = unquoteSheetName(rest);
        if (name.isEmpty()) {
            throw new SprigException("location 缺少工作表名: " + raw);
        }
        return new SheetLocation(name, null);
    }

    private static String unquoteSheetName(String text) {
        String trimmed = text.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'")) {
            return trimmed.substring(1, trimmed.length() - 1).replace("''", "'");
        }
        return trimmed;
    }

    /** 实际工作表名 → 可在 location 中回填的片段；含 ! 的名字仍可被 {@link #parse} 正确还原。 */
    public static String sheetPart(String actualName) {
        return "sheet:" + actualName;
    }

    public static String cellLocation(String actualSheetName, int row, int col) {
        return "sheet:" + actualSheetName + "!" + CellRefs.cellRef(row, col);
    }

    public static String rangeLocation(String actualSheetName, CellRefs.Range range) {
        return "sheet:" + actualSheetName + "!" + range.ref();
    }

    /** 首表预览定位：从 A1 起按使用范围的右下角截断到前 20 行、前 26 列；空表返回 A1。 */
    public static String previewLocation(String actualSheetName, CellRefs.Range usedRange) {
        if (usedRange == null) {
            return "sheet:" + actualSheetName + "!A1";
        }
        int lastRow = Math.min(usedRange.r2(), PREVIEW_ROWS - 1);
        int lastCol = Math.min(usedRange.c2(), PREVIEW_COLS - 1);
        if (lastRow == 0 && lastCol == 0) {
            return "sheet:" + actualSheetName + "!A1";
        }
        return "sheet:" + actualSheetName + "!A1:" + CellRefs.cellRef(lastRow, lastCol);
    }
}
