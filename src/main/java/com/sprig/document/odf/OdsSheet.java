package com.sprig.document.odf;

import com.sprig.application.SprigException;
import org.odftoolkit.odfdom.dom.element.table.TableTableElement;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

/**
 * ODS 单个工作表的有界视图：按行遍历 DOM，不把空白的巨大重复区（Calc 常见的结尾空行/空列）展开成对象；
 * 仅当内容落在超限的重复区域内时拒绝。内容单元格总数与行列跨度均有上限。
 */
final class OdsSheet {

    static final int MAX_ROWS = 100_000;
    static final int MAX_COLS = 10_000;
    static final int MAX_CELLS = 200_000;
    static final int MAX_WRITE_ROWS = 20_000;
    static final int MAX_WRITE_CELLS = 200_000;
    static final int ABS_MAX_ROWS = 1_048_576;
    static final int ABS_MAX_COLS = 16_384;
    static final int MAX_ROW_REPEAT = 10_000_000;
    static final int MAX_CELL_REPEAT = 1_000_000;

    private final TableTableElement element;
    private final int index;
    private final String name;
    private List<Element> cachedRows;
    private Layout cachedLayout;

    OdsSheet(TableTableElement element, int index) {
        this.element = element;
        this.index = index;
        String rawName = OdfDom.attr(element, OdfDom.NS_TABLE, "name");
        this.name = rawName == null || rawName.isBlank() ? "Sheet" + (index + 1) : rawName;
    }

    TableTableElement element() {
        return element;
    }

    int index() {
        return index;
    }

    String name() {
        return name;
    }

    record Layout(int usedRows, int usedCols, int contentCells, int formulaCount, int merges,
                  int rowElements, boolean simpleRows) {
        boolean empty() {
            return usedRows == 0 || usedCols == 0;
        }

        String usedRange() {
            return empty() ? "（空）" : "A1:" + OdfDom.coord(usedRows, usedCols);
        }
    }

    /**
     * 定位结果：重复行/列/合并信息与源元素；cell 为 null 表示目标列超出该行已声明的单元格。
     * rowStart/cellStartCol 为 1 起的逻辑起点，cellRepIndex/rowRepeat 供写入侧安全拆分重复空白项。
     */
    record Located(
            int row,
            int col,
            Element rowElement,
            int rowStart,
            int rowRepeat,
            Element cell,
            boolean covered,
            boolean repeated,
            int rowSpan,
            int colSpan,
            int cellStartCol,
            int cellRepeat,
            int cellRepIndex,
            int rowWidth,
            String display,
            String formula,
            boolean content
    ) {
    }

    List<Element> rowElements() {
        if (cachedRows == null) {
            List<Element> rows = new ArrayList<>();
            collectRows(element, rows);
            cachedRows = rows;
        }
        return cachedRows;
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

    Layout layout() {
        if (cachedLayout != null) {
            return cachedLayout;
        }
        long logicalRow = 0;
        int usedRows = 0;
        int usedCols = 0;
        long contentCells = 0;
        long formulas = 0;
        long merges = 0;
        boolean simpleRows = true;
        for (Element row : rowElements()) {
            Element parent = OdfDom.parentElement(row);
            if (parent != element && !OdfDom.is(parent, OdfDom.NS_TABLE, "table-rows")) {
                simpleRows = false;
            }
            int rowRepeat = OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, MAX_ROW_REPEAT,
                    "工作表「" + name + "」的行重复数");
            long col = 0;
            List<long[]> spans = new ArrayList<>();
            boolean rowContent = false;
            long maxContentCol = 0;
            long cellsInRow = 0;
            long formulasInRow = 0;
            long mergesInRow = 0;
            for (Element cell : OdfDom.childElements(row)) {
                boolean origin = OdfDom.is(cell, OdfDom.NS_TABLE, "table-cell");
                boolean covered = OdfDom.is(cell, OdfDom.NS_TABLE, "covered-table-cell");
                if (!origin && !covered) {
                    continue;
                }
                int cellRepeat = OdfDom.countAttr(cell, OdfDom.NS_TABLE, "number-columns-repeated", 1, MAX_CELL_REPEAT,
                        "工作表「" + name + "」的列重复数");
                if (covered) {
                    col += cellRepeat;
                    continue;
                }
                int spanCols = OdfTable.spanned(cell, "number-columns-spanned", MAX_COLS,
                        "工作表「" + name + "」的跨列数");
                int spanRows = OdfTable.spanned(cell, "number-rows-spanned", MAX_ROWS,
                        "工作表「" + name + "」的跨行数");
                for (int rep = 0; rep < cellRepeat; rep++) {
                    // ODF 用显式 covered-table-cell 填补跨列区域；若省略则跳过前一个源单元格的覆盖占位。
                    while (OdfTable.insideSpan(col, spans)) {
                        col++;
                    }
                    long originCol = col;
                    spans.add(new long[]{originCol, originCol + spanCols});
                    if (hasContent(cell)) {
                        long lastCol = originCol + spanCols;
                        long lastRow = logicalRow + rowRepeat;
                        if (lastCol > MAX_COLS) {
                            throw new SprigException("工作表「" + name + "」的内容超过 " + MAX_COLS + " 列上限，已拒绝读取；请缩小数据范围或拆分工作表");
                        }
                        if (lastRow > MAX_ROWS) {
                            throw new SprigException("工作表「" + name + "」的内容超过 " + MAX_ROWS + " 行上限，已拒绝读取；请缩小数据范围或拆分工作表");
                        }
                        rowContent = true;
                        maxContentCol = Math.max(maxContentCol, lastCol);
                        cellsInRow += rowRepeat;
                        if (formulaOf(cell) != null) {
                            formulasInRow += rowRepeat;
                        }
                        if (spanCols > 1 || spanRows > 1) {
                            mergesInRow += rowRepeat;
                        }
                        if (contentCells + cellsInRow > MAX_CELLS) {
                            throw new SprigException("工作表「" + name + "」的有内容单元格超过 " + MAX_CELLS
                                    + " 个上限，已拒绝读取；请拆分为多个工作表或文件");
                        }
                    }
                    col = originCol + 1;
                }
            }
            if (rowContent) {
                usedRows = Math.max(usedRows, (int) (logicalRow + rowRepeat));
                usedCols = Math.max(usedCols, (int) maxContentCol);
                contentCells += cellsInRow;
                formulas += formulasInRow;
                merges += mergesInRow;
            }
            logicalRow += rowRepeat;
            if (logicalRow > 5_000_000L) {
                logicalRow = 5_000_000L;
            }
        }
        cachedLayout = new Layout(usedRows, usedCols, (int) contentCells, (int) formulas, (int) merges,
                rowElements().size(), simpleRows);
        return cachedLayout;
    }

    static String formulaOf(Element cell) {
        String formula = OdfDom.attr(cell, OdfDom.NS_TABLE, "formula");
        return formula == null || formula.isBlank() ? null : formula;
    }

    static boolean hasContent(Element cell) {
        if (formulaOf(cell) != null) {
            return true;
        }
        if (!OdfDom.cellText(cell).isEmpty()) {
            return true;
        }
        String type = OdfDom.attr(cell, OdfDom.NS_OFFICE, "value-type");
        if (type == null || "void".equals(type)) {
            return false;
        }
        return OdfDom.attr(cell, OdfDom.NS_OFFICE, "value") != null
                || OdfDom.attr(cell, OdfDom.NS_OFFICE, "boolean-value") != null
                || OdfDom.attr(cell, OdfDom.NS_OFFICE, "date-value") != null
                || OdfDom.attr(cell, OdfDom.NS_OFFICE, "time-value") != null
                || OdfDom.attr(cell, OdfDom.NS_OFFICE, "string-value") != null;
    }

    /** 单元格显示值：优先 text:p 文本，缺失时回退到 office 值属性。 */
    static String displayValue(Element cell) {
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

    /** 上次保存时写入的缓存值；仅用于公式说明，不重新计算。 */
    static String cachedValue(Element cell, String display) {
        String type = OdfDom.attr(cell, OdfDom.NS_OFFICE, "value-type");
        if (type == null) {
            return null;
        }
        return switch (type) {
            case "float", "percentage", "currency" -> OdfDom.attr(cell, OdfDom.NS_OFFICE, "value");
            case "boolean" -> OdfDom.attr(cell, OdfDom.NS_OFFICE, "boolean-value");
            case "date" -> OdfDom.attr(cell, OdfDom.NS_OFFICE, "date-value");
            case "time" -> OdfDom.attr(cell, OdfDom.NS_OFFICE, "time-value");
            case "string" -> {
                String value = OdfDom.attr(cell, OdfDom.NS_OFFICE, "string-value");
                yield value != null ? value : (display.isEmpty() ? null : display);
            }
            default -> display.isEmpty() ? null : display;
        };
    }

    /** 公式格以“显示值 ｜公式 原文 ｜缓存 值”呈现；非公式格只返回显示值。 */
    static String renderValue(Element cell) {
        String display = displayValue(cell);
        String formula = formulaOf(cell);
        if (formula == null) {
            return display;
        }
        String cached = cachedValue(cell, display);
        String shown = display.isEmpty() ? (cached == null ? "（未计算）" : cached) : display;
        return shown + " ｜公式 " + formula + " ｜缓存 "
                + (cached == null ? "无（文档未保存计算结果，需重新计算）" : cached + "（上次保存时计算，可能已失效）");
    }

    /** 有内容的单元格：同时保留显示值、公式原文与拼接后的读取呈现文本。 */
    record ContentCell(int row, int col, String label, String display, String formula, String rendered) {
    }

    record RowContent(int row, List<ContentCell> cells) {
    }

    /** 读取范围内有内容的单元格，按行分组；每行的值只从 DOM 抽取一次。 */
    List<RowContent> contentRows(int startRow, int startCol, int endRow, int endCol) {
        List<RowContent> result = new ArrayList<>();
        if (endRow < startRow || endCol < startCol) {
            return result;
        }
        long logicalRow = 0;
        for (Element row : rowElements()) {
            int rowRepeat = OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, MAX_ROW_REPEAT,
                    "工作表「" + name + "」的行重复数");
            long first = logicalRow + 1;
            long last = logicalRow + rowRepeat;
            if (last < startRow) {
                logicalRow += rowRepeat;
                continue;
            }
            if (first > endRow) {
                break;
            }
            List<int[]> positions = new ArrayList<>();
            List<String> displays = new ArrayList<>();
            List<String> formulas = new ArrayList<>();
            List<String> rendered = new ArrayList<>();
            long col = 0;
            List<long[]> spans = new ArrayList<>();
            for (Element cell : OdfDom.childElements(row)) {
                boolean origin = OdfDom.is(cell, OdfDom.NS_TABLE, "table-cell");
                boolean covered = OdfDom.is(cell, OdfDom.NS_TABLE, "covered-table-cell");
                if (!origin && !covered) {
                    continue;
                }
                int cellRepeat = OdfDom.countAttr(cell, OdfDom.NS_TABLE, "number-columns-repeated", 1, MAX_CELL_REPEAT,
                        "工作表「" + name + "」的列重复数");
                if (covered) {
                    col += cellRepeat;
                    if (col >= endCol) {
                        break;
                    }
                    continue;
                }
                if (col >= endCol) {
                    break;
                }
                int spanCols = OdfTable.spanned(cell, "number-columns-spanned", MAX_COLS,
                        "工作表「" + name + "」的跨列数");
                OdfTable.spanned(cell, "number-rows-spanned", MAX_ROWS, "工作表「" + name + "」的跨行数");
                boolean content = hasContent(cell);
                String cellDisplay = content ? displayValue(cell) : "";
                String cellFormula = content ? formulaOf(cell) : null;
                String cellRendered = content ? renderValue(cell) : "";
                for (int rep = 0; rep < cellRepeat; rep++) {
                    while (OdfTable.insideSpan(col, spans)) {
                        col++;
                    }
                    if (col >= endCol) {
                        break;
                    }
                    long originPos = col;
                    spans.add(new long[]{originPos, originPos + spanCols});
                    int originCol = (int) originPos + 1;
                    if (content && originCol >= startCol) {
                        positions.add(new int[]{originCol});
                        displays.add(cellDisplay);
                        formulas.add(cellFormula);
                        rendered.add(cellRendered);
                    }
                    col = originPos + 1;
                }
            }
            if (!positions.isEmpty()) {
                long from = Math.max(first, startRow);
                long to = Math.min(last, endRow);
                for (long rr = from; rr <= to; rr++) {
                    int rowIndex = (int) rr;
                    List<ContentCell> cells = new ArrayList<>(positions.size());
                    for (int i = 0; i < positions.size(); i++) {
                        int c = positions.get(i)[0];
                        cells.add(new ContentCell(rowIndex, c, OdfDom.coord(rowIndex, c), displays.get(i),
                                formulas.get(i), rendered.get(i)));
                    }
                    result.add(new RowContent(rowIndex, cells));
                }
            }
            logicalRow += rowRepeat;
        }
        return result;
    }

    /** 读取用：把内容单元格转成带坐标标签的分页单元。 */
    List<OdfPaging.RowUnits> readRows(int startRow, int startCol, int endRow, int endCol) {
        List<OdfPaging.RowUnits> rows = new ArrayList<>();
        for (RowContent row : contentRows(startRow, startCol, endRow, endCol)) {
            List<OdfPaging.CellUnit> cells = new ArrayList<>(row.cells().size());
            for (ContentCell cell : row.cells()) {
                cells.add(new OdfPaging.CellUnit(row.row(), cell.col(), cell.label(), cell.rendered()));
            }
            rows.add(new OdfPaging.RowUnits(row.row(), cells));
        }
        return rows;
    }

    /**
     * 扫描范围内的合并区域签名（含重复展开，受范围行列与 maxEntries 限制），用于写入前后核对合并区不变。
     */
    List<String> mergeRegions(int limitRow, int limitCol, int maxEntries) {
        List<String> regions = new ArrayList<>();
        long logicalRow = 0;
        for (Element row : rowElements()) {
            int rowRepeat = OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, MAX_ROW_REPEAT,
                    "工作表「" + name + "」的行重复数");
            long first = logicalRow + 1;
            long last = logicalRow + rowRepeat;
            if (first > limitRow) {
                break;
            }
            long col = 0;
            List<long[]> spans = new ArrayList<>();
            for (Element cell : OdfDom.childElements(row)) {
                boolean origin = OdfDom.is(cell, OdfDom.NS_TABLE, "table-cell");
                boolean covered = OdfDom.is(cell, OdfDom.NS_TABLE, "covered-table-cell");
                if (!origin && !covered) {
                    continue;
                }
                int cellRepeat = OdfDom.countAttr(cell, OdfDom.NS_TABLE, "number-columns-repeated", 1, MAX_CELL_REPEAT,
                        "工作表「" + name + "」的列重复数");
                if (covered) {
                    col += cellRepeat;
                    continue;
                }
                int spanCols = OdfTable.spanned(cell, "number-columns-spanned", MAX_COLS, "跨列数");
                int spanRows = OdfTable.spanned(cell, "number-rows-spanned", MAX_ROWS, "跨行数");
                for (int rep = 0; rep < cellRepeat; rep++) {
                    while (OdfTable.insideSpan(col, spans)) {
                        col++;
                    }
                    long originPos = col;
                    spans.add(new long[]{originPos, originPos + spanCols});
                    int cc = (int) originPos + 1;
                    if ((spanCols > 1 || spanRows > 1) && cc <= limitCol) {
                        long from = Math.max(first, 1);
                        long to = Math.min(last, limitRow);
                        for (long rr = from; rr <= to; rr++) {
                            if (regions.size() >= maxEntries) {
                                regions.add("…合并区域超过 " + maxEntries + " 个，后续未列出");
                                return regions;
                            }
                            regions.add(OdfDom.coord((int) rr, cc) + ":" + spanRows + "x" + spanCols);
                        }
                    }
                    col = originPos + 1;
                }
            }
            logicalRow += rowRepeat;
        }
        return regions;
    }

    /** 定位逻辑单元格（1 起）；目标行不存在返回 null。实现见 {@link OdsLocator}。 */
    Located locate(int targetRow, int targetCol) {
        return OdsLocator.locate(this, targetRow, targetCol);
    }
}
