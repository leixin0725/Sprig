package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 新建 XLSX：解析 JSON / TSV / CSV → 校验工作表名与行/单元格预算 → 写入普通数据（不设表头样式）
 * → 重新打开逐格核对类型与值、工作表名与顺序，并确认容器无活动内容。
 */
final class XlsxWorkbookCreator {

    private XlsxWorkbookCreator() {
    }

    static DocumentMutationDraft create(Path tempOutput, DocumentMutationRequest request) {
        XlsxCreatePayload.ParseResult payload = XlsxCreatePayload.parse(request);
        validateSheetNames(payload.sheets());
        long[] totals = measure(payload.sheets());
        if (totals[0] > SheetXmlProbe.ROW_BUDGET || totals[1] > SheetXmlProbe.CELL_BUDGET) {
            throw new SprigException("大表超出单次安全修改预算，请缩小目标或先拆分（输入约 " + totals[0] + " 行、"
                    + totals[1] + " 个单元格；单次上限 " + SheetXmlProbe.ROW_BUDGET + " 行、"
                    + SheetXmlProbe.CELL_BUDGET + " 个单元格）");
        }
        DataFormatter formatter = new DataFormatter(Locale.ROOT);
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            writeSheets(workbook, payload.sheets());
            XlsxMutator.writeWorkbook(workbook, tempOutput);
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException("生成 XLSX 失败: " + XlsxMutator.message(ex), ex);
        }
        return verify(tempOutput, payload, formatter);
    }

    private static void writeSheets(XSSFWorkbook workbook, List<XlsxCreatePayload.SheetData> sheets) {
        for (XlsxCreatePayload.SheetData sheetData : sheets) {
            XSSFSheet sheet = workbook.createSheet(sheetData.name());
            for (int r = 0; r < sheetData.rows().size(); r++) {
                List<XlsxCreatePayload.CellData> rowData = sheetData.rows().get(r);
                if (!hasValue(rowData)) {
                    continue;
                }
                Row row = sheet.createRow(r);
                for (int c = 0; c < rowData.size(); c++) {
                    XlsxCreatePayload.CellData data = rowData.get(c);
                    if (data.isEmpty()) {
                        continue;
                    }
                    Cell cell = row.createCell(c);
                    if (data.text() != null) {
                        cell.setCellValue(data.text());
                    } else if (data.number() != null) {
                        cell.setCellValue(data.number());
                    } else if (data.bool() != null) {
                        cell.setCellValue(data.bool());
                    }
                }
            }
        }
    }

    private static void validateSheetNames(List<XlsxCreatePayload.SheetData> sheets) {
        if (sheets.isEmpty()) {
            throw new SprigException("新建 XLSX 至少需要一张工作表");
        }
        Set<String> seen = new HashSet<>();
        for (XlsxCreatePayload.SheetData sheet : sheets) {
            String name = sheet.name();
            if (name == null || name.isEmpty()) {
                throw new SprigException("工作表名不能为空");
            }
            if (name.length() > 31) {
                throw new SprigException("工作表名不合法：「" + name + "」长度 " + name.length() + " 超过 31 个字符上限");
            }
            for (int i = 0; i < name.length(); i++) {
                char ch = name.charAt(i);
                if (ch == ':' || ch == '\\' || ch == '/' || ch == '?' || ch == '*' || ch == '[' || ch == ']'
                        || ch < 0x20) {
                    throw new SprigException("工作表名不合法：「" + name + "」不能包含 : \\ / ? * [ ] 或控制字符");
                }
            }
            if (name.startsWith("'") || name.endsWith("'")) {
                throw new SprigException("工作表名不合法：「" + name + "」不能以单引号开头或结尾");
            }
            String folded = name.toLowerCase(Locale.ROOT);
            if (!seen.add(folded)) {
                throw new SprigException("工作表名重复：「" + name + "」（工作表名不区分大小写）");
            }
        }
    }

    /** 返回 {非空行总数, 非空单元格总数}，同时校验列宽与超长输入。 */
    private static long[] measure(List<XlsxCreatePayload.SheetData> sheets) {
        long rows = 0;
        long cells = 0;
        for (XlsxCreatePayload.SheetData sheet : sheets) {
            for (int r = 0; r < sheet.rows().size(); r++) {
                List<XlsxCreatePayload.CellData> row = sheet.rows().get(r);
                if (row.size() > CellRefs.MAX_COLS) {
                    throw new SprigException("工作表「" + sheet.name() + "」第 " + (r + 1) + " 行有 " + row.size()
                            + " 列，超过最大列数 " + CellRefs.MAX_COLS);
                }
                int count = 0;
                for (XlsxCreatePayload.CellData cell : row) {
                    if (!cell.isEmpty()) {
                        count++;
                    }
                }
                if (count > 0) {
                    rows++;
                    cells += count;
                }
            }
        }
        return new long[]{rows, cells};
    }

    private static boolean hasValue(List<XlsxCreatePayload.CellData> row) {
        for (XlsxCreatePayload.CellData cell : row) {
            if (!cell.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static DocumentMutationDraft verify(Path tempOutput, XlsxCreatePayload.ParseResult payload,
                                                DataFormatter formatter) {
        XlsxContainer.Info info = XlsxMutator.requireValidOutput(tempOutput);
        List<String> invariants = new ArrayList<>();
        Set<String> expectedKeys = new LinkedHashSet<>();
        int expectedCount = 0;
        List<String> expectedNames = new ArrayList<>();
        for (XlsxCreatePayload.SheetData sheet : payload.sheets()) {
            expectedNames.add(sheet.name());
        }
        try (XlsxMutator.Opened opened = XlsxMutator.openWorkbook(tempOutput)) {
            XSSFWorkbook check = opened.workbook();
            List<String> actualNames = new ArrayList<>();
            for (int i = 0; i < check.getNumberOfSheets(); i++) {
                actualNames.add(check.getSheetName(i));
            }
            if (!actualNames.equals(expectedNames)) {
                throw new SprigException("新建后核对失败：工作表名称或顺序不一致（期望 " + expectedNames + "，实际 "
                        + actualNames + "）；已中止，原文件未改动");
            }
            invariants.add("重开核对：工作表 " + expectedNames.size() + " 张（" + String.join("、", expectedNames)
                    + "）名称与顺序一致");
            for (XlsxCreatePayload.SheetData sheetData : payload.sheets()) {
                XSSFSheet sheet = check.getSheet(sheetData.name());
                for (int r = 0; r < sheetData.rows().size(); r++) {
                    List<XlsxCreatePayload.CellData> rowData = sheetData.rows().get(r);
                    for (int c = 0; c < rowData.size(); c++) {
                        XlsxCreatePayload.CellData expected = rowData.get(c);
                        if (expected.isEmpty()) {
                            continue;
                        }
                        String ref = sheetData.name() + "!" + CellRefs.cellRef(r, c);
                        Row row = sheet.getRow(r);
                        Cell cell = row == null ? null : row.getCell(c);
                        if (cell == null) {
                            throw new SprigException("新建后核对失败：单元格 " + ref + " 未写入；已中止，原文件未改动");
                        }
                        verifyCell(cell, expected, ref);
                        expectedKeys.add(WorkbookSnapshot.key(sheetData.name(), r, c));
                        expectedCount++;
                    }
                }
            }
            WorkbookSnapshot.State actual = WorkbookSnapshot.capture(check, formatter);
            if (!actual.cells().keySet().equals(expectedKeys)) {
                Set<String> extra = new LinkedHashSet<>(actual.cells().keySet());
                extra.removeAll(expectedKeys);
                Set<String> missing = new LinkedHashSet<>(expectedKeys);
                missing.removeAll(actual.cells().keySet());
                throw new SprigException("新建后核对失败：写入的单元格集合与输入不一致（缺失 " + missing + "，多出 "
                        + extra + "）；已中止，原文件未改动");
            }
            invariants.add("重开核对：全部 " + expectedCount + " 个非空单元格的值与类型与输入一致，且无多余单元格");
        }
        invariants.add("重开核对：容器结构有效（ZIP 与 XML 安全扫描通过），无宏/ActiveX/嵌入活动内容（活动内容 0 项，"
                + info.entryCount() + " 个 ZIP 条目）");
        List<String> warnings = new ArrayList<>();
        if (payload.plainText()) {
            warnings.add("TSV/CSV 按纯文本写入全部字段（前导零等文本形态保留），首行作为普通数据，不自动设置表头样式");
        }
        return new DocumentMutationDraft(summary(payload.sheets()), warnings, invariants);
    }

    private static void verifyCell(Cell cell, XlsxCreatePayload.CellData expected, String ref) {
        if (expected.text() != null) {
            if (cell.getCellType() != CellType.STRING || !cell.getStringCellValue().equals(expected.text())) {
                throw new SprigException("新建后核对失败：单元格 " + ref + " 的文本值与输入不一致；已中止，原文件未改动");
            }
        } else if (expected.number() != null) {
            if (cell.getCellType() != CellType.NUMERIC
                    || Double.compare(cell.getNumericCellValue(), expected.number()) != 0) {
                throw new SprigException("新建后核对失败：单元格 " + ref + " 的数字值与输入不一致；已中止，原文件未改动");
            }
        } else {
            if (cell.getCellType() != CellType.BOOLEAN
                    || cell.getBooleanCellValue() != expected.bool()) {
                throw new SprigException("新建后核对失败：单元格 " + ref + " 的布尔值与输入不一致；已中止，原文件未改动");
            }
        }
    }

    private static String summary(List<XlsxCreatePayload.SheetData> sheets) {
        List<String> parts = new ArrayList<>();
        for (XlsxCreatePayload.SheetData sheet : sheets) {
            int rows = 0;
            int cols = 0;
            for (List<XlsxCreatePayload.CellData> row : sheet.rows()) {
                int count = 0;
                for (XlsxCreatePayload.CellData cell : row) {
                    if (!cell.isEmpty()) {
                        count++;
                    }
                }
                if (count > 0) {
                    rows++;
                    cols = Math.max(cols, count);
                }
            }
            parts.add(sheet.name() + "（" + rows + " 行 × " + cols + " 列）");
        }
        return "新建 XLSX：工作表 " + String.join("、", parts) + "，共 " + sheets.size() + " 张";
    }
}
