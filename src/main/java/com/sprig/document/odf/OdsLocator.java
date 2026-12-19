package com.sprig.document.odf;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

/**
 * ODS 坐标定位：把逻辑行列映射为支持重复行列、显式 covered-table-cell 与合并区域的源单元格信息，
 * 供 set_cell / append_row 与重开核对共用；不修改 DOM。
 */
final class OdsLocator {

    private OdsLocator() {
    }

    static OdsSheet.Located locate(OdsSheet sheet, int targetRow, int targetCol) {
        long logicalRow = 0;
        for (Element row : sheet.rowElements()) {
            int rowRepeat = OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, OdsSheet.MAX_ROW_REPEAT,
                    "工作表「" + sheet.name() + "」的行重复数");
            long first = logicalRow + 1;
            long last = logicalRow + rowRepeat;
            if (targetRow < first || targetRow > last) {
                logicalRow += rowRepeat;
                continue;
            }
            int rowStart = (int) first;
            long col = 0;
            long targetZero = targetCol - 1L;
            List<long[]> spans = new ArrayList<>();
            for (Element cell : OdfDom.childElements(row)) {
                boolean origin = OdfDom.is(cell, OdfDom.NS_TABLE, "table-cell");
                boolean covered = OdfDom.is(cell, OdfDom.NS_TABLE, "covered-table-cell");
                if (!origin && !covered) {
                    continue;
                }
                int cellRepeat = OdfDom.countAttr(cell, OdfDom.NS_TABLE, "number-columns-repeated", 1, OdsSheet.MAX_CELL_REPEAT,
                        "工作表「" + sheet.name() + "」的列重复数");
                if (covered) {
                    long end = col + cellRepeat;
                    if (targetZero >= col && targetZero < end) {
                        int cellStartCol = (int) col + 1;
                        return new OdsSheet.Located(targetRow, targetCol, row, rowStart, rowRepeat, cell, true, true,
                                1, 1, cellStartCol, cellRepeat, (int) (targetZero - col),
                                (int) Math.min(Integer.MAX_VALUE, end), OdsSheet.displayValue(cell),
                                OdsSheet.formulaOf(cell), OdsSheet.hasContent(cell));
                    }
                    col = end;
                    continue;
                }
                int spanCols = OdfTable.spanned(cell, "number-columns-spanned", OdsSheet.MAX_COLS,
                        "工作表「" + sheet.name() + "」的跨列数");
                int spanRows = OdfTable.spanned(cell, "number-rows-spanned", OdsSheet.MAX_ROWS,
                        "工作表「" + sheet.name() + "」的跨行数");
                for (int rep = 0; rep < cellRepeat; rep++) {
                    while (OdfTable.insideSpan(col, spans)) {
                        col++;
                    }
                    long originPos = col;
                    long end = originPos + spanCols;
                    spans.add(new long[]{originPos, end});
                    if (targetZero >= originPos && targetZero < end) {
                        boolean isCovered = targetZero != originPos;
                        boolean repeated = rowRepeat > 1 || cellRepeat > 1;
                        int cellStartCol = (int) originPos + 1;
                        return new OdsSheet.Located(targetRow, targetCol, row, rowStart, rowRepeat, cell, isCovered, repeated,
                                spanRows, spanCols, cellStartCol, cellRepeat, rep, 0,
                                isCovered ? "" : OdsSheet.displayValue(cell), isCovered ? null : OdsSheet.formulaOf(cell),
                                !isCovered && OdsSheet.hasContent(cell));
                    }
                    col = originPos + 1;
                }
            }
            long rowWidthLong = col;
            for (long[] span : spans) {
                rowWidthLong = Math.max(rowWidthLong, span[1]);
            }
            int rowWidth = (int) Math.min(Integer.MAX_VALUE, rowWidthLong);
            return new OdsSheet.Located(targetRow, targetCol, row, rowStart, rowRepeat, null, false, rowRepeat > 1,
                    1, 1, rowWidth + 1, 0, 0, rowWidth, "", null, false);
        }
        return null;
    }
}
