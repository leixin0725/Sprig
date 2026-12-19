package com.sprig.document.ooxml.sheet;

/**
 * 单个非空单元格的只读视图，XLSX 流式解析与旧版 XLS 解析统一产出该结构，文本渲染由 {@link CellText} 负责。
 * display 是保留单元格格式后的显示值；公式单元格另带公式原文（不含前导 =）与缓存结果类型。
 */
public record CellView(
        int row,
        int col,
        String display,
        Kind kind,
        String formula,
        Kind cachedKind,
        boolean hasCached
) {

    public enum Kind {
        TEXT, NUMBER, DATE, BOOLEAN, ERROR, FORMULA
    }

    public CellView {
        display = display == null ? "" : display;
        formula = formula == null ? null : formula;
    }

    public boolean isFormula() {
        return kind == Kind.FORMULA;
    }

    public String ref() {
        return CellRefs.cellRef(row, col);
    }

    public static CellView text(int row, int col, String value) {
        return new CellView(row, col, value, Kind.TEXT, null, null, false);
    }
}
