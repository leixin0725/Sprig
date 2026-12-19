package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * XLSX 追加行：在最后一个非空行之后写入新行（复用其后的空白样式行也不覆盖任何非空内容），
 * 支持 auto/text/formula/number/boolean 取值；写后重开核对新行、原有单元格、公式缓存、工作表/合并区与压缩容器旁路条目。
 */
final class XlsxAppendRow {

    private XlsxAppendRow() {
    }

    private enum AppendType { AUTO, TEXT, FORMULA, NUMBER, BOOLEAN }

    private record AppendCell(Kind kind, String text, double number, boolean bool, String formula) {
        enum Kind { TEXT, NUMBER, BOOLEAN, FORMULA, SKIP }

        static AppendCell skip() {
            return new AppendCell(Kind.SKIP, null, 0, false, null);
        }

        static AppendCell text(String value) {
            return new AppendCell(Kind.TEXT, value, 0, false, null);
        }

        static AppendCell number(double value) {
            return new AppendCell(Kind.NUMBER, null, value, false, null);
        }

        static AppendCell bool(boolean value) {
            return new AppendCell(Kind.BOOLEAN, null, 0, value, null);
        }

        static AppendCell formula(String value) {
            return new AppendCell(Kind.FORMULA, null, 0, false, value);
        }
    }

    static DocumentMutationDraft appendRow(Path source, Path tempOutput, DocumentMutationRequest request) {
        SheetLocation location = SheetLocation.parseSheetOnly(request.location());
        List<String> rowValues = request.rowValues();
        if (rowValues == null || rowValues.isEmpty()) {
            throw new SprigException("append_row 需要 rowValues 提供至少一列的值");
        }
        if (rowValues.size() > CellRefs.MAX_COLS) {
            throw new SprigException("append_row 的 rowValues 有 " + rowValues.size() + " 列，超过最大列数 "
                    + CellRefs.MAX_COLS);
        }
        AppendType type = parseAppendType(request.values().get("valueType"));
        List<AppendCell> parsed = new ArrayList<>(rowValues.size());
        for (int i = 0; i < rowValues.size(); i++) {
            parsed.add(parseAppendCell(rowValues.get(i), type, i));
        }
        XlsxMutator.Prepared prepared = XlsxMutator.prepareExisting(source);
        DataFormatter formatter = prepared.formatter();
        String actualSheet;
        int targetRow;
        String summary;
        WorkbookSnapshot.State before;
        try (XlsxMutator.Opened opened = XlsxMutator.openWorkbook(source)) {
            XSSFWorkbook workbook = opened.workbook();
            XSSFSheet sheet = XlsxCellValues.findSheet(workbook, location.sheetName());
            actualSheet = sheet.getSheetName();
            before = WorkbookSnapshot.capture(workbook, formatter);
            int lastNonEmpty = -1;
            for (Row row : sheet) {
                if (XlsxCellValues.rowHasContent(row)) {
                    lastNonEmpty = Math.max(lastNonEmpty, row.getRowNum());
                }
            }
            targetRow = lastNonEmpty + 1;
            if (targetRow >= CellRefs.MAX_ROWS) {
                throw new SprigException("工作表已到最大行数 " + CellRefs.MAX_ROWS + "，无法追加新行");
            }
            XSSFRow existing = sheet.getRow(targetRow);
            if (existing != null && XlsxCellValues.rowHasContent(existing)) {
                throw new SprigException("追加位置 " + actualSheet + "!" + (targetRow + 1)
                        + " 已存在非空内容，已中止（append_row 不覆盖既有行）");
            }
            XSSFRow row = existing != null ? existing : sheet.createRow(targetRow);
            for (int i = 0; i < parsed.size(); i++) {
                AppendCell append = parsed.get(i);
                if (append.kind() == AppendCell.Kind.SKIP) {
                    continue;
                }
                XSSFCell cell = row.getCell(i);
                if (cell == null) {
                    cell = row.createCell(i);
                }
                switch (append.kind()) {
                    case TEXT -> cell.setCellValue(append.text());
                    case NUMBER -> cell.setCellValue(append.number());
                    case BOOLEAN -> cell.setCellValue(append.bool());
                    case FORMULA -> {
                        cell.setCellFormula(append.formula());
                        XlsxCellValues.clearCached(cell);
                    }
                    default -> {
                        // SKIP 已在上方处理。
                    }
                }
            }
            summary = appendSummary(actualSheet, targetRow, parsed);
            XlsxMutator.writeWorkbook(workbook, tempOutput);
        }
        return verifyAppend(tempOutput, prepared, formatter, actualSheet, targetRow, parsed, summary, before);
    }

    private static DocumentMutationDraft verifyAppend(Path tempOutput, XlsxMutator.Prepared prepared,
                                                      DataFormatter formatter, String actualSheet, int targetRow,
                                                      List<AppendCell> parsed, String summary,
                                                      WorkbookSnapshot.State before) {
        XlsxMutator.requireValidOutput(tempOutput);
        WorkbookSnapshot.State after;
        List<String> invariants = new ArrayList<>();
        Set<String> rowKeys = new HashSet<>(WorkbookSnapshot.keysInRow(before.cells().keySet(), actualSheet, targetRow));
        int written = 0;
        try (XlsxMutator.Opened opened = XlsxMutator.openWorkbook(tempOutput)) {
            XSSFWorkbook check = opened.workbook();
            after = WorkbookSnapshot.capture(check, formatter);
            XSSFSheet sheet = XlsxCellValues.findSheet(check, actualSheet);
            String rowRef = parsed.size() == 1 ? CellRefs.cellRef(targetRow, 0)
                    : CellRefs.cellRef(targetRow, 0) + ":" + CellRefs.cellRef(targetRow, parsed.size() - 1);
            for (int i = 0; i < parsed.size(); i++) {
                AppendCell append = parsed.get(i);
                String ref = actualSheet + "!" + CellRefs.cellRef(targetRow, i);
                XSSFCell cell = XlsxCellValues.getCell(sheet, targetRow, i);
                if (append.kind() == AppendCell.Kind.SKIP) {
                    if (cell != null && cell.getCellType() != CellType.BLANK) {
                        throw XlsxCellValues.failure("追加行 " + ref + " 应为空，但写入后存在内容");
                    }
                    continue;
                }
                verifyAppendCell(cell, append, ref);
                written++;
                rowKeys.add(WorkbookSnapshot.key(actualSheet, targetRow, i));
            }
            invariants.add("重开核对：追加位置为原最后一个非空行之后（第 " + (targetRow + 1) + " 行），新行 "
                    + actualSheet + "!" + rowRef + " 的 " + written + " 个非空单元格值与公式与输入一致");
        }
        int compared = WorkbookSnapshot.verifyCellsUnchanged(before, after, rowKeys::contains, "追加 " + actualSheet
                + " 第 " + (targetRow + 1) + " 行");
        invariants.add("重开核对：其余 " + compared + " 个原有单元格的显示值与公式均未变（含其它行公式）");
        invariants.addAll(WorkbookSnapshot.verifyStructure(before, after, "追加行"));
        invariants.addAll(XlsxArchiveShape.verifyPreserved(prepared.archive(), XlsxArchiveShape.capture(tempOutput)));
        invariants.add("重开核对：写入后容器结构有效且无宏/ActiveX/嵌入活动内容（活动内容 0 项）");
        boolean appendedFormula = parsed.stream().anyMatch(cell -> cell.kind() == AppendCell.Kind.FORMULA);
        String firstFormula = parsed.stream().filter(cell -> cell.kind() == AppendCell.Kind.FORMULA)
                .map(AppendCell::formula).findFirst().orElse(null);
        List<String> warnings = XlsxCellValues.formulaWarnings(appendedFormula, firstFormula, after,
                prepared.container().externalLinks());
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    private static void verifyAppendCell(XSSFCell cell, AppendCell append, String ref) {
        if (cell == null) {
            throw XlsxCellValues.failure("追加行单元格 " + ref + " 未写入");
        }
        switch (append.kind()) {
            case TEXT -> {
                if (cell.getCellType() != CellType.STRING || !cell.getStringCellValue().equals(append.text())) {
                    throw XlsxCellValues.failure("追加行单元格 " + ref + " 的文本值与输入不一致");
                }
            }
            case NUMBER -> {
                if (cell.getCellType() != CellType.NUMERIC
                        || Double.compare(cell.getNumericCellValue(), append.number()) != 0) {
                    throw XlsxCellValues.failure("追加行单元格 " + ref + " 的数字值与输入不一致");
                }
            }
            case BOOLEAN -> {
                if (cell.getCellType() != CellType.BOOLEAN || cell.getBooleanCellValue() != append.bool()) {
                    throw XlsxCellValues.failure("追加行单元格 " + ref + " 的布尔值与输入不一致");
                }
            }
            case FORMULA -> {
                if (cell.getCellType() != CellType.FORMULA
                        || !WorkbookSnapshot.normalizeFormula(cell.getCellFormula()).equals(append.formula())) {
                    throw XlsxCellValues.failure("追加行单元格 " + ref + " 的公式与输入不一致");
                }
                if (cell.getCTCell().isSetV()) {
                    throw XlsxCellValues.failure("追加行单元格 " + ref + " 的新公式带有缓存值，状态不符合预期");
                }
            }
            default -> throw XlsxCellValues.failure("追加行单元格 " + ref + " 出现未预期状态");
        }
    }

    private static AppendType parseAppendType(String raw) {
        String text = raw == null || raw.isBlank() ? "auto" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (text) {
            case "auto" -> AppendType.AUTO;
            case "text" -> AppendType.TEXT;
            case "formula" -> AppendType.FORMULA;
            case "number" -> AppendType.NUMBER;
            case "boolean" -> AppendType.BOOLEAN;
            default -> throw new SprigException("不支持的 valueType: " + raw
                    + "（append_row 可选 auto/text/formula/number/boolean，默认 auto）");
        };
    }

    private static AppendCell parseAppendCell(String raw, AppendType type, int col) {
        try {
            return switch (type) {
                case TEXT -> raw.isEmpty() ? AppendCell.skip() : AppendCell.text(raw);
                case AUTO -> {
                    if (raw.trim().startsWith("=")) {
                        yield AppendCell.formula(XlsxCellValues.parseFormula(raw, "rowValues"));
                    }
                    yield raw.isEmpty() ? AppendCell.skip() : AppendCell.text(raw);
                }
                case FORMULA -> AppendCell.formula(XlsxCellValues.parseFormula(raw, "rowValues"));
                case NUMBER -> AppendCell.number(XlsxCellValues.parseNumber(raw, "rowValues"));
                case BOOLEAN -> AppendCell.bool(XlsxCellValues.parseBoolean(raw, "rowValues"));
            };
        } catch (SprigException ex) {
            throw new SprigException("append_row 第 " + (col + 1) + " 列（" + CellRefs.columnName(col) + "）: "
                    + ex.getMessage(), ex);
        }
    }

    private static String appendSummary(String sheetName, int targetRow, List<AppendCell> cells) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < cells.size(); i++) {
            AppendCell cell = cells.get(i);
            String ref = CellRefs.cellRef(targetRow, i);
            parts.add(switch (cell.kind()) {
                case SKIP -> ref + "=（空）";
                case TEXT -> ref + "=" + (cell.text().startsWith("=")
                        ? "「" + XlsxCellValues.summaryValue(cell.text()) + "」"
                        : XlsxCellValues.summaryValue(cell.text()));
                case NUMBER -> ref + "=" + XlsxCellValues.numberText(cell.number());
                case BOOLEAN -> ref + "=" + cell.bool();
                case FORMULA -> ref + "=[公式 " + CellText.formulaDisplay(cell.formula()) + "]";
            });
        }
        return sheetName + " 追加第 " + (targetRow + 1) + " 行：" + String.join("、", parts) + "，其余行不变";
    }
}
