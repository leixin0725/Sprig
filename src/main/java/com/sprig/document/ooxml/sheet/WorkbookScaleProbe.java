package com.sprig.document.ooxml.sheet;

/**
 * 写入前的大表预算门禁：只用 dimension 与流式结构扫描估算行/单元格规模，绝不先加载 DOM。
 * 超过 {@link SheetXmlProbe#ROW_BUDGET} 行或 {@link SheetXmlProbe#CELL_BUDGET} 个单元格即拒绝。
 */
final class WorkbookScaleProbe {

    private WorkbookScaleProbe() {
    }

    /**
     * @param rows       估算的总行数（超过预算时至少超过限值）
     * @param cells      估算的总单元格数
     * @param over       是否超出预算
     * @param sheetName  超限涉及的工作表名（未超限为 null）
     * @param sheetRows  该工作表的估算行数
     * @param sheetCells 该工作表的估算单元格数
     */
    record Scale(long rows, long cells, boolean over, String sheetName, long sheetRows, long sheetCells) {
    }

    static Scale probe(XlsxReadSession session) {
        long totalRows = 0;
        long totalCells = 0;
        for (XlsxReadSession.SheetMeta sheet : session.sheets()) {
            CellRefs.Range dimension = SheetXmlProbe.readDimension(session, sheet);
            long sheetRows;
            long sheetCells;
            if (dimension != null && !SheetXmlProbe.isSingleCellA1(dimension)) {
                // 大多数 Excel/SXSSF 产物都写入完整 dimension，直接按维度估算即可，无需扫描正文。
                sheetRows = dimension.r2() + 1L;
                sheetCells = sheetRows * (dimension.c2() + 1L);
            } else {
                int remainingRows = (int) Math.max(0, SheetXmlProbe.ROW_BUDGET - totalRows);
                long remainingCells = Math.max(0, SheetXmlProbe.CELL_BUDGET - totalCells);
                SheetXmlProbe.Stats stats = SheetXmlProbe.scanStructural(session, sheet, remainingRows,
                        remainingCells, false);
                if (stats.aborted()) {
                    return new Scale(totalRows + stats.rows(), totalCells + stats.cells(), true, sheet.name(),
                            stats.rows(), stats.cells());
                }
                sheetRows = stats.rows();
                sheetCells = stats.cells();
            }
            if (totalRows + sheetRows > SheetXmlProbe.ROW_BUDGET
                    || totalCells + sheetCells > SheetXmlProbe.CELL_BUDGET) {
                return new Scale(totalRows + sheetRows, totalCells + sheetCells, true, sheet.name(),
                        sheetRows, sheetCells);
            }
            totalRows += sheetRows;
            totalCells += sheetCells;
        }
        return new Scale(totalRows, totalCells, false, null, 0, 0);
    }
}
