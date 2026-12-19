package com.sprig.document.ooxml.word;

import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.xmlbeans.XmlObject;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTblGrid;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTTcPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;

import javax.xml.namespace.QName;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 表格逻辑网格：把 OOXML 物理单元格（gridSpan / vMerge）映射为从 1 开始的行列坐标。
 *
 * <p>A1 地址按逻辑网格计数：横向合并占多列、纵向合并占多行，覆盖位置指向锚点单元格。
 * 写入只允许既非合并锚点也非覆盖位置的普通单元格；读取时锚点输出文字，覆盖位置跳过并说明归属。</p>
 */
final class WordTableGrid {

    enum VMergeState { NONE, RESTART, CONTINUE }

    record LogicalCell(int row, int col, String address, int anchorRow, int anchorCol, String anchorAddress,
                       boolean anchor, boolean covered, boolean merged,
                       int physicalRow, int physicalCol, String text) {
    }

    private final int number;
    private final XWPFTable table;
    private final int rows;
    private final int cols;
    private final LogicalCell[][] grid;
    private final boolean merged;
    private final List<String> notes;

    private WordTableGrid(int number, XWPFTable table, int rows, int cols, LogicalCell[][] grid,
                          boolean merged, List<String> notes) {
        this.number = number;
        this.table = table;
        this.rows = rows;
        this.cols = cols;
        this.grid = grid;
        this.merged = merged;
        this.notes = List.copyOf(notes);
    }

    static WordTableGrid analyze(XWPFTable table, int number) {
        List<XWPFTableRow> tableRows = table.getRows();
        int rowCount = tableRows.size();
        int maxCols = declaredGridColumns(table);
        for (XWPFTableRow row : tableRows) {
            int width = 0;
            for (XWPFTableCell cell : row.getTableCells()) {
                width += gridSpan(cell);
            }
            maxCols = Math.max(maxCols, width);
        }
        LogicalCell[][] grid = new LogicalCell[rowCount][maxCols];
        String[][] anchorTexts = new String[rowCount][maxCols];
        int[] mergeAnchorRow = new int[maxCols];
        int[] mergeAnchorCol = new int[maxCols];
        Arrays.fill(mergeAnchorRow, -1);
        Arrays.fill(mergeAnchorCol, -1);
        Set<String> notes = new LinkedHashSet<>();
        boolean merged = false;
        for (int r = 0; r < rowCount; r++) {
            List<XWPFTableCell> cells = tableRows.get(r).getTableCells();
            int c = 0;
            for (int pc = 0; pc < cells.size(); pc++) {
                XWPFTableCell cell = cells.get(pc);
                int span = gridSpan(cell);
                VMergeState vertical = vMergeState(cell);
                int anchorRow;
                int anchorCol;
                if (vertical == VMergeState.CONTINUE && c < maxCols && mergeAnchorRow[c] >= 0) {
                    anchorRow = mergeAnchorRow[c];
                    anchorCol = mergeAnchorCol[c];
                } else {
                    anchorRow = r;
                    anchorCol = c;
                }
                boolean cellMerged = span > 1 || vertical != VMergeState.NONE || anchorRow != r || anchorCol != c;
                merged |= cellMerged;
                String text;
                if ((anchorRow != r || anchorCol != c) && anchorRow < rowCount && anchorCol < maxCols
                        && anchorTexts[anchorRow][anchorCol] != null) {
                    // 纵向合并的覆盖单元格沿用锚点文字，读取 A4 等地址时返回合并区域内容。
                    text = anchorTexts[anchorRow][anchorCol];
                } else {
                    text = cellText(cell);
                }
                if (r == anchorRow && c == anchorCol) {
                    anchorTexts[r][c] = text;
                }
                String address = address(r + 1, c + 1);
                collectCellNotes(cell, number, address, notes);
                for (int k = 0; k < span && c + k < maxCols; k++) {
                    int cc = c + k;
                    boolean anchor = r == anchorRow && cc == anchorCol;
                    grid[r][cc] = new LogicalCell(r + 1, cc + 1, address(r + 1, cc + 1),
                            anchorRow + 1, anchorCol + 1, address(anchorRow + 1, anchorCol + 1),
                            anchor, !anchor, cellMerged, r, pc, text);
                }
                for (int k = 0; k < span && c + k < maxCols; k++) {
                    int cc = c + k;
                    if (vertical == VMergeState.RESTART) {
                        mergeAnchorRow[cc] = r;
                        mergeAnchorCol[cc] = c;
                    } else if (vertical == VMergeState.NONE) {
                        mergeAnchorRow[cc] = -1;
                        mergeAnchorCol[cc] = -1;
                    } else if (mergeAnchorRow[cc] < 0) {
                        mergeAnchorRow[cc] = anchorRow;
                        mergeAnchorCol[cc] = anchorCol;
                    }
                }
                c += span;
            }
        }
        // 行内物理单元格数不一致时，逻辑网格的空位按空单元格处理，避免按逻辑坐标读取/寻址时出现空指针。
        for (int r = 0; r < rowCount; r++) {
            for (int c = 0; c < maxCols; c++) {
                if (grid[r][c] == null) {
                    String address = address(r + 1, c + 1);
                    grid[r][c] = new LogicalCell(r + 1, c + 1, address, r + 1, c + 1, address,
                            true, false, false, -1, -1, "");
                }
            }
        }
        return new WordTableGrid(number, table, rowCount, maxCols, grid, merged, List.copyOf(notes));
    }

    int number() {
        return number;
    }

    XWPFTable table() {
        return table;
    }

    int rows() {
        return rows;
    }

    int cols() {
        return cols;
    }

    boolean merged() {
        return merged;
    }

    List<String> notes() {
        return notes;
    }

    LogicalCell logical(int row, int col) {
        return grid[row - 1][col - 1];
    }

    List<LogicalCell> anchors() {
        List<LogicalCell> result = new ArrayList<>();
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                LogicalCell cell = grid[r][c];
                if (cell != null && cell.anchor()) {
                    result.add(cell);
                }
            }
        }
        return result;
    }

    String firstRowPreview(int maxChars) {
        if (rows == 0) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (int c = 0; c < cols; c++) {
            LogicalCell cell = grid[0][c];
            if (cell != null && cell.anchor()) {
                parts.add(com.sprig.document.support.TextSlicing.singleLine(cell.text(), maxChars));
            }
        }
        return String.join(" | ", parts);
    }

    /** 便于 invariant 报告：表格结构与每个物理单元格的文本快照。 */
    record Structure(int rows, int cols, List<Integer> physicalCellsPerRow, List<String> mergeMarks,
                     List<String> physicalTexts) {
    }

    static Structure structure(XWPFTable table) {
        List<Integer> perRow = new ArrayList<>();
        List<String> marks = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (XWPFTableRow row : table.getRows()) {
            List<XWPFTableCell> cells = row.getTableCells();
            perRow.add(cells.size());
            for (XWPFTableCell cell : cells) {
                marks.add("span=" + gridSpan(cell) + ";v=" + vMergeState(cell));
                texts.add(cellText(cell));
            }
        }
        int cols = 0;
        CTTblGrid grid = table.getCTTbl().getTblGrid();
        if (grid != null) {
            cols = grid.sizeOfGridColArray();
        }
        for (XWPFTableRow row : table.getRows()) {
            int width = 0;
            for (XWPFTableCell cell : row.getTableCells()) {
                width += gridSpan(cell);
            }
            cols = Math.max(cols, width);
        }
        return new Structure(table.getRows().size(), cols, List.copyOf(perRow), List.copyOf(marks), List.copyOf(texts));
    }

    static String cellText(XWPFTableCell cell) {
        List<XWPFParagraph> paragraphs = cell.getParagraphs();
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < paragraphs.size(); i++) {
            if (i > 0) {
                text.append('\n');
            }
            String value = paragraphs.get(i).getText();
            if (value != null) {
                text.append(value);
            }
        }
        return text.toString();
    }

    static int gridSpan(XWPFTableCell cell) {
        CTTcPr properties = cell.getCTTc().getTcPr();
        if (properties == null || !properties.isSetGridSpan() || properties.getGridSpan() == null) {
            return 1;
        }
        BigInteger value = properties.getGridSpan().getVal();
        return value == null ? 1 : Math.max(1, value.intValue());
    }

    static VMergeState vMergeState(XWPFTableCell cell) {
        CTTcPr properties = cell.getCTTc().getTcPr();
        if (properties == null || !properties.isSetVMerge() || properties.getVMerge() == null) {
            return VMergeState.NONE;
        }
        STMerge.Enum value = properties.getVMerge().getVal();
        return value == STMerge.RESTART ? VMergeState.RESTART : VMergeState.CONTINUE;
    }

    private static int declaredGridColumns(XWPFTable table) {
        CTTblGrid grid = table.getCTTbl().getTblGrid();
        return grid == null ? 0 : grid.sizeOfGridColArray();
    }

    private static void collectCellNotes(XWPFTableCell cell, int number, String address, Set<String> notes) {
        XmlObject tc = cell.getCTTc();
        for (QName name : WordXml.childElements(tc)) {
            String local = name.getLocalPart();
            if (local.equals("tcPr") || local.equals("p")) {
                continue;
            }
            if (local.equals("tbl")) {
                notes.add("table:" + number + "!" + address + " 含嵌套表格（仅读取外层文字，嵌套表格未展开）");
            } else {
                notes.add("table:" + number + "!" + address + " 含" + WordXml.labelOf(local) + "（仅读取外层文字）");
            }
        }
        for (XWPFParagraph paragraph : cell.getParagraphs()) {
            for (String label : WordXml.complexityLabels(paragraph.getCTP())) {
                notes.add("table:" + number + "!" + address + " 含" + label + "，仅读取可见文字");
            }
        }
    }

    /** 1 起列号转 Excel 风格列字母（1→A，26→Z，27→AA）。 */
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

    static String address(int row, int column) {
        return columnLetters(column) + row;
    }

    /** 解析 A1 列字母为 1 起列号；仅接受 A-Z 字母，长度上限 4 列足以覆盖 Word 表格。 */
    static int columnIndex(String letters) {
        if (letters == null || letters.isEmpty() || letters.length() > 4) {
            throw new IllegalArgumentException("invalid column letters: " + letters);
        }
        String upper = letters.toUpperCase(Locale.ROOT);
        long value = 0;
        for (int i = 0; i < upper.length(); i++) {
            char ch = upper.charAt(i);
            if (ch < 'A' || ch > 'Z') {
                throw new IllegalArgumentException("invalid column letters: " + letters);
            }
            value = value * 26 + (ch - 'A' + 1);
        }
        if (value > 16384) {
            throw new IllegalArgumentException("column too large: " + letters);
        }
        return (int) value;
    }
}
