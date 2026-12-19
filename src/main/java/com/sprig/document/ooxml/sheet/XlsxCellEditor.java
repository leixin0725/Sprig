package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * XLSX 单格改写：旧值核对（普通单元格比显示值；公式单元格只允许 valueType=formula 且比对公式原文）、
 * 公式保护、文本/数字/布尔类型写入、公式旧缓存清理与样式保留；写后重开核对目标、非目标单元格、工作表/合并区与压缩容器旁路条目。
 */
final class XlsxCellEditor {

    private XlsxCellEditor() {
    }

    private enum ValueType { TEXT, FORMULA, NUMBER, BOOLEAN }

    static DocumentMutationDraft setCell(Path source, Path tempOutput, DocumentMutationRequest request) {
        SheetLocation.CellTarget target = SheetLocation.parseCellLocation(request.location());
        if (request.expectedOldValue() == null) {
            throw new SprigException("set_cell 必须提供 expectedOldValue（目标当前显示值；公式目标填公式原文）");
        }
        if (request.newValue() == null) {
            throw new SprigException("set_cell 必须提供 newValue");
        }
        ValueType type = parseValueType(request.values().get("valueType"));
        XlsxMutator.Prepared prepared = XlsxMutator.prepareExisting(source);
        DataFormatter formatter = prepared.formatter();
        String actualSheet;
        String loc;
        String newFormulaText = null;
        String summary;
        boolean newIsFormula;
        WorkbookSnapshot.State before;
        try (XlsxMutator.Opened opened = XlsxMutator.openWorkbook(source)) {
            XSSFWorkbook workbook = opened.workbook();
            XSSFSheet sheet = XlsxCellValues.findSheet(workbook, target.sheetName());
            actualSheet = sheet.getSheetName();
            loc = actualSheet + "!" + CellRefs.cellRef(target.row(), target.col());
            before = WorkbookSnapshot.capture(workbook, formatter);
            XSSFCell cell = XlsxCellValues.getCell(sheet, target.row(), target.col());
            boolean wasFormula = cell != null && cell.getCellType() == CellType.FORMULA;
            if (wasFormula) {
                String oldFormula = WorkbookSnapshot.normalizeFormula(cell.getCellFormula());
                if (type != ValueType.FORMULA) {
                    throw new SprigException("目标为公式，默认不覆盖；如需改写公式请 valueType=formula 并以公式原文作为旧值（目标 "
                            + loc + " 当前公式 " + CellText.formulaDisplay(oldFormula) + "）");
                }
                if (!XlsxCellValues.formulaMatches(request.expectedOldValue(), oldFormula)) {
                    throw new SprigException("旧值不匹配：目标 " + loc + " 当前公式为 "
                            + CellText.formulaDisplay(oldFormula) + "，expectedOldValue 为「"
                            + request.expectedOldValue() + "」；未做任何修改");
                }
                newFormulaText = XlsxCellValues.parseFormula(request.newValue(), "newValue");
                cell.setCellFormula(newFormulaText);
                XlsxCellValues.clearCached(cell);
                newIsFormula = true;
                summary = loc + " 从 " + CellText.formulaDisplay(oldFormula) + " 改到 "
                        + CellText.formulaDisplay(newFormulaText) + "，其余单元格不变";
            } else {
                String oldDisplay = WorkbookSnapshot.display(cell, formatter, workbook.isDate1904());
                if (!oldDisplay.equals(request.expectedOldValue())) {
                    throw new SprigException("旧值不匹配：目标 " + loc + " 当前显示值为「" + oldDisplay
                            + "」，expectedOldValue 为「" + request.expectedOldValue() + "」；未做任何修改");
                }
                XSSFCell editable = cell != null ? cell : XlsxCellValues.createCell(sheet, target.row(), target.col());
                switch (type) {
                    case TEXT -> {
                        editable.setCellValue(request.newValue());
                        newIsFormula = false;
                        summary = loc + " 从 " + XlsxCellValues.summaryValue(oldDisplay) + " 改到 "
                                + XlsxCellValues.summaryValue(request.newValue()) + "，其余单元格不变";
                    }
                    case NUMBER -> {
                        double number = XlsxCellValues.parseNumber(request.newValue(), "newValue");
                        editable.setCellValue(number);
                        newIsFormula = false;
                        summary = loc + " 从 " + XlsxCellValues.summaryValue(oldDisplay) + " 改到 "
                                + XlsxCellValues.numberText(number) + "，其余单元格不变";
                    }
                    case BOOLEAN -> {
                        boolean bool = XlsxCellValues.parseBoolean(request.newValue(), "newValue");
                        editable.setCellValue(bool);
                        newIsFormula = false;
                        summary = loc + " 从 " + XlsxCellValues.summaryValue(oldDisplay) + " 改到 " + bool
                                + "，其余单元格不变";
                    }
                    default -> {
                        newFormulaText = XlsxCellValues.parseFormula(request.newValue(), "newValue");
                        editable.setCellFormula(newFormulaText);
                        XlsxCellValues.clearCached(editable);
                        newIsFormula = true;
                        summary = loc + " 从 " + XlsxCellValues.summaryValue(oldDisplay) + " 改到 "
                                + CellText.formulaDisplay(newFormulaText) + "，其余单元格不变";
                    }
                }
            }
            XlsxMutator.writeWorkbook(workbook, tempOutput);
        }
        return verifySetCell(tempOutput, prepared, formatter, actualSheet, target, type, request.newValue(),
                newFormulaText, newIsFormula, summary, before, loc);
    }

    private static DocumentMutationDraft verifySetCell(Path tempOutput, XlsxMutator.Prepared prepared,
                                                       DataFormatter formatter, String actualSheet,
                                                       SheetLocation.CellTarget target, ValueType type,
                                                       String newValue, String newFormulaText, boolean newIsFormula,
                                                       String summary, WorkbookSnapshot.State before, String loc) {
        XlsxMutator.requireValidOutput(tempOutput);
        WorkbookSnapshot.State after;
        String targetInvariant;
        try (XlsxMutator.Opened opened = XlsxMutator.openWorkbook(tempOutput)) {
            XSSFWorkbook check = opened.workbook();
            after = WorkbookSnapshot.capture(check, formatter);
            XSSFSheet sheet = XlsxCellValues.findSheet(check, actualSheet);
            XSSFCell cell = XlsxCellValues.getCell(sheet, target.row(), target.col());
            targetInvariant = verifySetCellTarget(type, newValue, target, newFormulaText, newIsFormula, cell, after,
                    actualSheet, loc);
        }
        String targetKey = WorkbookSnapshot.key(actualSheet, target.row(), target.col());
        List<String> invariants = new ArrayList<>();
        invariants.add(targetInvariant);
        int compared = WorkbookSnapshot.verifyCellsUnchanged(before, after, key -> key.equals(targetKey),
                "修改 " + loc);
        invariants.add("重开核对：其余 " + compared + " 个非目标单元格的显示值与公式均未变");
        invariants.addAll(WorkbookSnapshot.verifyStructure(before, after, "修改 " + loc));
        invariants.addAll(XlsxArchiveShape.verifyPreserved(prepared.archive(), XlsxArchiveShape.capture(tempOutput)));
        invariants.add("重开核对：写入后容器结构有效且无宏/ActiveX/嵌入活动内容（活动内容 0 项）");
        List<String> warnings = XlsxCellValues.formulaWarnings(newIsFormula, newFormulaText, after,
                prepared.container().externalLinks());
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    private static String verifySetCellTarget(ValueType type, String newValue, SheetLocation.CellTarget target,
                                              String newFormula, boolean newIsFormula, XSSFCell cell,
                                              WorkbookSnapshot.State after, String actualSheet, String loc) {
        String key = WorkbookSnapshot.key(actualSheet, target.row(), target.col());
        if (newIsFormula) {
            if (cell == null || cell.getCellType() != CellType.FORMULA) {
                throw XlsxCellValues.failure("目标 " + loc + " 写入后不是公式单元格");
            }
            if (!WorkbookSnapshot.normalizeFormula(cell.getCellFormula()).equals(newFormula)) {
                throw XlsxCellValues.failure("目标 " + loc + " 写入后的公式与预期不一致");
            }
            if (cell.getCTCell().isSetV()) {
                throw XlsxCellValues.failure("目标 " + loc + " 的新公式仍残留旧缓存值，可能误导后续读取");
            }
            WorkbookSnapshot.CellSnap snap = after.cells().get(key);
            if (snap == null || !"（无缓存）".equals(snap.display())) {
                throw XlsxCellValues.failure("目标 " + loc + " 的公式缓存未清空，重开后显示状态不符合预期");
            }
            return "重开核对：目标 " + loc + " 的公式与预期一致（" + CellText.formulaDisplay(newFormula)
                    + "），旧缓存已清除";
        }
        if (cell == null) {
            throw XlsxCellValues.failure("目标 " + loc + " 写入后单元格缺失");
        }
        switch (type) {
            case TEXT -> {
                if (cell.getCellType() != CellType.STRING || !cell.getStringCellValue().equals(newValue)) {
                    throw XlsxCellValues.failure("目标 " + loc + " 写入后的文本值与预期不一致");
                }
                return "重开核对：目标 " + loc + " 的文本值与预期一致（样式保留）";
            }
            case NUMBER -> {
                double expected = XlsxCellValues.parseNumber(newValue, "newValue");
                if (cell.getCellType() != CellType.NUMERIC
                        || Double.compare(cell.getNumericCellValue(), expected) != 0) {
                    throw XlsxCellValues.failure("目标 " + loc + " 写入后的数字值与预期不一致");
                }
                return "重开核对：目标 " + loc + " 的数字值与预期一致（样式保留）";
            }
            case BOOLEAN -> {
                boolean expected = XlsxCellValues.parseBoolean(newValue, "newValue");
                if (cell.getCellType() != CellType.BOOLEAN || cell.getBooleanCellValue() != expected) {
                    throw XlsxCellValues.failure("目标 " + loc + " 写入后的布尔值与预期不一致");
                }
                return "重开核对：目标 " + loc + " 的布尔值与预期一致（样式保留）";
            }
            default -> throw XlsxCellValues.failure("目标 " + loc + " 的类型状态异常");
        }
    }

    private static ValueType parseValueType(String raw) {
        String text = raw == null || raw.isBlank() ? "text" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (text) {
            case "text" -> ValueType.TEXT;
            case "formula" -> ValueType.FORMULA;
            case "number" -> ValueType.NUMBER;
            case "boolean" -> ValueType.BOOLEAN;
            default -> throw new SprigException("不支持的 valueType: " + raw
                    + "（set_cell 可选 text/formula/number/boolean，默认 text）");
        };
    }
}
