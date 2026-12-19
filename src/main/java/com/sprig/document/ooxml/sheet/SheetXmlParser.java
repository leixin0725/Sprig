package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.model.SharedStrings;
import org.apache.poi.xssf.model.StylesTable;

import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 工作表事件解析器（StAX）：按需构造 [fromRow, toRow] × [fromCol, toCol] 内的单元格显示值，
 * 支持共享字符串、内联字符串、布尔、错误、ISO 日期、数字格式与公式缓存，并保留公式原文。
 * 行号超过 toRow 或回调要求停止时立即中止，不读取/不物化范围之外的行；损坏 XML 转 SprigException 并保留 cause。
 */
final class SheetXmlParser {

    record Options(int fromRow, int toRow, int fromCol, int toCol) {
    }

    record Result(int formulaCount, int formulaWithoutCache, boolean stoppedEarly) {
    }

    private static final class StopParsing extends RuntimeException {
        private static final StopParsing INSTANCE = new StopParsing();

        private StopParsing() {
            super(null, null, false, false);
        }
    }

    private final SheetCellDecoder decoder;
    private final Options options;
    private final RangeReadAssembler.RowHandler handler;
    private final String sheetName;
    private final Map<String, String> sharedFormulas = new HashMap<>();

    private XMLStreamReader xml;
    private boolean inSheetData;
    private int lastRowInferred = -1;
    private int lastColInferred = -1;
    private int rowIndex = -1;
    private boolean rowActive;
    private List<CellView> rowCells;
    private boolean inCell;
    private int cellCol = -1;
    private String cellType;
    private int cellStyleIndex;
    private boolean cellHasFormula;
    private String formulaType;
    private String formulaSi;
    private final StringBuilder formula = new StringBuilder();
    private final StringBuilder value = new StringBuilder();
    private final StringBuilder inline = new StringBuilder();
    private boolean inFormula;
    private boolean inValue;
    private boolean hasValueElement;
    private boolean inlineString;
    private boolean inInlineText;
    private int phoneticDepth;
    private int formulaCount;
    private int formulaWithoutCache;

    private SheetXmlParser(String sheetName, Supplier<SharedStrings> sharedStrings, StylesTable styles,
                           DataFormatter formatter, boolean date1904, Options options,
                           RangeReadAssembler.RowHandler handler) {
        this.sheetName = sheetName;
        this.decoder = new SheetCellDecoder(sheetName, sharedStrings, styles, formatter, date1904);
        this.options = options;
        this.handler = handler;
    }

    static Result parse(String sheetName, InputStream stream, Supplier<SharedStrings> sharedStrings,
                        StylesTable styles, DataFormatter formatter, boolean date1904, Options options,
                        RangeReadAssembler.RowHandler handler) {
        SheetXmlParser parser = new SheetXmlParser(sheetName, sharedStrings, styles, formatter, date1904,
                options, handler);
        return parser.run(stream);
    }

    private Result run(InputStream stream) {
        boolean stoppedEarly = false;
        XMLStreamReader reader = null;
        try {
            reader = XmlSupport.newReader(stream);
            this.xml = reader;
            while (reader.hasNext()) {
                int event = reader.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    onStart();
                } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA
                        || event == XMLStreamConstants.SPACE) {
                    onText();
                } else if (event == XMLStreamConstants.END_ELEMENT) {
                    onEnd();
                }
            }
        } catch (StopParsing stop) {
            stoppedEarly = true;
        } catch (XMLStreamException ex) {
            throw new SprigException("工作表「" + sheetName + "」XML 解析失败（文件可能已损坏或不是有效 XLSX）: "
                    + message(ex), ex);
        } finally {
            XmlSupport.closeQuietly(reader);
        }
        return new Result(formulaCount, formulaWithoutCache, stoppedEarly);
    }

    private void onStart() {
        String local = xml.getLocalName();
        switch (local) {
            case "sheetData" -> inSheetData = true;
            case "row" -> onRowStart();
            case "c" -> onCellStart();
            case "f" -> {
                if (inCell) {
                    cellHasFormula = true;
                    inFormula = true;
                    formulaType = XmlSupport.attr(xml, "t");
                    formulaSi = XmlSupport.attr(xml, "si");
                    formula.setLength(0);
                }
            }
            case "v" -> {
                if (inCell) {
                    inValue = true;
                    hasValueElement = true;
                    value.setLength(0);
                }
            }
            case "is" -> {
                if (inCell) {
                    inlineString = true;
                }
            }
            case "rPh" -> {
                if (inCell) {
                    phoneticDepth++;
                }
            }
            case "t" -> {
                if (inCell && inlineString && phoneticDepth == 0) {
                    inInlineText = true;
                }
            }
            default -> {
                // 其余元素（sheetViews、cols、extLst 等）不参与单元格取值。
            }
        }
    }

    private void onRowStart() {
        if (!inSheetData) {
            return;
        }
        String raw = XmlSupport.attr(xml, "r");
        int index;
        if (raw != null && !raw.isBlank()) {
            try {
                index = Integer.parseInt(raw.trim()) - 1;
            } catch (NumberFormatException ex) {
                throw new SprigException("工作表「" + sheetName + "」存在无法解析的行号: " + raw);
            }
            if (index < 0) {
                throw new SprigException("工作表「" + sheetName + "」存在无效行号: " + raw);
            }
        } else {
            index = lastRowInferred + 1;
        }
        lastRowInferred = index;
        rowIndex = index;
        lastColInferred = -1;
        if (index > options.toRow()) {
            throw StopParsing.INSTANCE;
        }
        rowActive = index >= options.fromRow();
        if (rowActive) {
            rowCells = new ArrayList<>();
        }
    }

    private void onCellStart() {
        if (!inSheetData || !rowActive) {
            return;
        }
        cellType = XmlSupport.attr(xml, "t");
        cellStyleIndex = parseStyle(XmlSupport.attr(xml, "s"));
        String ref = XmlSupport.attr(xml, "r");
        int col;
        if (ref != null && !ref.isBlank()) {
            try {
                col = CellRefs.parseCell(ref).col();
            } catch (SprigException ex) {
                col = lastColInferred + 1;
            }
        } else {
            col = lastColInferred + 1;
        }
        lastColInferred = col;
        cellCol = col;
        inCell = true;
        cellHasFormula = false;
        inFormula = false;
        inValue = false;
        hasValueElement = false;
        inlineString = false;
        inInlineText = false;
        phoneticDepth = 0;
        formulaType = null;
        formulaSi = null;
        formula.setLength(0);
        value.setLength(0);
        inline.setLength(0);
    }

    private void onText() {
        if (!inCell) {
            return;
        }
        String text = xml.getText();
        if (inValue) {
            value.append(text);
        }
        if (inFormula) {
            formula.append(text);
        }
        if (inInlineText) {
            inline.append(text);
        }
    }

    private void onEnd() {
        String local = xml.getLocalName();
        switch (local) {
            case "f" -> inFormula = false;
            case "v" -> inValue = false;
            case "t" -> inInlineText = false;
            case "rPh" -> {
                if (phoneticDepth > 0) {
                    phoneticDepth--;
                }
            }
            case "is" -> inlineString = false;
            case "c" -> {
                if (inCell) {
                    finishCell();
                    inCell = false;
                }
            }
            case "row" -> onRowEnd();
            case "sheetData" -> inSheetData = false;
            default -> {
                // 忽略其他结束标签。
            }
        }
    }

    private void onRowEnd() {
        if (!rowActive) {
            return;
        }
        rowActive = false;
        List<CellView> delivered = rowCells;
        rowCells = null;
        if (delivered != null && !delivered.isEmpty() && !handler.onRow(rowIndex, delivered)) {
            throw StopParsing.INSTANCE;
        }
    }

    private void finishCell() {
        if (cellCol < options.fromCol() || cellCol > options.toCol()) {
            return;
        }
        int row = rowIndex;
        int col = cellCol;
        String type = cellType == null || cellType.isEmpty() ? "n" : cellType;
        String rawValue = value.toString();
        String rawFormula = null;
        if (cellHasFormula) {
            String trimmed = formula.toString().trim();
            if ("shared".equals(formulaType) && trimmed.isEmpty() && formulaSi != null) {
                rawFormula = sharedFormulas.getOrDefault(formulaSi, "");
            } else {
                rawFormula = trimmed;
                if ("shared".equals(formulaType) && formulaSi != null && !trimmed.isEmpty()) {
                    sharedFormulas.put(formulaSi, trimmed);
                }
            }
        }
        if (rawFormula != null) {
            formulaCount++;
            SheetCellDecoder.Cached cached = hasValueElement
                    ? decoder.parseCached(type, rawValue, "", cellStyleIndex)
                    : SheetCellDecoder.uncached();
            if (!cached.present()) {
                formulaWithoutCache++;
            }
            add(new CellView(row, col, cached.display(), CellView.Kind.FORMULA, rawFormula,
                    cached.kind(), cached.present()));
            return;
        }
        CellView view = decoder.plainCell(row, col, type, rawValue, inline.toString(), cellStyleIndex);
        if (view != null) {
            add(view);
        }
    }

    private void add(CellView view) {
        if (rowCells != null) {
            rowCells.add(view);
        }
    }

    private static int parseStyle(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static String message(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
