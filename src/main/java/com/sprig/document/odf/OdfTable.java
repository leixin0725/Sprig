package com.sprig.document.odf;

import com.sprig.application.SprigException;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * ODT 表格的逻辑展开：有界处理 number-rows-repeated / number-columns-repeated 与
 * number-rows-spanned / number-columns-spanned，并保留源单元格元素供单格写入定位。
 */
final class OdfTable {

    static final int MAX_ROWS = 100_000;
    static final int MAX_COLS = 10_000;
    static final int MAX_CELLS = 200_000;

    private OdfTable() {
    }

    record GridCell(
            int row,
            int col,
            String text,
            int rowSpan,
            int colSpan,
            boolean covered,
            int originRow,
            int originCol,
            Element element
    ) {
        boolean hasContent() {
            return !covered && text != null && !text.isEmpty();
        }

        boolean merged() {
            return rowSpan > 1 || colSpan > 1;
        }
    }

    static final class Grid {
        private final int index;
        private final String name;
        private final int rows;
        private final int cols;
        private final List<List<GridCell>> cells;
        private final int merges;

        Grid(int index, String name, int rows, int cols, List<List<GridCell>> cells, int merges) {
            this.index = index;
            this.name = name;
            this.rows = rows;
            this.cols = cols;
            this.cells = cells;
            this.merges = merges;
        }

        int index() {
            return index;
        }

        String name() {
            return name;
        }

        int rows() {
            return rows;
        }

        int cols() {
            return cols;
        }

        int merges() {
            return merges;
        }

        GridCell cell(int row, int col) {
            if (row < 1 || row > rows || col < 1 || col > cols) {
                return null;
            }
            return cells.get(row - 1).get(col - 1);
        }

        List<GridCell> row(int row) {
            return cells.get(row - 1);
        }
    }

    private record Shape(int rows, int cols) {
    }

    private record Placement(long col, int merges) {
    }

    static Grid build(int index, Element table) {
        List<Element> rowElements = new ArrayList<>();
        collectRows(table, rowElements);
        Shape shape = tableShape(table, index, rowElements);
        int rows = shape.rows();
        int cols = shape.cols();
        List<Element> rowInstances = expandRowInstances(rowElements, index, rows);
        GridCell[][] raw = new GridCell[rows][cols];
        Map<Element, String> textCache = new IdentityHashMap<>();
        int merges = 0;
        for (int r = 0; r < rows; r++) {
            merges += placeRow(raw, r, rowInstances.get(r), index, rows, cols, textCache);
        }
        List<List<GridCell>> cells = fillEmptyCells(raw, rows, cols);
        String name = OdfDom.attrOr(table, OdfDom.NS_TABLE, "name", "Table " + index);
        return new Grid(index, name, rows, cols, cells, merges);
    }

    /** 校验并计算展开后的行列数（行/列/单元格上限）。 */
    private static Shape tableShape(Element table, int index, List<Element> rowElements) {
        long rowsLong = 0;
        for (Element row : rowElements) {
            rowsLong += OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, MAX_ROWS,
                    "表格 table:" + index + " 的行重复数");
            if (rowsLong > MAX_ROWS) {
                throw new SprigException("表格 table:" + index + " 展开后超过 " + MAX_ROWS
                        + " 行上限，已拒绝读取；请拆分表格或减少重复行");
            }
        }
        int rows = (int) rowsLong;
        int declaredCols = declaredColumns(table, index);
        int rowCols = 0;
        for (Element row : rowElements) {
            rowCols = Math.max(rowCols, rowWidth(row, index));
        }
        int cols = Math.max(declaredCols, rowCols);
        if (rows > 0 && cols == 0) {
            cols = 1;
        }
        long totalCells = (long) rows * cols;
        if (totalCells > MAX_CELLS) {
            throw new SprigException("表格 table:" + index + " 展开后共 " + totalCells + " 个单元格，超过 "
                    + MAX_CELLS + " 上限，已拒绝读取；请拆分表格或减少重复行列");
        }
        return new Shape(rows, cols);
    }

    private static List<Element> expandRowInstances(List<Element> rowElements, int index, int rows) {
        List<Element> rowInstances = new ArrayList<>(rows);
        for (Element row : rowElements) {
            int repeat = OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, MAX_ROWS,
                    "表格 table:" + index + " 的行重复数");
            for (int i = 0; i < repeat; i++) {
                rowInstances.add(row);
            }
        }
        return rowInstances;
    }

    /** 填充一行：按显式覆盖/跨列占位推进列游标，返回本行产生的合并数。 */
    private static int placeRow(GridCell[][] raw, int r, Element rowElement, int index, int rows, int cols,
                                Map<Element, String> textCache) {
        long col = 0;
        List<long[]> spans = new ArrayList<>();
        int merges = 0;
        for (Element child : OdfDom.childElements(rowElement)) {
            boolean origin = OdfDom.is(child, OdfDom.NS_TABLE, "table-cell");
            boolean covered = OdfDom.is(child, OdfDom.NS_TABLE, "covered-table-cell");
            if (!origin && !covered) {
                continue;
            }
            int repeat = OdfDom.countAttr(child, OdfDom.NS_TABLE, "number-columns-repeated", 1, MAX_COLS,
                    "表格 table:" + index + " 的列重复数");
            if (covered) {
                col = placeCoveredCells(raw, r, col, repeat, index, cols);
                continue;
            }
            Placement placement = placeOriginCells(child, raw, r, col, repeat, spans, index, rows, cols, textCache);
            col = placement.col();
            merges += placement.merges();
        }
        return merges;
    }

    /** 显式 covered-table-cell：确认位置为覆盖占位（或补空占位），拒绝与源单元格重叠。 */
    private static long placeCoveredCells(GridCell[][] raw, int r, long col, int repeat, int index, int cols) {
        for (int rep = 0; rep < repeat; rep++) {
            if (col >= cols) {
                throw new SprigException("表格 table:" + index + " 结构异常：单元格超出列范围");
            }
            int cc = (int) col;
            if (raw[r][cc] == null) {
                raw[r][cc] = new GridCell(r + 1, cc + 1, "", 1, 1, true, 0, 0, null);
            } else if (!raw[r][cc].covered()) {
                throw new SprigException("表格 table:" + index + " 的合并区域重叠或结构异常，已拒绝解析");
            }
            col++;
        }
        return col;
    }

    /** 源单元格（可重复/跨行跨列）：放置源格、覆盖占位、展开到右侧与下方，并防止重叠。 */
    private static Placement placeOriginCells(Element child, GridCell[][] raw, int r, long col, int repeat,
                                              List<long[]> spans, int index, int rows, int cols,
                                              Map<Element, String> textCache) {
        int merges = 0;
        int spanCols = spanned(child, "number-columns-spanned", MAX_COLS, "表格 table:" + index + " 的跨列数");
        int spanRows = spanned(child, "number-rows-spanned", MAX_ROWS, "表格 table:" + index + " 的跨行数");
        for (int rep = 0; rep < repeat; rep++) {
            // ODF 规范用显式 covered-table-cell 填补跨列位置；若生成器省略，则跳过已有覆盖占位继续定位。
            while (insideSpan(col, spans)) {
                col++;
            }
            if (col >= cols) {
                throw new SprigException("表格 table:" + index + " 结构异常：单元格超出列范围");
            }
            int originCol = (int) col;
            if (raw[r][originCol] != null) {
                throw new SprigException("表格 table:" + index + " 的合并区域重叠或结构异常，已拒绝解析");
            }
            String text = textCache.computeIfAbsent(child, OdfTable::cellDisplay);
            raw[r][originCol] = new GridCell(r + 1, originCol + 1, text, spanRows, spanCols, false,
                    r + 1, originCol + 1, child);
            spans.add(new long[]{col, col + spanCols});
            int lastRow = Math.min(rows - 1, r + spanRows - 1);
            int lastCol = Math.min(cols - 1, originCol + spanCols - 1);
            for (int rr = r; rr <= lastRow; rr++) {
                for (int cc = originCol; cc <= lastCol; cc++) {
                    if (rr == r && cc == originCol) {
                        continue;
                    }
                    if (raw[rr][cc] == null) {
                        raw[rr][cc] = new GridCell(rr + 1, cc + 1, "", spanRows, spanCols, true,
                                r + 1, originCol + 1, null);
                    } else if (!raw[rr][cc].covered()) {
                        throw new SprigException("表格 table:" + index + " 的合并区域重叠或结构异常，已拒绝解析");
                    }
                }
            }
            if (spanRows > 1 || spanCols > 1) {
                merges++;
            }
            col += 1;
        }
        return new Placement(col, merges);
    }

    private static List<List<GridCell>> fillEmptyCells(GridCell[][] raw, int rows, int cols) {
        List<List<GridCell>> cells = new ArrayList<>(rows);
        for (int r = 0; r < rows; r++) {
            List<GridCell> row = new ArrayList<>(cols);
            for (int c = 0; c < cols; c++) {
                GridCell cell = raw[r][c];
                if (cell == null) {
                    cell = new GridCell(r + 1, c + 1, "", 1, 1, false, r + 1, c + 1, null);
                }
                row.add(cell);
            }
            cells.add(row);
        }
        return cells;
    }

    private static void collectRows(Element container, List<Element> rows) {
        for (Element child : OdfDom.childElements(container)) {
            if (OdfDom.is(child, OdfDom.NS_TABLE, "table-row")) {
                rows.add(child);
            } else if (OdfDom.is(child, OdfDom.NS_TABLE, "table-header-rows", "table-rows", "table-row-group")) {
                collectRows(child, rows);
            }
        }
    }

    private static int declaredColumns(Element table, int index) {
        long declared = 0;
        for (Element child : OdfDom.childElements(table)) {
            if (OdfDom.is(child, OdfDom.NS_TABLE, "table-column", "table-columns", "table-header-columns")) {
                declared += columnsIn(child, index);
            }
            if (declared > MAX_COLS) {
                throw new SprigException("表格 table:" + index + " 声明列数超过 " + MAX_COLS + " 上限，已拒绝读取");
            }
        }
        return (int) declared;
    }

    private static long columnsIn(Element element, int index) {
        if (OdfDom.is(element, OdfDom.NS_TABLE, "table-column")) {
            return OdfDom.countAttr(element, OdfDom.NS_TABLE, "number-columns-repeated", 1, MAX_COLS,
                    "表格 table:" + index + " 的列重复数");
        }
        long sum = 0;
        for (Element child : OdfDom.childElements(element)) {
            if (OdfDom.is(child, OdfDom.NS_TABLE, "table-column", "table-columns", "table-header-columns")) {
                sum += columnsIn(child, index);
            }
            if (sum > MAX_COLS) {
                return sum;
            }
        }
        return sum;
    }

    private static int rowWidth(Element row, int index) {
        long cursor = 0;
        long width = 0;
        List<long[]> spans = new ArrayList<>();
        for (Element child : OdfDom.childElements(row)) {
            boolean origin = OdfDom.is(child, OdfDom.NS_TABLE, "table-cell");
            boolean covered = OdfDom.is(child, OdfDom.NS_TABLE, "covered-table-cell");
            if (!origin && !covered) {
                continue;
            }
            int repeat = OdfDom.countAttr(child, OdfDom.NS_TABLE, "number-columns-repeated", 1, MAX_COLS,
                    "表格 table:" + index + " 的列重复数");
            if (covered) {
                for (int rep = 0; rep < repeat; rep++) {
                    cursor++;
                    width = Math.max(width, cursor);
                }
            } else {
                int spanCols = spanned(child, "number-columns-spanned", MAX_COLS, "表格 table:" + index + " 的跨列数");
                for (int rep = 0; rep < repeat; rep++) {
                    while (insideSpan(cursor, spans)) {
                        cursor++;
                    }
                    spans.add(new long[]{cursor, cursor + spanCols});
                    width = Math.max(width, cursor + spanCols);
                    cursor++;
                }
            }
            if (width > MAX_COLS || cursor > MAX_COLS) {
                throw new SprigException("表格 table:" + index + " 列数超过 " + MAX_COLS + " 上限，已拒绝读取");
            }
        }
        return (int) width;
    }

    /** 判断位置（0 起）是否落在已由跨列源单元格覆盖的区间内（当前行）。 */
    static boolean insideSpan(long position, List<long[]> spans) {
        for (long[] span : spans) {
            if (position > span[0] && position < span[1]) {
                return true;
            }
        }
        return false;
    }

    static int spanned(Element cell, String local, int max, String what) {
        String raw = OdfDom.attr(cell, OdfDom.NS_TABLE, local);
        if (raw == null || raw.isBlank()) {
            return 1;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            if (value < 1 || value > max) {
                throw new SprigException(what + "非法（" + local + "=" + raw + "），已拒绝解析");
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new SprigException(what + "非法（" + local + "=" + raw + "），已拒绝解析", ex);
        }
    }

    private static String cellDisplay(Element cell) {
        String text = OdfDom.cellText(cell);
        if (!text.isEmpty()) {
            return text;
        }
        String type = OdfDom.attr(cell, OdfDom.NS_OFFICE, "value-type");
        if (type == null) {
            return "";
        }
        return switch (type) {
            case "float", "percentage", "currency" -> OdfDom.attrOr(cell, OdfDom.NS_OFFICE, "value", "");
            case "boolean" -> OdfDom.attrOr(cell, OdfDom.NS_OFFICE, "boolean-value", "");
            case "date" -> OdfDom.attrOr(cell, OdfDom.NS_OFFICE, "date-value", "");
            case "time" -> OdfDom.attrOr(cell, OdfDom.NS_OFFICE, "time-value", "");
            case "string" -> OdfDom.attrOr(cell, OdfDom.NS_OFFICE, "string-value", "");
            default -> "";
        };
    }
}
