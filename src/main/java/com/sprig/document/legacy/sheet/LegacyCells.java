package com.sprig.document.legacy.sheet;

import com.sprig.document.ooxml.sheet.CellRefs;
import com.sprig.document.ooxml.sheet.CellText;
import com.sprig.document.ooxml.sheet.CellView;
import com.sprig.document.ooxml.sheet.SheetLocation;
import com.sprig.document.support.TextSlicing;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;

import java.util.ArrayList;
import java.util.List;

/**
 * 旧版 XLS 的只读单元格转换与工作表事实：用 DataFormatter 保留数字/日期显示格式，
 * 公式单元格取 HSSF 保存的缓存结果（HSSF 的 DataFormatter 对公式直接返回公式文本，因此缓存值需按缓存类型单独取值）。
 */
final class LegacyCells {

    private static final int PREVIEW_ROWS = SheetLocation.PREVIEW_ROWS;
    private static final int PREVIEW_COLS = SheetLocation.PREVIEW_COLS;
    private static final int EXCERPT_MAX_CHARS = 400;
    private static final int EXCERPT_ROWS = 3;

    private LegacyCells() {
    }

    record SheetFacts(String name, CellRefs.Range usedRange, int nonEmptyRows, int formulaCount,
                      List<CellRefs.Range> merges) {
        String usedRangeText() {
            return usedRange == null ? "工作表为空（无数据）" : "工作表使用范围 " + usedRange.ref();
        }

        String overviewText() {
            if (usedRange == null) {
                return "空工作表（0 行）";
            }
            StringBuilder sb = new StringBuilder("使用范围 ").append(usedRange.ref())
                    .append("，").append(usedRange.r2() + 1).append(" 行 × ").append(usedRange.c2() + 1).append(" 列")
                    .append("，非空 ").append(nonEmptyRows).append(" 行，公式 ").append(formulaCount).append(" 个");
            if (!merges.isEmpty()) {
                sb.append("，合并区 ").append(merges.size()).append(" 处");
            }
            return sb.toString();
        }
    }

    static SheetFacts facts(HSSFWorkbook workbook, int index) {
        HSSFSheet sheet = workbook.getSheetAt(index);
        String name = workbook.getSheetName(index);
        int minRow = Integer.MAX_VALUE;
        int minCol = Integer.MAX_VALUE;
        int maxRow = -1;
        int maxCol = -1;
        int nonEmptyRows = 0;
        int formulas = 0;
        for (Row row : sheet) {
            boolean rowHasContent = false;
            for (Cell cell : row) {
                CellType type = cell.getCellType();
                if (type == null || type == CellType.BLANK || type == CellType._NONE) {
                    continue;
                }
                if (type == CellType.STRING && cell.getStringCellValue().isEmpty()) {
                    continue;
                }
                rowHasContent = true;
                if (type == CellType.FORMULA) {
                    formulas++;
                }
                minRow = Math.min(minRow, cell.getRowIndex());
                minCol = Math.min(minCol, cell.getColumnIndex());
                maxRow = Math.max(maxRow, cell.getRowIndex());
                maxCol = Math.max(maxCol, cell.getColumnIndex());
            }
            if (rowHasContent) {
                nonEmptyRows++;
            }
        }
        CellRefs.Range used = maxRow >= 0 ? new CellRefs.Range(minRow, minCol, maxRow, maxCol) : null;
        List<CellRefs.Range> merges = new ArrayList<>();
        for (CellRangeAddress region : sheet.getMergedRegions()) {
            merges.add(new CellRefs.Range(region.getFirstRow(), region.getFirstColumn(),
                    region.getLastRow(), region.getLastColumn()));
        }
        return new SheetFacts(name, used, nonEmptyRows, formulas, List.copyOf(merges));
    }

    /** 单元格 → 只读视图；空单元格返回 null。 */
    static CellView view(Cell cell, DataFormatter formatter) {
        CellType type = cell.getCellType();
        if (type == null || type == CellType.BLANK || type == CellType._NONE) {
            return null;
        }
        int row = cell.getRowIndex();
        int col = cell.getColumnIndex();
        if (type == CellType.FORMULA) {
            String formula = normalizeFormula(cell.getCellFormula());
            CellType cached = cell.getCachedFormulaResultType();
            String display;
            CellView.Kind cachedKind;
            boolean present = cached != null && cached != CellType.BLANK && cached != CellType._NONE;
            switch (cached == null ? CellType.BLANK : cached) {
                case NUMERIC -> {
                    CellText.NumberDisplay number = number(cell, cell.getNumericCellValue(), formatter);
                    display = number.display();
                    cachedKind = number.kind();
                }
                case STRING -> {
                    display = cell.getStringCellValue();
                    cachedKind = CellView.Kind.TEXT;
                }
                case BOOLEAN -> {
                    display = cell.getBooleanCellValue() ? "TRUE" : "FALSE";
                    cachedKind = CellView.Kind.BOOLEAN;
                }
                case ERROR -> {
                    display = FormulaError.forInt(cell.getErrorCellValue()).getString();
                    cachedKind = CellView.Kind.ERROR;
                }
                default -> {
                    display = "（无缓存）";
                    cachedKind = null;
                    present = false;
                }
            }
            return new CellView(row, col, display, CellView.Kind.FORMULA, formula, cachedKind, present);
        }
        return switch (type) {
            case STRING -> {
                String text = cell.getStringCellValue();
                yield text == null || text.isEmpty() ? null
                        : new CellView(row, col, text, CellView.Kind.TEXT, null, null, false);
            }
            case NUMERIC -> {
                CellText.NumberDisplay number = number(cell, cell.getNumericCellValue(), formatter);
                yield new CellView(row, col, number.display(), number.kind(), null, null, false);
            }
            case BOOLEAN -> new CellView(row, col, cell.getBooleanCellValue() ? "TRUE" : "FALSE",
                    CellView.Kind.BOOLEAN, null, null, false);
            case ERROR -> new CellView(row, col, FormulaError.forInt(cell.getErrorCellValue()).getString(),
                    CellView.Kind.ERROR, null, null, false);
            default -> null;
        };
    }

    /** 首表前几行摘要：前 3 个非空行、前 10 列，带公式与合并区标注，总长受 400 字符限制。 */
    static String excerpt(HSSFWorkbook workbook, int index, SheetFacts facts, DataFormatter formatter) {
        HSSFSheet sheet = workbook.getSheetAt(index);
        List<String> rows = new ArrayList<>();
        if (facts.usedRange() != null) {
            int lastRow = Math.min(facts.usedRange().r2(), PREVIEW_ROWS - 1);
            int lastCol = Math.min(facts.usedRange().c2(), PREVIEW_COLS - 1);
            for (int r = 0; r <= lastRow && rows.size() < EXCERPT_ROWS; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                List<String> parts = new ArrayList<>();
                for (int c = 0; c <= lastCol; c++) {
                    Cell cell = row.getCell(c);
                    if (cell == null) {
                        continue;
                    }
                    CellView view = view(cell, formatter);
                    if (view == null) {
                        continue;
                    }
                    CellRefs.Range merged = mergeAt(facts.merges(), r, c);
                    parts.add(CellText.render(view, merged == null ? null : merged.ref(),
                            merged != null && merged.r1() == r && merged.c1() == c));
                }
                if (!parts.isEmpty()) {
                    rows.add(String.join(" | ", parts));
                }
            }
        }
        if (rows.isEmpty()) {
            return "（首表「" + facts.name() + "」没有可预览的非空单元格）";
        }
        return TextSlicing.clip(String.join("\n", rows), EXCERPT_MAX_CHARS);
    }

    static CellRefs.Range mergeAt(List<CellRefs.Range> merges, int row, int col) {
        for (CellRefs.Range merged : merges) {
            if (merged.contains(row, col)) {
                return merged;
            }
        }
        return null;
    }

    private static CellText.NumberDisplay number(Cell cell, double value, DataFormatter formatter) {
        CellStyle style = cell.getCellStyle();
        int formatIndex = 0;
        String formatString = "General";
        if (style != null) {
            formatIndex = style.getDataFormat();
            String candidate = style.getDataFormatString();
            if (candidate != null && !candidate.isEmpty()) {
                formatString = candidate;
            }
        }
        return CellText.numberDisplay(formatter, value, formatIndex, formatString, false);
    }

    private static String normalizeFormula(String raw) {
        String text = raw == null ? "" : raw.trim();
        while (text.startsWith("=")) {
            text = text.substring(1).trim();
        }
        return text;
    }
}
