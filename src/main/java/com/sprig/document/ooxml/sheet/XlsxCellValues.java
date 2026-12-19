package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * XLSX 写入的公共取值与校验：严格数字/布尔/公式解析、旧公式比对、摘要文本、缓存清理与工作表定位。
 * set_cell 与 append_row 共享这些规则，保证两条写入路径对相同输入给出相同结果与错误说明。
 */
final class XlsxCellValues {

    private static final Pattern NUMBER_PATTERN = Pattern.compile("^[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?$");
    private static final int SUMMARY_VALUE_CHARS = 60;

    private XlsxCellValues() {
    }

    static XSSFSheet findSheet(XSSFWorkbook workbook, String wanted) {
        List<String> names = new ArrayList<>();
        XSSFSheet insensitive = null;
        for (int i = 0; i < workbook.getNumberOfSheets(); i++) {
            String name = workbook.getSheetName(i);
            names.add(name);
            if (name.equals(wanted)) {
                return workbook.getSheetAt(i);
            }
            if (insensitive == null && name.equalsIgnoreCase(wanted)) {
                insensitive = workbook.getSheetAt(i);
            }
        }
        if (insensitive != null) {
            return insensitive;
        }
        throw new SprigException("工作表不存在：「" + wanted + "」；可用工作表：" + SheetSearchEngine.describeNames(names));
    }

    static XSSFCell getCell(XSSFSheet sheet, int rowIndex, int colIndex) {
        XSSFRow row = sheet.getRow(rowIndex);
        return row == null ? null : row.getCell(colIndex);
    }

    static XSSFCell createCell(XSSFSheet sheet, int rowIndex, int colIndex) {
        XSSFRow row = sheet.getRow(rowIndex);
        if (row == null) {
            row = sheet.createRow(rowIndex);
        }
        XSSFCell cell = row.getCell(colIndex);
        return cell != null ? cell : row.createCell(colIndex);
    }

    /** 只清除已有缓存；对没有 &lt;v&gt;/&lt;t&gt; 的新公式单元格调用 unset 会被 XmlBeans 拒绝。 */
    static void clearCached(XSSFCell cell) {
        if (cell.getCTCell().isSetV()) {
            cell.getCTCell().unsetV();
        }
        if (cell.getCTCell().isSetT()) {
            cell.getCTCell().unsetT();
        }
    }

    /** 旧公式比对：忽略用户可能带上的前导 = 与首尾空白，其余按公式原文精确比较。 */
    static boolean formulaMatches(String expectedOldValue, String rawFormula) {
        String expected = expectedOldValue == null ? "" : expectedOldValue.trim();
        while (expected.startsWith("=")) {
            expected = expected.substring(1).trim();
        }
        return expected.equals(rawFormula);
    }

    static String parseFormula(String raw, String field) {
        String text = raw == null ? "" : raw.trim();
        if (text.startsWith("=")) {
            text = text.substring(1).trim();
        }
        if (text.isEmpty()) {
            throw new SprigException(field + " 的公式不能为空（例如 =SUM(B2:B5)）");
        }
        return text;
    }

    static double parseNumber(String raw, String field) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty() || !NUMBER_PATTERN.matcher(text).matches()) {
            throw new SprigException(field + " 为 number 类型时需要严格数字（例如 21 或 -3.5），当前为:「"
                    + raw + "」");
        }
        double value = Double.parseDouble(text);
        if (!Double.isFinite(value)) {
            throw new SprigException(field + " 的数字超出可表示范围:「" + raw + "」");
        }
        return value;
    }

    static boolean parseBoolean(String raw, String field) {
        String text = raw == null ? "" : raw.trim();
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw new SprigException(field + " 为 boolean 类型时只接受 true 或 false，当前为:「" + raw + "」");
    }

    static String summaryValue(String text) {
        if (text == null || text.isEmpty()) {
            return "（空）";
        }
        return TextSlicing.singleLine(text, SUMMARY_VALUE_CHARS);
    }

    static String numberText(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return Long.toString((long) value);
        }
        return Double.toString(value);
    }

    /** 公式相关的真实提示：新公式已清缓存需重算；未新增公式但工作簿有公式时提示旧缓存可能失效。 */
    static List<String> formulaWarnings(boolean newFormula, String newFormulaText,
                                        WorkbookSnapshot.State after, int externalLinks) {
        List<String> warnings = new ArrayList<>();
        if (newFormula) {
            warnings.add("未计算公式：新公式 " + CellText.formulaDisplay(newFormulaText)
                    + " 没有缓存结果，旧缓存已清除，需在 Excel 中重新计算后再读取（缓存可能失效）");
        } else if (after.cells().values().stream().anyMatch(cell -> cell.formula() != null)) {
            warnings.add("未重新计算公式；其它公式单元格的缓存结果来自上次保存，可能失效，需在 Excel 中重新计算");
        }
        if (externalLinks > 0) {
            warnings.add("未访问或更新外部链接（" + externalLinks + " 个），其内容保持不变");
        }
        return warnings;
    }

    static SprigException failure(String detail) {
        return new SprigException("写入后核对失败：" + detail + "；已中止，原文件未改动");
    }

    static boolean rowHasContent(org.apache.poi.ss.usermodel.Row row) {
        for (org.apache.poi.ss.usermodel.Cell cell : row) {
            CellType type = cell.getCellType();
            if (type != null && type != CellType.BLANK && type != CellType._NONE) {
                return true;
            }
        }
        return false;
    }
}
