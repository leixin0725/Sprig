package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 修改前后工作簿快照：记录每张表名、合并区，以及每个非空单元格的（公式原文, 显示值, 类型）。
 * 用于重开后逐一核对非目标单元格未变、目标/追加行符合预期；公式显示值取上次保存的缓存，不触发重算。
 */
final class WorkbookSnapshot {

    private WorkbookSnapshot() {
    }

    record CellSnap(String formula, String display, CellType type) {
    }

    record State(List<String> sheetNames, List<String> mergedRefs, Map<String, CellSnap> cells) {
    }

    static State capture(XSSFWorkbook workbook, DataFormatter formatter) {
        List<String> names = new ArrayList<>();
        List<String> merged = new ArrayList<>();
        Map<String, CellSnap> cells = new LinkedHashMap<>();
        boolean date1904 = workbook.isDate1904();
        for (int si = 0; si < workbook.getNumberOfSheets(); si++) {
            XSSFSheet sheet = workbook.getSheetAt(si);
            String name = workbook.getSheetName(si);
            names.add(name);
            for (CellRangeAddress region : sheet.getMergedRegions()) {
                merged.add(name + "!" + CellRefs.rangeRef(region.getFirstRow(), region.getFirstColumn(),
                        region.getLastRow(), region.getLastColumn()));
            }
            for (Row row : sheet) {
                for (Cell cell : row) {
                    CellType type = cell.getCellType();
                    if (type == null || type == CellType.BLANK || type == CellType._NONE) {
                        continue;
                    }
                    String formula = type == CellType.FORMULA
                            ? normalizeFormula(cell.getCellFormula()) : null;
                    cells.put(key(name, cell.getRowIndex(), cell.getColumnIndex()),
                            new CellSnap(formula, display(cell, formatter, date1904), type));
                }
            }
        }
        Collections.sort(merged);
        return new State(List.copyOf(names), List.copyOf(merged), Map.copyOf(cells));
    }

    /** 单元格显示值：普通单元格用 DataFormatter；公式单元格按缓存结果类型取原始缓存并套用数字/日期格式。 */
    static String display(Cell cell, DataFormatter formatter, boolean date1904) {
        if (cell == null) {
            return "";
        }
        CellType type = cell.getCellType();
        if (type != CellType.FORMULA) {
            if (type == null || type == CellType.BLANK || type == CellType._NONE) {
                return "";
            }
            return formatter.formatCellValue(cell);
        }
        // 没有 <v> 的公式在 POI 里仍报告 NUMERIC/0；必须按原始 XML 判定“无缓存”，与读取协议保持一致。
        if (cell instanceof XSSFCell xssf && !xssf.getCTCell().isSetV()) {
            return "（无缓存）";
        }
        CellType cached = cell.getCachedFormulaResultType();
        return switch (cached == null ? CellType.BLANK : cached) {
            case NUMERIC -> {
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
                yield CellText.numberDisplay(formatter, cell.getNumericCellValue(), formatIndex, formatString,
                        date1904).display();
            }
            case STRING -> cell.getStringCellValue();
            case BOOLEAN -> cell.getBooleanCellValue() ? "TRUE" : "FALSE";
            case ERROR -> FormulaError.forInt(cell.getErrorCellValue()).getString();
            default -> "";
        };
    }

    static String normalizeFormula(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        while (trimmed.startsWith("=")) {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed;
    }

    static String key(String sheetName, int row, int col) {
        return sheetName + "!" + CellRefs.cellRef(row, col);
    }

    /** 从快照键中挑出指定工作表与行上的全部键（用于追加行时豁免整行新单元格）。 */
    static Set<String> keysInRow(Collection<String> keys, String sheetName, int row) {
        Set<String> result = new HashSet<>();
        for (String key : keys) {
            int bang = key.lastIndexOf('!');
            if (bang <= 0 || !key.substring(0, bang).equals(sheetName)) {
                continue;
            }
            try {
                if (CellRefs.parseCell(key.substring(bang + 1)).row() == row) {
                    result.add(key);
                }
            } catch (SprigException ignored) {
                // 非标准键不属于任何单元格，忽略。
            }
        }
        return result;
    }

    /**
     * 核对所有被豁免之外的非目标单元格：显示值与公式逐一未变，且没有意外新增或丢失的单元格。
     *
     * @return 实际比对的非目标单元格数量
     */
    static int verifyCellsUnchanged(State before, State after, Predicate<String> ignored, String action) {
        int compared = 0;
        for (Map.Entry<String, CellSnap> entry : before.cells().entrySet()) {
            String key = entry.getKey();
            if (ignored.test(key)) {
                continue;
            }
            CellSnap expected = entry.getValue();
            CellSnap actual = after.cells().get(key);
            if (actual == null) {
                throw failure(action + "：非目标单元格 " + key + " 在写入后丢失");
            }
            if (!Objects.equals(expected.formula(), actual.formula())
                    || !Objects.equals(expected.display(), actual.display())) {
                throw failure(action + "：非目标单元格 " + key + " 的显示值或公式发生变化（「"
                        + expected.display() + "」→「" + actual.display() + "」"
                        + (Objects.equals(expected.formula(), actual.formula()) ? "" : "，公式 "
                        + CellText.formulaDisplay(expected.formula()) + " → " + CellText.formulaDisplay(actual.formula()))
                        + "）");
            }
            compared++;
        }
        for (String key : after.cells().keySet()) {
            if (!ignored.test(key) && !before.cells().containsKey(key)) {
                throw failure(action + "：写入后出现预期之外的新单元格 " + key);
            }
        }
        return compared;
    }

    /** 核对工作表数量/名称/顺序与合并区完全一致；返回实际核对项。 */
    static List<String> verifyStructure(State before, State after, String action) {
        List<String> invariants = new ArrayList<>();
        if (!before.sheetNames().equals(after.sheetNames())) {
            throw failure(action + "：工作表数量或名称发生变化（原 " + before.sheetNames() + "，现 "
                    + after.sheetNames() + "）");
        }
        invariants.add("重开核对：工作表数量与名称未变（" + after.sheetNames().size() + " 张："
                + String.join("、", after.sheetNames()) + "）");
        if (!before.mergedRefs().equals(after.mergedRefs())) {
            throw failure(action + "：合并区发生变化（原 " + before.mergedRefs() + "，现 "
                    + after.mergedRefs() + "）");
        }
        invariants.add("重开核对：合并区未变（" + after.mergedRefs().size() + " 处）");
        return invariants;
    }

    private static SprigException failure(String detail) {
        return new SprigException("写入后核对失败：" + detail + "；已中止，原文件未改动");
    }
}
