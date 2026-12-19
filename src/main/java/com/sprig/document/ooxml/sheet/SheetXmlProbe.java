package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 工作表轻量流式探针：只读取 dimension、合并区与结构计数，不构造单元格对象也不加载 DOM。
 * 用于判定读取时是否可安全扫描合并区（小表全量扫描合并区，大表跳过并在 missing 说明），
 * 以及写入前按行/单元格规模做预算门禁（超限时在未读完工作表前就中止）。
 */
final class SheetXmlProbe {

    /** 行数不超过该值时读取会完整扫描一遍合并区；超过则只读取请求范围并在 missing 中声明未标注合并区。 */
    static final int MERGE_SCAN_ROW_LIMIT = 20_000;
    /** 写入预算与规模探针共用的行上限；超过即视为大表。 */
    static final int ROW_BUDGET = 20_000;
    /** 写入预算的单元格上限。 */
    static final long CELL_BUDGET = 200_000L;

    private SheetXmlProbe() {
    }

    record Stats(int rows, long cells, int nonEmptyRows, int formulaCount, int formulaWithoutCache,
                 CellRefs.Range usedRange, List<CellRefs.Range> merges, boolean aborted) {
    }

    static boolean isSingleCellA1(CellRefs.Range range) {
        return range != null && range.r1() == 0 && range.c1() == 0 && range.r2() == 0 && range.c2() == 0;
    }

    static CellRefs.Range readDimension(XlsxReadSession session, XlsxReadSession.SheetMeta sheet) {
        try (InputStream in = session.openSheet(sheet)) {
            XMLStreamReader xml = XmlSupport.newReader(in);
            try {
                while (xml.hasNext()) {
                    if (xml.next() != XMLStreamConstants.START_ELEMENT) {
                        continue;
                    }
                    String local = xml.getLocalName();
                    if ("dimension".equals(local)) {
                        return CellRefs.tryParseRange(XmlSupport.attr(xml, "ref"));
                    }
                    if ("sheetData".equals(local)) {
                        return null;
                    }
                }
                return null;
            } finally {
                XmlSupport.closeQuietly(xml);
            }
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw broken(sheet, ex);
        }
    }

    static List<CellRefs.Range> readMerges(XlsxReadSession session, XlsxReadSession.SheetMeta sheet) {
        List<CellRefs.Range> merges = new ArrayList<>();
        try (InputStream in = session.openSheet(sheet)) {
            XMLStreamReader xml = XmlSupport.newReader(in);
            try {
                while (xml.hasNext()) {
                    int event = xml.next();
                    if (event == XMLStreamConstants.START_ELEMENT && "mergeCell".equals(xml.getLocalName())) {
                        CellRefs.Range range = CellRefs.tryParseRange(XmlSupport.attr(xml, "ref"));
                        if (range != null) {
                            merges.add(range);
                        }
                    } else if (event == XMLStreamConstants.END_ELEMENT && "mergeCells".equals(xml.getLocalName())) {
                        break;
                    }
                }
            } finally {
                XmlSupport.closeQuietly(xml);
            }
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw broken(sheet, ex);
        }
        return merges;
    }

    /**
     * 流式统计工作表结构；rows 为 {@code <row>} 元素数，cells 为 {@code <c>} 元素数。
     * 超过 maxRows 或 maxCells 时置 aborted 并尽早停止，调用方据此拒绝而无需加载 DOM。
     */
    static Stats scanStructural(XlsxReadSession session, XlsxReadSession.SheetMeta sheet,
                                int maxRows, long maxCells, boolean collectMerges) {
        try (InputStream in = session.openSheet(sheet)) {
            XMLStreamReader xml = XmlSupport.newReader(in);
            try {
                return scan(xml, maxRows, maxCells, collectMerges);
            } finally {
                XmlSupport.closeQuietly(xml);
            }
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw broken(sheet, ex);
        }
    }

    private static Stats scan(XMLStreamReader xml, int maxRows, long maxCells, boolean collectMerges)
            throws Exception {
        int rows = 0;
        long cells = 0;
        int nonEmptyRows = 0;
        int formulaCount = 0;
        int formulaWithoutCache = 0;
        int minRow = Integer.MAX_VALUE;
        int minCol = Integer.MAX_VALUE;
        int maxRow = -1;
        int maxCol = -1;
        List<CellRefs.Range> merges = collectMerges ? new ArrayList<>() : null;
        boolean aborted = false;
        boolean inSheetData = false;
        boolean inRow = false;
        boolean rowHasNonEmpty = false;
        int lastRowInferred = -1;
        int lastColInferred = -1;
        boolean cellHasFormula = false;
        boolean valueSeen = false;
        boolean valueNonEmpty = false;
        boolean inlineSeen = false;
        boolean inValue = false;
        final StringBuilder valueBuffer = new StringBuilder();

        while (xml.hasNext()) {
            int event = xml.next();
            if (event == XMLStreamConstants.START_ELEMENT) {
                String local = xml.getLocalName();
                if ("sheetData".equals(local)) {
                    inSheetData = true;
                } else if (inSheetData && "row".equals(local)) {
                    rows++;
                    if (rows > maxRows) {
                        aborted = true;
                        break;
                    }
                    lastRowInferred = parseRowIndex(XmlSupport.attr(xml, "r"), lastRowInferred);
                    lastColInferred = -1;
                    inRow = true;
                    rowHasNonEmpty = false;
                } else if (inSheetData && inRow && "c".equals(local)) {
                    cells++;
                    if (cells > maxCells) {
                        aborted = true;
                        break;
                    }
                    lastColInferred = parseColIndex(XmlSupport.attr(xml, "r"), lastColInferred);
                    cellHasFormula = false;
                    valueSeen = false;
                    valueNonEmpty = false;
                    inlineSeen = false;
                    inValue = false;
                    valueBuffer.setLength(0);
                } else if (inRow && "f".equals(local)) {
                    cellHasFormula = true;
                } else if (inRow && "v".equals(local)) {
                    valueSeen = true;
                    inValue = true;
                    valueBuffer.setLength(0);
                } else if (inRow && "is".equals(local)) {
                    inlineSeen = true;
                } else if (collectMerges && "mergeCell".equals(local)) {
                    CellRefs.Range range = CellRefs.tryParseRange(XmlSupport.attr(xml, "ref"));
                    if (range != null) {
                        merges.add(range);
                    }
                    if (merges.size() >= 2_000) {
                        // 合并区数量异常时不再收集，避免被超大 mergeCells 拖垮；读取仍会继续。
                        collectMerges = false;
                    }
                }
            } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA
                    || event == XMLStreamConstants.SPACE) {
                if (inValue) {
                    valueBuffer.append(xml.getText());
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                String local = xml.getLocalName();
                if ("v".equals(local)) {
                    inValue = false;
                    if (valueBuffer.length() > 0) {
                        valueNonEmpty = true;
                    }
                } else if ("c".equals(local) && inRow) {
                    boolean nonEmpty = cellHasFormula || valueNonEmpty || inlineSeen;
                    if (nonEmpty) {
                        int row = lastRowInferred;
                        int col = lastColInferred;
                        if (row >= 0 && col >= 0) {
                            minRow = Math.min(minRow, row);
                            minCol = Math.min(minCol, col);
                            maxRow = Math.max(maxRow, row);
                            maxCol = Math.max(maxCol, col);
                            rowHasNonEmpty = true;
                        }
                    }
                    if (cellHasFormula) {
                        formulaCount++;
                        if (!valueSeen) {
                            formulaWithoutCache++;
                        }
                    }
                } else if ("row".equals(local) && inRow) {
                    if (rowHasNonEmpty) {
                        nonEmptyRows++;
                    }
                    inRow = false;
                } else if ("sheetData".equals(local)) {
                    inSheetData = false;
                    if (!collectMerges) {
                        break;
                    }
                } else if ("mergeCells".equals(local) && collectMerges) {
                    break;
                }
            }
        }
        CellRefs.Range usedRange = maxRow >= 0
                ? new CellRefs.Range(minRow, minCol, maxRow, maxCol) : null;
        return new Stats(rows, cells, nonEmptyRows, formulaCount, formulaWithoutCache, usedRange,
                merges == null ? null : List.copyOf(merges), aborted);
    }

    private static int parseRowIndex(String raw, int previous) {
        if (raw != null && !raw.isBlank()) {
            try {
                int index = Integer.parseInt(raw.trim()) - 1;
                if (index >= 0) {
                    return index;
                }
            } catch (NumberFormatException ignored) {
                // 行号属性不可解析时退回顺序推断。
            }
        }
        return previous + 1;
    }

    private static int parseColIndex(String ref, int previous) {
        if (ref != null && !ref.isBlank()) {
            try {
                return CellRefs.parseCell(ref).col();
            } catch (SprigException ignored) {
                // 单元格引用不可解析时退回顺序推断。
            }
        }
        return previous + 1;
    }

    private static SprigException broken(XlsxReadSession.SheetMeta sheet, Exception ex) {
        String message = ex.getMessage();
        return new SprigException("工作表「" + sheet.name() + "」XML 解析失败（文件可能已损坏或不是有效 XLSX）: "
                + (message == null || message.isBlank() ? ex.getClass().getSimpleName() : message), ex);
    }
}
