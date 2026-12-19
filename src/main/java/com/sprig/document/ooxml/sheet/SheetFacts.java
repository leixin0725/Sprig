package com.sprig.document.ooxml.sheet;

import java.util.List;

/**
 * 单张工作表的使用范围与规模事实：优先信任 dimension（Excel/SXSSF 均写入完整范围），
 * dimension 缺失或仅有 A1 时用流式结构扫描得到精确范围、公式数与合并区；扫描超限则标记 oversized。
 */
record SheetFacts(
        CellRefs.Range usedRange,
        boolean rangeKnown,
        int rows,
        int nonEmptyRows,
        long cells,
        int formulaCount,
        int formulaWithoutCache,
        List<CellRefs.Range> merges,
        boolean exact,
        boolean oversized
) {

    static SheetFacts probe(XlsxReadSession session, XlsxReadSession.SheetMeta sheet) {
        CellRefs.Range dimension = SheetXmlProbe.readDimension(session, sheet);
        if (dimension != null && !SheetXmlProbe.isSingleCellA1(dimension)) {
            int rows = dimension.r2() + 1;
            long cells = (long) rows * (dimension.c2() + 1);
            return new SheetFacts(dimension, true, rows, -1, cells, -1, -1, null, false, false);
        }
        SheetXmlProbe.Stats stats = SheetXmlProbe.scanStructural(session, sheet,
                SheetXmlProbe.MERGE_SCAN_ROW_LIMIT, Long.MAX_VALUE, true);
        if (stats.aborted()) {
            return new SheetFacts(null, false, stats.rows(), stats.nonEmptyRows(), stats.cells(),
                    stats.formulaCount(), stats.formulaWithoutCache(), null, false, true);
        }
        return new SheetFacts(stats.usedRange(), true, stats.rows(), stats.nonEmptyRows(), stats.cells(),
                stats.formulaCount(), stats.formulaWithoutCache(),
                stats.merges() == null ? List.of() : stats.merges(), true, false);
    }

    boolean rowsWithinMergeLimit() {
        return !oversized && rows >= 0 && rows <= SheetXmlProbe.MERGE_SCAN_ROW_LIMIT;
    }

    String usedRangeText() {
        if (oversized) {
            return "工作表使用范围未完整统计（超过 " + SheetXmlProbe.MERGE_SCAN_ROW_LIMIT + " 行）";
        }
        if (usedRange == null) {
            return "工作表为空（无数据）";
        }
        return "工作表使用范围 " + usedRange.ref();
    }

    /** 概览里的一行摘要：维度的行×列；精确扫描时补充非空行、公式与合并区数量。 */
    String overviewText() {
        if (oversized) {
            return "使用范围未完整统计（超过 " + SheetXmlProbe.MERGE_SCAN_ROW_LIMIT + " 行）";
        }
        if (usedRange == null) {
            return "空工作表（0 行）";
        }
        StringBuilder sb = new StringBuilder("使用范围 ").append(usedRange.ref())
                .append("，").append(usedRange.r2() + 1).append(" 行 × ").append(usedRange.c2() + 1).append(" 列");
        if (exact) {
            sb.append("，非空 ").append(nonEmptyRows).append(" 行，公式 ").append(formulaCount).append(" 个");
            if (merges != null && !merges.isEmpty()) {
                sb.append("，合并区 ").append(merges.size()).append(" 处");
            }
        }
        return sb.toString();
    }
}
