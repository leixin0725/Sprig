package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCell;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** XLSX 写入路径：新建（JSON/TSV/CSV）、set_cell（文本/数字/布尔/公式保护与缓存清理）、append_row、不变量与大表拒写。 */
class OoxmlSheetMutateTest {

    private static final DocumentFormat XLSX = DocumentFormat.XLSX;
    private static final OoxmlSheetAdapter ADAPTER = new OoxmlSheetAdapter();

    @TempDir
    static Path dir;

    static Path basic;
    static Path media;
    static Path blankTrailing;
    static Path oversizedRows;
    static Path oversizedCells;
    static Path active;

    @BeforeAll
    static void setUp() throws Exception {
        basic = XlsxFixtures.basic(dir);
        media = XlsxFixtures.media(dir);
        blankTrailing = XlsxFixtures.blankTrailing(dir);
        oversizedRows = XlsxFixtures.oversizedRows(dir);
        oversizedCells = XlsxFixtures.oversizedCells(dir);
        active = XlsxFixtures.withActiveContent(media, dir, "active.xlsx");
    }

    // ---------------------------------------------------------------- set_cell

    @Test
    void setCellTextKeepsStyleAndReportsInvariants() throws Exception {
        Path out = emptyFile();
        DocumentMutationDraft draft = setCell(basic, out, "sheet:数据!A1", "姓名", "学生姓名", Map.of());
        assertEquals("数据!A1 从 姓名 改到 学生姓名，其余单元格不变", draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(line -> line.contains("未重新计算公式") && line.contains("其它公式")));
        assertTrue(draft.warnings().stream().noneMatch(line -> line.contains("新公式")));
        assertInvariant(draft, "目标 数据!A1 的文本值与预期一致");
        assertInvariant(draft, "其余 47 个非目标单元格的显示值与公式均未变");
        assertInvariant(draft, "工作表数量与名称未变（4 张：数据、汇总、备注、隐藏页）");
        assertInvariant(draft, "合并区未变（2 处）");
        assertInvariant(draft, "ZIP 媒体条目 0 个内容未变");
        assertInvariant(draft, "ZIP 关系条目 2 个名称未变");
        assertInvariant(draft, "外部链接数量未变（0 个）");
        assertInvariant(draft, "无宏/ActiveX/嵌入活动内容");

        try (XSSFWorkbook wb = new XSSFWorkbook(out.toFile())) {
            XSSFSheet sheet = wb.getSheet("数据");
            XSSFCell cell = (XSSFCell) sheet.getRow(0).getCell(0);
            assertEquals(CellType.STRING, cell.getCellType());
            assertEquals("学生姓名", cell.getStringCellValue());
            assertTrue(wb.getFontAt(cell.getCellStyle().getFontIndex()).getBold(), "表头加粗样式应保留");
            // 非目标公式与缓存保持原样
            XSSFCell formula = (XSSFCell) sheet.getRow(5).getCell(1);
            assertEquals("SUM(B2:B5)", formula.getCellFormula());
            assertTrue(formula.getCTCell().isSetV());
            assertEquals(300.0, Double.parseDouble(formula.getCTCell().getV()));
            assertEquals(2, sheet.getMergedRegions().size());
            assertEquals("姓名", new XSSFWorkbook(basic.toFile()).getSheet("数据").getRow(0).getCell(0).getStringCellValue(),
                    "源文件不得被修改");
        }
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:数据!A1:B2", 1000));
        String body = read.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(body.contains("A1: 学生姓名 [文本]"));
        assertTrue(body.contains("B2: 90 [数字]"));
    }

    @Test
    void setCellWritesNumberBooleanAndLiteralText() throws Exception {
        Path numberOut = emptyFile();
        DocumentMutationDraft numberDraft = setCell(basic, numberOut, "sheet:数据!B9", "12", "21", Map.of("valueType", "number"));
        assertEquals("数据!B9 从 12 改到 21，其余单元格不变", numberDraft.summary());
        assertInvariant(numberDraft, "目标 数据!B9 的数字值与预期一致");
        try (XSSFWorkbook wb = new XSSFWorkbook(numberOut.toFile())) {
            Cell cell = wb.getSheet("数据").getRow(8).getCell(1);
            assertEquals(CellType.NUMERIC, cell.getCellType());
            assertEquals(21.0, cell.getNumericCellValue());
        }
        DocumentReadResult readNumber = ADAPTER.read(numberOut, XLSX, DocumentReadRequest.range("sheet:数据!B9", 500));
        assertEquals("B9: 21 [数字]", readNumber.fragments().get(0).body());

        Path boolOut = emptyFile();
        DocumentMutationDraft boolDraft = setCell(basic, boolOut, "sheet:数据!E2", "TRUE", "false", Map.of("valueType", "boolean"));
        assertEquals("数据!E2 从 TRUE 改到 false，其余单元格不变", boolDraft.summary());
        assertInvariant(boolDraft, "目标 数据!E2 的布尔值与预期一致");
        try (XSSFWorkbook wb = new XSSFWorkbook(boolOut.toFile())) {
            Cell cell = wb.getSheet("数据").getRow(1).getCell(4);
            assertEquals(CellType.BOOLEAN, cell.getCellType());
            assertFalse(cell.getBooleanCellValue());
        }
        DocumentReadResult readBool = ADAPTER.read(boolOut, XLSX, DocumentReadRequest.range("sheet:数据!E2", 500));
        assertEquals("E2: FALSE [布尔]", readBool.fragments().get(0).body());

        Path textOut = emptyFile();
        DocumentMutationDraft textDraft = setCell(basic, textOut, "sheet:数据!C2", "三好学生", "=SUM(A1:A2)", Map.of());
        assertEquals("数据!C2 从 三好学生 改到 =SUM(A1:A2)，其余单元格不变", textDraft.summary());
        assertInvariant(textDraft, "目标 数据!C2 的文本值与预期一致");
        try (XSSFWorkbook wb = new XSSFWorkbook(textOut.toFile())) {
            XSSFCell cell = (XSSFCell) wb.getSheet("数据").getRow(1).getCell(2);
            assertEquals(CellType.STRING, cell.getCellType(), "默认 text 写入即使以 = 开头也必须是字符串，不能变成公式");
            assertEquals("=SUM(A1:A2)", cell.getStringCellValue());
            assertFalse(cell.getCTCell().isSetF());
        }
        DocumentReadResult readText = ADAPTER.read(textOut, XLSX, DocumentReadRequest.range("sheet:数据!C2", 500));
        assertEquals("C2: =SUM(A1:A2) [文本]", readText.fragments().get(0).body());

        Path numericTextOut = emptyFile();
        setCell(basic, numericTextOut, "sheet:数据!B9", "12", "00123", Map.of());
        try (XSSFWorkbook wb = new XSSFWorkbook(numericTextOut.toFile())) {
            Cell cell = wb.getSheet("数据").getRow(8).getCell(1);
            assertEquals(CellType.STRING, cell.getCellType());
            assertEquals("00123", cell.getStringCellValue());
        }
        DocumentReadResult readNumericText = ADAPTER.read(numericTextOut, XLSX, DocumentReadRequest.range("sheet:数据!B9", 500));
        assertEquals("B9: 00123 [文本]", readNumericText.fragments().get(0).body());

        Path blankOut = emptyFile();
        DocumentMutationDraft blankDraft = setCell(basic, blankOut, "sheet:数据!H2", "", "新增", Map.of());
        assertEquals("数据!H2 从 （空） 改到 新增，其余单元格不变", blankDraft.summary());
        assertInvariant(blankDraft, "目标 数据!H2 的文本值与预期一致");
        assertInvariant(blankDraft, "其余 48 个非目标单元格的显示值与公式均未变");
        try (XSSFWorkbook wb = new XSSFWorkbook(blankOut.toFile())) {
            Cell cell = wb.getSheet("数据").getRow(1).getCell(7);
            assertEquals(CellType.STRING, cell.getCellType());
            assertEquals("新增", cell.getStringCellValue());
        }
    }

    @Test
    void formulaCellsAreProtectedAndOnlyRewritableAsFormulaWithOriginalFormula() throws Exception {
        String oldFormula = "=SUM(B2:B5)";

        Path protectedOut = emptyFile();
        SprigException protect = assertThrows(SprigException.class,
                () -> setCell(basic, protectedOut, "sheet:数据!B6", "300", "400", Map.of()));
        assertTrue(protect.getMessage().contains("目标为公式，默认不覆盖"), protect.getMessage());
        assertTrue(protect.getMessage().contains("valueType=formula"), protect.getMessage());
        assertTrue(protect.getMessage().contains(oldFormula), protect.getMessage());
        assertEquals(0, Files.size(protectedOut), "被拒绝的修改不得写出内容");

        SprigException textOnFormula = assertThrows(SprigException.class,
                () -> setCell(basic, protectedOut, "sheet:数据!B6", oldFormula, "400", Map.of("valueType", "text")));
        assertTrue(textOnFormula.getMessage().contains("目标为公式，默认不覆盖"));
        assertEquals(0, Files.size(protectedOut));

        SprigException wrongOld = assertThrows(SprigException.class,
                () -> setCell(basic, protectedOut, "sheet:数据!B6", "300", "=SUM(B2:B4)", Map.of("valueType", "formula")));
        assertTrue(wrongOld.getMessage().contains("旧值不匹配"), wrongOld.getMessage());
        assertTrue(wrongOld.getMessage().contains("当前公式为 =SUM(B2:B5)"), wrongOld.getMessage());
        assertEquals(0, Files.size(protectedOut));

        Path rewrittenOut = emptyFile();
        DocumentMutationDraft draft = setCell(basic, rewrittenOut, "sheet:数据!B6", oldFormula, "=SUM(B2:B4)",
                Map.of("valueType", "formula"));
        assertEquals("数据!B6 从 =SUM(B2:B5) 改到 =SUM(B2:B4)，其余单元格不变", draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(line -> line.contains("未计算公式") && line.contains("没有缓存结果")));
        assertInvariant(draft, "目标 数据!B6 的公式与预期一致（=SUM(B2:B4)），旧缓存已清除");
        assertInvariant(draft, "其余 47 个非目标单元格的显示值与公式均未变");
        try (XSSFWorkbook wb = new XSSFWorkbook(rewrittenOut.toFile())) {
            XSSFCell cell = (XSSFCell) wb.getSheet("数据").getRow(5).getCell(1);
            assertEquals(CellType.FORMULA, cell.getCellType());
            assertEquals("SUM(B2:B4)", cell.getCellFormula());
            assertFalse(cell.getCTCell().isSetV(), "新公式必须清除旧缓存，避免读取到过期的 300");
            assertFalse(cell.getCTCell().isSetT());
            // 非目标公式的缓存必须原封不动
            XSSFCell other = (XSSFCell) wb.getSheet("数据").getRow(5).getCell(2);
            assertEquals("B6/4", other.getCellFormula());
            assertEquals(75.0, Double.parseDouble(other.getCTCell().getV()));
            XSSFCell otherString = (XSSFCell) wb.getSheet("数据").getRow(5).getCell(3);
            assertEquals("A2&\"同学\"", otherString.getCellFormula());
            assertEquals("张三同学", otherString.getCTCell().getV());
            XSSFCell otherError = (XSSFCell) wb.getSheet("数据").getRow(5).getCell(5);
            assertEquals("1/0", otherError.getCellFormula());
            assertEquals("#DIV/0!", otherError.getCTCell().getV());
        }
        DocumentReadResult read = ADAPTER.read(rewrittenOut, XLSX, DocumentReadRequest.range("sheet:数据!A6:G6", 3000));
        String row = read.fragments().get(0).body();
        assertTrue(row.contains("B6: （无缓存） [公式 =SUM(B2:B4)，无缓存结果，可能失效]"), row);
        assertTrue(row.contains("C6: 75 [公式 =B6/4，缓存结果来自上次保存，可能失效]"), row);
        assertTrue(row.contains("D6: 张三同学 [公式 =A2&\"同学\"，缓存结果来自上次保存，可能失效；缓存结果类型：文本]"), row);
        assertTrue(row.contains("F6: #DIV/0! [公式 =1/0，缓存结果来自上次保存，可能失效；缓存结果类型：错误值]"), row);
        assertTrue(read.missing().stream().anyMatch(line -> line.contains("1 个公式单元格没有缓存结果")));

        // 期望旧值可不带前导 =；新公式同样接受不带 = 的写法
        Path noEqualsOut = emptyFile();
        setCell(basic, noEqualsOut, "sheet:数据!B6", "SUM(B2:B5)", "MAX(B2:B5)", Map.of("valueType", "formula"));
        try (XSSFWorkbook wb = new XSSFWorkbook(noEqualsOut.toFile())) {
            assertEquals("MAX(B2:B5)", wb.getSheet("数据").getRow(5).getCell(1).getCellFormula());
        }

        // 普通单元格可改为公式：旧值按显示值比较，新公式清空缓存
        Path toFormulaOut = emptyFile();
        DocumentMutationDraft toFormula = setCell(basic, toFormulaOut, "sheet:数据!C2", "三好学生", "=A2&\"同学\"",
                Map.of("valueType", "formula"));
        assertEquals("数据!C2 从 三好学生 改到 =A2&\"同学\"，其余单元格不变", toFormula.summary());
        assertInvariant(toFormula, "目标 数据!C2 的公式与预期一致");
        try (XSSFWorkbook wb = new XSSFWorkbook(toFormulaOut.toFile())) {
            XSSFCell cell = (XSSFCell) wb.getSheet("数据").getRow(1).getCell(2);
            assertEquals(CellType.FORMULA, cell.getCellType());
            assertEquals("A2&\"同学\"", cell.getCellFormula());
            assertFalse(cell.getCTCell().isSetV());
        }
        DocumentReadResult readToFormula = ADAPTER.read(toFormulaOut, XLSX, DocumentReadRequest.range("sheet:数据!C2", 500));
        assertEquals("C2: （无缓存） [公式 =A2&\"同学\"，无缓存结果，可能失效]", readToFormula.fragments().get(0).body());
    }

    @Test
    void setCellRejectsMismatchBadInputsAndActiveContent() throws Exception {
        Path out = emptyFile();
        SprigException mismatch = assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:数据!B9", "99", "21", Map.of("valueType", "number")));
        assertEquals("旧值不匹配：目标 数据!B9 当前显示值为「12」，expectedOldValue 为「99」；未做任何修改", mismatch.getMessage());
        assertEquals(0, Files.size(out));

        SprigException emptyOld = assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:数据!B9", "", "21", Map.of("valueType", "number")));
        assertTrue(emptyOld.getMessage().contains("旧值不匹配"));

        DocumentMutationRequest missingOld = new DocumentMutationRequest("", "set_cell", "", "sheet:数据!B9", null, "21",
                Map.of(), List.of(), List.of(), List.of(), "", null, false);
        assertTrue(assertThrows(SprigException.class, () -> ADAPTER.mutate(basic, out, XLSX, missingOld, List.of()))
                .getMessage().contains("expectedOldValue"));
        DocumentMutationRequest missingNew = new DocumentMutationRequest("", "set_cell", "", "sheet:数据!B9", "12", null,
                Map.of(), List.of(), List.of(), List.of(), "", null, false);
        assertTrue(assertThrows(SprigException.class, () -> ADAPTER.mutate(basic, out, XLSX, missingNew, List.of()))
                .getMessage().contains("newValue"));
        assertEquals(0, Files.size(out));

        assertTrue(assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:数据!B9", "12", "21", Map.of("valueType", "date")))
                .getMessage().contains("不支持的 valueType"));
        for (String bad : List.of("abc", "1,000", "", "NaN", "0x10", "1.2.3")) {
            SprigException error = assertThrows(SprigException.class,
                    () -> setCell(basic, out, "sheet:数据!B9", "12", bad, Map.of("valueType", "number")));
            assertTrue(error.getMessage().contains("严格数字"), "输入 " + bad + " 应被拒绝: " + error.getMessage());
        }
        for (String bad : List.of("1", "yes", "", "TRUE ")) {
            if (bad.equals("TRUE ")) {
                continue; // 前后空白允许，见下方成功用例
            }
            SprigException error = assertThrows(SprigException.class,
                    () -> setCell(basic, out, "sheet:数据!E2", "TRUE", bad, Map.of("valueType", "boolean")));
            assertTrue(error.getMessage().contains("true 或 false"), "输入 " + bad + " 应被拒绝: " + error.getMessage());
        }
        assertTrue(assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:数据!C2", "三好学生", "=", Map.of("valueType", "formula")))
                .getMessage().contains("公式不能为空"));
        assertTrue(assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:数据!A1:B2", "姓名", "x", Map.of()))
                .getMessage().contains("单个单元格"));
        assertTrue(assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:数据", "姓名", "x", Map.of()))
                .getMessage().contains("需精确到单个单元格"));
        assertTrue(assertThrows(SprigException.class,
                () -> setCell(basic, out, "sheet:不存在!A1", "x", "y", Map.of()))
                .getMessage().contains("工作表不存在"));
        assertEquals(0, Files.size(out), "所有被拒绝的 set_cell 都不得写出内容");

        // boolean 允许前后空白与大小写
        Path boolOut = emptyFile();
        setCell(basic, boolOut, "sheet:数据!E2", "TRUE", " TRUE ", Map.of("valueType", "boolean"));
        try (XSSFWorkbook wb = new XSSFWorkbook(boolOut.toFile())) {
            assertTrue(wb.getSheet("数据").getRow(1).getCell(4).getBooleanCellValue());
        }

        SprigException activeError = assertThrows(SprigException.class,
                () -> setCell(active, out, "sheet:含图!B2", "待改", "已改", Map.of()));
        assertTrue(activeError.getMessage().contains("活动内容") || activeError.getMessage().contains("宏"),
                activeError.getMessage());
        assertTrue(activeError.getMessage().contains("禁止写入"));
        assertEquals(0, Files.size(out));
    }

    @Test
    void setCellPreservesMediaRelationsExternalLinksAndNonTargetFormulas() throws Exception {
        Path out = emptyFile();
        DocumentMutationDraft draft = setCell(media, out, "sheet:含图!B2", "待改", "已改", Map.of());
        assertEquals("含图!B2 从 待改 改到 已改，其余单元格不变", draft.summary());
        assertInvariant(draft, "其余 5 个非目标单元格的显示值与公式均未变");
        assertInvariant(draft, "ZIP 媒体条目 1 个内容未变");
        assertInvariant(draft, "ZIP 关系条目 4 个名称未变");
        assertInvariant(draft, "外部链接数量未变（1 个）");
        assertInvariant(draft, "合并区未变（1 处）");
        assertInvariant(draft, "工作表数量与名称未变（2 张：含图、其他）");
        assertTrue(draft.warnings().stream().anyMatch(line -> line.contains("未访问或更新外部链接（1 个）")),
                "必须提示外部链接未访问: " + draft.warnings());

        try (XSSFWorkbook before = new XSSFWorkbook(media.toFile());
             XSSFWorkbook after = new XSSFWorkbook(out.toFile())) {
            byte[] beforeImage = XlsxFixtures.readZipEntry(media, "xl/media/image1.png");
            byte[] afterImage = XlsxFixtures.readZipEntry(out, "xl/media/image1.png");
            assertArrayEquals(beforeImage, afterImage, "媒体图片字节必须保持不变");
            assertEquals("原值!", after.getSheet("含图").getRow(0).getCell(1).getStringCellValue());
            assertEquals("A1&\"!\"", after.getSheet("含图").getRow(0).getCell(1).getCellFormula());
            assertEquals("1+2", after.getSheet("其他").getRow(0).getCell(0).getCellFormula());
            assertEquals(3.0, after.getSheet("其他").getRow(0).getCell(0).getNumericCellValue());
            assertEquals(1, after.getSheet("含图").getMergedRegions().size());
            assertEquals(before.getSheet("含图").getMergedRegions(), after.getSheet("含图").getMergedRegions());
            assertEquals("https://example.com/a", after.getSheet("含图").getRow(0).getCell(0).getHyperlink().getAddress());
            assertEquals(CellType.STRING, after.getSheet("含图").getRow(1).getCell(1).getCellType());
            assertEquals("已改", after.getSheet("含图").getRow(1).getCell(1).getStringCellValue());
        }
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:含图!A1:B2", 2000));
        String body = read.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(body.contains("B2: 已改 [文本]"));
        assertTrue(body.contains("B1: 原值! [公式 =A1&\"!\"，缓存结果来自上次保存，可能失效；缓存结果类型：文本]"), body);
    }

    // ---------------------------------------------------------------- append_row

    @Test
    void appendRowAutoAppendsAfterLastNonEmptyRowWithoutCachingNewFormula() throws Exception {
        Path out = emptyFile();
        DocumentMutationDraft draft = appendRow(basic, out, "sheet:数据", Map.of(),
                List.of("周七", "=SUM(B2:B5)", "备注,带逗号"));
        assertEquals("数据 追加第 10 行：A10=周七、B10=[公式 =SUM(B2:B5)]、C10=备注,带逗号，其余行不变", draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(line -> line.contains("未计算公式") && line.contains("新公式")
                && line.contains("没有缓存结果")));
        assertInvariant(draft, "追加位置为原最后一个非空行之后（第 10 行）");
        assertInvariant(draft, "数据!A10:C10 的 3 个非空单元格值与公式与输入一致");
        assertInvariant(draft, "其余 48 个原有单元格的显示值与公式均未变");
        assertInvariant(draft, "工作表数量与名称未变（4 张");
        assertInvariant(draft, "合并区未变（2 处）");
        try (XSSFWorkbook wb = new XSSFWorkbook(out.toFile())) {
            XSSFSheet sheet = wb.getSheet("数据");
            Row row = sheet.getRow(9);
            assertNotNull(row);
            assertEquals(CellType.STRING, row.getCell(0).getCellType());
            assertEquals("周七", row.getCell(0).getStringCellValue());
            XSSFCell formula = (XSSFCell) row.getCell(1);
            assertEquals(CellType.FORMULA, formula.getCellType());
            assertEquals("SUM(B2:B5)", formula.getCellFormula());
            assertFalse(formula.getCTCell().isSetV(), "追加的新公式不得带缓存值");
            assertEquals("备注,带逗号", row.getCell(2).getStringCellValue());
            // 原有末行与既有公式缓存保持原样
            assertEquals("缺勤", sheet.getRow(8).getCell(0).getStringCellValue());
            XSSFCell existing = (XSSFCell) sheet.getRow(5).getCell(1);
            assertEquals("SUM(B2:B5)", existing.getCellFormula());
            assertEquals(300.0, Double.parseDouble(existing.getCTCell().getV()));
            assertNull(sheet.getRow(10), "不应在追加行之后产生多余行");
        }
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:数据!A10:C10", 1000));
        String body = read.fragments().get(0).body();
        assertTrue(body.contains("A10: 周七 [文本]"), body);
        assertTrue(body.contains("B10: （无缓存） [公式 =SUM(B2:B5)，无缓存结果，可能失效]"), body);
        assertTrue(body.contains("C10: 备注,带逗号 [文本]"), body);
        assertTrue(read.missing().stream().anyMatch(line -> line.contains("1 个公式单元格没有缓存结果")));
    }

    @Test
    void appendRowSupportsExplicitTextFormulaNumberAndBooleanAndSkipsEmptyText() throws Exception {
        Path textOut = emptyFile();
        DocumentMutationDraft textDraft = appendRow(basic, textOut, "sheet:数据", Map.of("valueType", "text"),
                List.of("=1+1", "002", ""));
        assertEquals("数据 追加第 10 行：A10=「=1+1」、B10=002、C10=（空），其余行不变", textDraft.summary());
        assertInvariant(textDraft, "数据!A10:C10 的 2 个非空单元格值与公式与输入一致");
        try (XSSFWorkbook wb = new XSSFWorkbook(textOut.toFile())) {
            Row row = wb.getSheet("数据").getRow(9);
            assertEquals(CellType.STRING, row.getCell(0).getCellType());
            assertEquals("=1+1", row.getCell(0).getStringCellValue());
            assertEquals(CellType.STRING, row.getCell(1).getCellType());
            assertEquals("002", row.getCell(1).getStringCellValue());
            Cell skipped = row.getCell(2);
            assertTrue(skipped == null || skipped.getCellType() == CellType.BLANK, "空文本不写入单元格");
        }
        DocumentReadResult readText = ADAPTER.read(textOut, XLSX, DocumentReadRequest.range("sheet:数据!A10:C10", 1000));
        assertEquals("A10: =1+1 [文本] | B10: 002 [文本]", readText.fragments().get(0).body());
        assertTrue(textDraft.warnings().stream().anyMatch(line -> line.contains("未重新计算公式") && line.contains("其它公式")),
                "未新增公式但工作簿已有公式时应提示缓存可能失效");

        Path numberOut = emptyFile();
        DocumentMutationDraft numberDraft = appendRow(basic, numberOut, "sheet:数据", Map.of("valueType", "number"),
                List.of("1", "2.5"));
        assertEquals("数据 追加第 10 行：A10=1、B10=2.5，其余行不变", numberDraft.summary());
        try (XSSFWorkbook wb = new XSSFWorkbook(numberOut.toFile())) {
            Row row = wb.getSheet("数据").getRow(9);
            assertEquals(CellType.NUMERIC, row.getCell(0).getCellType());
            assertEquals(1.0, row.getCell(0).getNumericCellValue());
            assertEquals(2.5, row.getCell(1).getNumericCellValue());
        }

        Path boolOut = emptyFile();
        DocumentMutationDraft boolDraft = appendRow(basic, boolOut, "sheet:数据", Map.of("valueType", "boolean"),
                List.of("true", "FALSE"));
        assertEquals("数据 追加第 10 行：A10=true、B10=false，其余行不变", boolDraft.summary());
        try (XSSFWorkbook wb = new XSSFWorkbook(boolOut.toFile())) {
            Row row = wb.getSheet("数据").getRow(9);
            assertTrue(row.getCell(0).getBooleanCellValue());
            assertFalse(row.getCell(1).getBooleanCellValue());
        }

        Path formulaOut = emptyFile();
        DocumentMutationDraft formulaDraft = appendRow(basic, formulaOut, "sheet:数据", Map.of("valueType", "formula"),
                List.of("=MAX(B2:B5)", "SUM(B2:B4)"));
        assertEquals("数据 追加第 10 行：A10=[公式 =MAX(B2:B5)]、B10=[公式 =SUM(B2:B4)]，其余行不变", formulaDraft.summary());
        assertTrue(formulaDraft.warnings().stream().anyMatch(line -> line.contains("未计算公式") && line.contains("没有缓存结果")));
        try (XSSFWorkbook wb = new XSSFWorkbook(formulaOut.toFile())) {
            XSSFCell a = (XSSFCell) wb.getSheet("数据").getRow(9).getCell(0);
            assertEquals("MAX(B2:B5)", a.getCellFormula());
            assertFalse(a.getCTCell().isSetV());
            assertEquals("SUM(B2:B4)", wb.getSheet("数据").getRow(9).getCell(1).getCellFormula());
        }
        DocumentReadResult readFormula = ADAPTER.read(formulaOut, XLSX, DocumentReadRequest.range("sheet:数据!A10:B10", 1000));
        assertTrue(readFormula.fragments().get(0).body().contains("A10: （无缓存） [公式 =MAX(B2:B5)，无缓存结果，可能失效]"));
    }

    @Test
    void appendRowReusesBlankTrailingRowAfterLastNonEmptyRow() throws Exception {
        Path out = emptyFile();
        DocumentMutationDraft draft = appendRow(blankTrailing, out, "sheet:数据", Map.of(), List.of("追加", "=B2+1"));
        assertEquals("数据 追加第 5 行：A5=追加、B5=[公式 =B2+1]，其余行不变", draft.summary());
        assertInvariant(draft, "追加位置为原最后一个非空行之后（第 5 行）");
        assertInvariant(draft, "其余 6 个原有单元格的显示值与公式均未变");
        try (XSSFWorkbook wb = new XSSFWorkbook(out.toFile())) {
            XSSFSheet sheet = wb.getSheet("数据");
            Row target = sheet.getRow(4);
            assertNotNull(target);
            assertEquals("追加", target.getCell(0).getStringCellValue());
            assertEquals("B2+1", target.getCell(1).getCellFormula());
            assertFalse(((XSSFCell) target.getCell(1)).getCTCell().isSetV());
            // 更早的空白样式行（Excel 3）保持空白，不被写入
            Row earlierBlank = sheet.getRow(2);
            for (Cell cell : earlierBlank) {
                assertEquals(CellType.BLANK, cell.getCellType(), "第 3 行原空白样式单元格不得被覆盖");
            }
            assertEquals("第三行", sheet.getRow(3).getCell(0).getStringCellValue());
            XSSFCell originalFormula = (XSSFCell) sheet.getRow(1).getCell(1);
            assertEquals("1+1", originalFormula.getCellFormula());
            assertEquals(2.0, Double.parseDouble(originalFormula.getCTCell().getV()));
            assertNull(sheet.getRow(5), "不应在空白行之后再追加一行");
        }
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:数据!A1:B5", 2000));
        String body = read.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(body.contains("A5: 追加 [文本]"), body);
        assertTrue(body.contains("A4: 第三行 [文本] | B4: 3 [数字]"), body);
        assertFalse(body.contains("A3:"), "原空白行不应被渲染");
    }

    @Test
    void appendRowRejectsBadLocationTypesAndInvalidValues() throws Exception {
        Path out = emptyFile();
        assertTrue(assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据!A1:B2", Map.of(), List.of("x")))
                .getMessage().contains("只需工作表名"));
        assertTrue(assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:不存在", Map.of(), List.of("x")))
                .getMessage().contains("工作表不存在"));
        assertTrue(assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据", Map.of(), List.of()))
                .getMessage().contains("rowValues"));
        assertTrue(assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据", Map.of("valueType", "auto"), null))
                .getMessage().contains("rowValues"));
        assertTrue(assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据", Map.of("valueType", "date"), List.of("x")))
                .getMessage().contains("不支持的 valueType"));
        SprigException badNumber = assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据", Map.of("valueType", "number"), List.of("1", "abc")));
        assertTrue(badNumber.getMessage().contains("第 2 列（B）"), badNumber.getMessage());
        assertTrue(badNumber.getMessage().contains("严格数字"), badNumber.getMessage());
        SprigException badBool = assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据", Map.of("valueType", "boolean"), List.of("1")));
        assertTrue(badBool.getMessage().contains("第 1 列（A）"), badBool.getMessage());
        SprigException emptyFormula = assertThrows(SprigException.class,
                () -> appendRow(basic, out, "sheet:数据", Map.of("valueType", "formula"), List.of("=")));
        assertTrue(emptyFormula.getMessage().contains("公式不能为空"), emptyFormula.getMessage());
        assertEquals(0, Files.size(out), "append_row 校验失败时不得写出内容");

        SprigException activeError = assertThrows(SprigException.class,
                () -> appendRow(active, out, "sheet:含图", Map.of(), List.of("x")));
        assertTrue(activeError.getMessage().contains("禁止写入"), activeError.getMessage());
        assertEquals(0, Files.size(out));
    }

    @Test
    void appendRowPreservesMediaRelationsAndExternalLinks() throws Exception {
        Path out = emptyFile();
        DocumentMutationDraft draft = appendRow(media, out, "sheet:含图", Map.of(), List.of("追加", "=A2+1"));
        assertInvariant(draft, "追加位置为原最后一个非空行之后（第 3 行）");
        assertInvariant(draft, "其余 6 个原有单元格的显示值与公式均未变");
        assertInvariant(draft, "ZIP 媒体条目 1 个内容未变");
        assertInvariant(draft, "ZIP 关系条目 4 个名称未变");
        assertInvariant(draft, "外部链接数量未变（1 个）");
        try (XSSFWorkbook wb = new XSSFWorkbook(out.toFile())) {
            Row row = wb.getSheet("含图").getRow(2);
            assertNotNull(row);
            assertEquals("追加", row.getCell(0).getStringCellValue());
            XSSFCell formula = (XSSFCell) row.getCell(1);
            assertEquals("A2+1", formula.getCellFormula());
            assertFalse(formula.getCTCell().isSetV());
            assertEquals("原值!", wb.getSheet("含图").getRow(0).getCell(1).getStringCellValue());
            assertEquals("1+2", wb.getSheet("其他").getRow(0).getCell(0).getCellFormula());
            assertEquals("https://example.com/a", wb.getSheet("含图").getRow(0).getCell(0).getHyperlink().getAddress());
            assertArrayEquals(XlsxFixtures.readZipEntry(media, "xl/media/image1.png"),
                    XlsxFixtures.readZipEntry(out, "xl/media/image1.png"));
        }
    }

    // ---------------------------------------------------------------- create

    @Test
    void createFromJsonWritesTypedCellsSheetsAndVerifiesReopen() throws Exception {
        Path out = emptyFile();
        String json = "{\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"姓名\",\"成绩\"],[\"张三\",90],[\"李四\",80.5],[\"王五\",true]]},"
                + "{\"name\":\"空表\",\"rows\":[]},{\"name\":\"汇总\",\"rows\":[[\"合计\",170]]}]}";
        DocumentMutationDraft draft = create(out, json, Map.of());
        assertEquals("新建 XLSX：工作表 数据（4 行 × 2 列）、空表（0 行 × 0 列）、汇总（1 行 × 2 列），共 3 张", draft.summary());
        assertTrue(draft.warnings().isEmpty());
        assertInvariant(draft, "工作表 3 张（数据、空表、汇总）名称与顺序一致");
        assertInvariant(draft, "全部 10 个非空单元格的值与类型与输入一致，且无多余单元格");
        assertInvariant(draft, "无宏/ActiveX/嵌入活动内容（活动内容 0 项");
        try (XSSFWorkbook wb = new XSSFWorkbook(out.toFile())) {
            assertEquals(List.of("数据", "空表", "汇总"), List.of(wb.getSheetName(0), wb.getSheetName(1), wb.getSheetName(2)));
            XSSFSheet data = wb.getSheet("数据");
            assertEquals(CellType.STRING, data.getRow(0).getCell(0).getCellType());
            assertEquals("姓名", data.getRow(0).getCell(0).getStringCellValue());
            assertEquals(CellType.NUMERIC, data.getRow(1).getCell(1).getCellType());
            assertEquals(90.0, data.getRow(1).getCell(1).getNumericCellValue());
            assertEquals(80.5, data.getRow(2).getCell(1).getNumericCellValue());
            assertEquals(CellType.BOOLEAN, data.getRow(3).getCell(1).getCellType());
            assertTrue(data.getRow(3).getCell(1).getBooleanCellValue());
            assertFalse(wb.getFontAt(data.getRow(0).getCell(0).getCellStyle().getFontIndex()).getBold(),
                    "首行只是普通数据，不自动套用表头样式");
            assertNull(wb.getSheet("空表").getRow(0));
        }
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:数据!A1:B4", 2000));
        String body = read.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(body.contains("A1: 姓名 [文本] | B1: 成绩 [文本]"));
        assertTrue(body.contains("A2: 张三 [文本] | B2: 90 [数字]"));
        assertTrue(body.contains("B3: 80.5 [数字]"));
        assertTrue(body.contains("A4: 王五 [文本] | B4: TRUE [布尔]"));
        DocumentReadResult overview = ADAPTER.read(out, XLSX, DocumentReadRequest.overview(2000));
        assertTrue(overview.fragments().get(0).body().contains("空表  空工作表（0 行）"));
        assertEquals("sheet:数据!A1:B4", ADAPTER.inspect(out, XLSX).defaultLocation());
    }

    @Test
    void createFromValuesSheetsAndSpecialSheetNames() throws Exception {
        Path out = emptyFile();
        String json = "{\"sheets\":[{\"name\":\"表一\",\"rows\":[[\"a\",1,true,null,\"\"]]}]}";
        DocumentMutationDraft draft = create(out, null, Map.of("sheets", json));
        assertEquals("新建 XLSX：工作表 表一（1 行 × 3 列），共 1 张", draft.summary());
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:表一!A1:E1", 1000));
        assertEquals("A1: a [文本] | B1: 1 [数字] | C1: TRUE [布尔]", read.fragments().get(0).body());

        Path specialOut = emptyFile();
        String special = "{\"sheets\":[{\"name\":\"销售!数据 2024\",\"rows\":[[\"带\\\"引号\\\"\",\"换\\n行\",-3.5,1e3]]}]}";
        DocumentMutationDraft specialDraft = create(specialOut, special, Map.of());
        assertEquals("新建 XLSX：工作表 销售!数据 2024（1 行 × 4 列），共 1 张", specialDraft.summary());
        DocumentInspection inspection = ADAPTER.inspect(specialOut, XLSX);
        assertEquals("sheet:销售!数据 2024!A1:D1", inspection.defaultLocation());
        DocumentReadResult specialRead = ADAPTER.read(specialOut, XLSX,
                DocumentReadRequest.range("sheet:销售!数据 2024!A1:D1", 1000));
        String body = specialRead.fragments().get(0).body();
        assertTrue(body.contains("A1: 带\"引号\" [文本]"), body);
        assertTrue(body.contains("B1: 换\\n行 [文本]"), body);
        assertTrue(body.contains("C1: -3.5 [数字]"), body);
        assertTrue(body.contains("D1: 1000 [数字]"), body);

        Path positionalOut = emptyFile();
        DocumentMutationDraft positional = create(positionalOut,
                "{\"sheets\":[{\"name\":\"定位\",\"rows\":[[\"a\"],[],[\"b\"]]}]}", Map.of());
        assertEquals("新建 XLSX：工作表 定位（2 行 × 1 列），共 1 张", positional.summary());
        try (XSSFWorkbook wb = new XSSFWorkbook(positionalOut.toFile())) {
            assertEquals("a", wb.getSheet("定位").getRow(0).getCell(0).getStringCellValue());
            assertNull(wb.getSheet("定位").getRow(1));
            assertEquals("b", wb.getSheet("定位").getRow(2).getCell(0).getStringCellValue());
        }

        Path emptySheetOut = emptyFile();
        DocumentMutationDraft emptySheet = create(emptySheetOut, "{\"sheets\":[{\"name\":\"空\",\"rows\":[]}]}", Map.of());
        assertEquals("新建 XLSX：工作表 空（0 行 × 0 列），共 1 张", emptySheet.summary());
        assertTrue(ADAPTER.inspect(emptySheetOut, XLSX).defaultLocation().equals("sheet:空!A1"));
    }

    @Test
    void createFromTsvAndCsvTreatsAllFieldsAsTextWithoutHeaderStyle() throws Exception {
        Path tsvOut = emptyFile();
        DocumentMutationDraft tsvDraft = create(tsvOut, "姓名\t成绩\n张三\t90\n00123\t=not-formula", Map.of());
        assertEquals("新建 XLSX：工作表 Sheet1（3 行 × 2 列），共 1 张", tsvDraft.summary());
        assertTrue(tsvDraft.warnings().stream().anyMatch(line -> line.contains("TSV/CSV") && line.contains("不自动设置表头样式")));
        assertInvariant(tsvDraft, "工作表 1 张（Sheet1）名称与顺序一致");
        assertInvariant(tsvDraft, "全部 6 个非空单元格的值与类型与输入一致");
        try (XSSFWorkbook wb = new XSSFWorkbook(tsvOut.toFile())) {
            XSSFSheet sheet = wb.getSheet("Sheet1");
            for (Row row : sheet) {
                for (Cell cell : row) {
                    assertEquals(CellType.STRING, cell.getCellType(), "TSV 字段一律按文本写入");
                }
            }
            assertEquals("00123", sheet.getRow(2).getCell(0).getStringCellValue());
            assertEquals("=not-formula", sheet.getRow(2).getCell(1).getStringCellValue());
            assertFalse(sheet.getRow(2).getCell(1).getCellType() == CellType.FORMULA);
            assertFalse(wb.getFontAt(sheet.getRow(0).getCell(0).getCellStyle().getFontIndex()).getBold());
        }
        DocumentReadResult tsvRead = ADAPTER.read(tsvOut, XLSX, DocumentReadRequest.range("sheet:Sheet1!A1:B3", 1000));
        String tsvBody = tsvRead.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(tsvBody.contains("A1: 姓名 [文本] | B1: 成绩 [文本]"));
        assertTrue(tsvBody.contains("A2: 张三 [文本] | B2: 90 [文本]"));
        assertTrue(tsvBody.contains("A3: 00123 [文本] | B3: =not-formula [文本]"));

        Path csvOut = emptyFile();
        DocumentMutationDraft csvDraft = create(csvOut, "姓名,成绩\n\"张,三\",90\n\"带\"\"引号\"\"\",80", Map.of());
        assertEquals("新建 XLSX：工作表 Sheet1（3 行 × 2 列），共 1 张", csvDraft.summary());
        DocumentReadResult csvRead = ADAPTER.read(csvOut, XLSX, DocumentReadRequest.range("sheet:Sheet1!A1:B3", 1000));
        String csvBody = csvRead.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(csvBody.contains("A2: 张,三 [文本] | B2: 90 [文本]"), csvBody);
        assertTrue(csvBody.contains("A3: 带\"引号\" [文本] | B3: 80 [文本]"), csvBody);

        Path bomOut = emptyFile();
        DocumentMutationDraft bomDraft = create(bomOut, "\uFEFFa,b\r\n1,2\r\n", Map.of());
        assertEquals("新建 XLSX：工作表 Sheet1（2 行 × 2 列），共 1 张", bomDraft.summary());
        DocumentReadResult bomRead = ADAPTER.read(bomOut, XLSX, DocumentReadRequest.range("sheet:Sheet1!A1:B2", 1000));
        assertTrue(bomRead.fragments().get(0).body().contains("A1: a [文本] | B1: b [文本]"));

        Path multilineOut = emptyFile();
        create(multilineOut, "a,b\n\"line1\nline2\",2", Map.of());
        try (XSSFWorkbook wb = new XSSFWorkbook(multilineOut.toFile())) {
            assertEquals("line1\nline2", wb.getSheet("Sheet1").getRow(1).getCell(0).getStringCellValue());
        }
        DocumentReadResult multilineRead = ADAPTER.read(multilineOut, XLSX, DocumentReadRequest.range("sheet:Sheet1!A1:B2", 1000));
        String multilineBody = multilineRead.fragments().stream().map(f -> f.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(multilineBody.contains("A2: line1\\nline2 [文本]"), multilineBody);
    }

    @Test
    void createRejectsInvalidPayloadsWithoutWritingOutput() throws Exception {
        List<String> badJson = new ArrayList<>(List.of(
                "{\"sheets\":",
                "{\"a\":1}",
                "{\"sheets\":[]}",
                "{\"sheets\":[{\"rows\":[[]]}]}",
                "{\"sheets\":[{\"name\":\"a/b\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"a:b\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"a?b\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"a*b\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"a[b\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"'引号'\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"" + "长".repeat(32) + "\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"A\",\"rows\":[]},{\"name\":\"a\",\"rows\":[]}]}",
                "{\"sheets\":[{\"name\":\"A\",\"rows\":{}}]}",
                "{\"sheets\":[{\"name\":\"A\",\"rows\":[1]}]}",
                "{\"sheets\":[{\"name\":\"A\",\"rows\":[[{}]]}]}",
                "{\"sheets\":[{\"name\":\"A\",\"rows\":[[[1]]]}]}",
                "{\"sheets\":[{\"name\":\"A\",\"rows\":[[1]]}]} trailing"));
        for (String json : badJson) {
            Path out = emptyFile();
            SprigException error = assertThrows(SprigException.class, () -> create(out, json, Map.of()),
                    "应拒绝非法 JSON: " + json);
            assertNotNull(error.getMessage());
            assertEquals(0, Files.size(out), "失败的 create 不得写出内容: " + json);
        }
        Path out = emptyFile();
        assertTrue(assertThrows(SprigException.class, () -> create(out, "   ", Map.of()))
                .getMessage().contains("需要提供 sheets 数据"));
        assertTrue(assertThrows(SprigException.class, () -> create(out, null, Map.of()))
                .getMessage().contains("需要提供 sheets 数据"));
        assertTrue(assertThrows(SprigException.class, () -> create(out, null, Map.of("sheets", "not-json")))
                .getMessage().contains("values.sheets 需为 JSON"));
        assertEquals(0, Files.size(out));

        Path tsvOut = emptyFile();
        assertTrue(assertThrows(SprigException.class, () -> create(tsvOut, "a,\"b", Map.of()))
                .getMessage().contains("引号未闭合"));
        assertTrue(assertThrows(SprigException.class, () -> create(tsvOut, ",,,", Map.of()))
                .getMessage().contains("内容为空"));
        assertEquals(0, Files.size(tsvOut));

        SprigException longName = assertThrows(SprigException.class,
                () -> create(emptyFile(), "{\"sheets\":[{\"name\":\"" + "长".repeat(32) + "\",\"rows\":[]}]}", Map.of()));
        assertTrue(longName.getMessage().contains("超过 31"), longName.getMessage());
        SprigException duplicate = assertThrows(SprigException.class,
                () -> create(emptyFile(), "{\"sheets\":[{\"name\":\"A\",\"rows\":[]},{\"name\":\"a\",\"rows\":[]}]}", Map.of()));
        assertTrue(duplicate.getMessage().contains("重复"), duplicate.getMessage());
        SprigException badCell = assertThrows(SprigException.class,
                () -> create(emptyFile(), "{\"sheets\":[{\"name\":\"A\",\"rows\":[[{}]]}]}", Map.of()));
        assertTrue(badCell.getMessage().contains("值类型不支持"), badCell.getMessage());
    }

    @Test
    void createRejectsInputBeyondBudget() throws Exception {
        StringBuilder json = new StringBuilder("{\"sheets\":[{\"name\":\"大表\",\"rows\":[");
        int rows = 20_001;
        for (int i = 0; i < rows; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("[1]");
        }
        json.append("]}]}");
        Path out = emptyFile();
        SprigException error = assertThrows(SprigException.class, () -> create(out, json.toString(), Map.of()));
        assertTrue(error.getMessage().contains("大表超出单次安全修改预算，请缩小目标或先拆分"), error.getMessage());
        assertTrue(error.getMessage().contains("20001"), error.getMessage());
        assertEquals(0, Files.size(out));

        StringBuilder tsv = new StringBuilder();
        for (int r = 0; r < 500; r++) {
            for (int c = 0; c < 401; c++) {
                if (c > 0) {
                    tsv.append('\t');
                }
                tsv.append('1');
            }
            tsv.append('\n');
        }
        SprigException cellError = assertThrows(SprigException.class, () -> create(emptyFile(), tsv.toString(), Map.of()));
        assertTrue(cellError.getMessage().contains("大表超出单次安全修改预算，请缩小目标或先拆分"), cellError.getMessage());
        assertTrue(cellError.getMessage().contains("200500"), cellError.getMessage());
    }

    // ---------------------------------------------------------------- budget gate and operation edges

    @Test
    void oversizedTablesAreRejectedBeforeDomLoadAndOutputStaysEmpty() throws Exception {
        byte[] sourceHash = sha256(oversizedRows);
        Path out = emptyFile();
        long started = System.nanoTime();
        SprigException rowError = assertThrows(SprigException.class,
                () -> setCell(oversizedRows, out, "sheet:大表!A1", "1", "2", Map.of("valueType", "number")));
        long rowMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(rowError.getMessage().contains("大表超出单次安全修改预算，请缩小目标或先拆分"), rowError.getMessage());
        assertTrue(rowError.getMessage().contains("20500"), rowError.getMessage());
        assertTrue(rowError.getMessage().contains("20000"), rowError.getMessage());
        assertTrue(rowMs < 4_000, "超预算行数拒绝耗时 " + rowMs + "ms，疑似先加载 DOM");
        assertEquals(0, Files.size(out));
        assertArrayEquals(sourceHash, sha256(oversizedRows), "被拒绝时源文件必须原封不动");

        Path out2 = emptyFile();
        started = System.nanoTime();
        SprigException cellError = assertThrows(SprigException.class,
                () -> appendRow(oversizedCells, out2, "sheet:大表", Map.of(), List.of("x")));
        long cellMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(cellError.getMessage().contains("大表超出单次安全修改预算，请缩小目标或先拆分"), cellError.getMessage());
        assertTrue(cellError.getMessage().contains("200500"), cellError.getMessage());
        assertTrue(cellError.getMessage().contains("200000"), cellError.getMessage());
        assertTrue(cellMs < 4_000, "超预算单元格拒绝耗时 " + cellMs + "ms，疑似先加载 DOM");
        assertEquals(0, Files.size(out2));
    }

    @Test
    void mutateDispatchesOperationsAndRejectsUnknownOrMismatchedSource() throws Exception {
        Path out = emptyFile();
        DocumentMutationRequest setOnNullSource = new DocumentMutationRequest("", "set_cell", "", "sheet:A!A1", "a", "b",
                Map.of(), List.of(), List.of(), List.of(), "", null, false);
        assertTrue(assertThrows(SprigException.class, () -> ADAPTER.mutate(null, out, XLSX, setOnNullSource, List.of()))
                .getMessage().contains("仅支持 operation=create"));

        DocumentMutationRequest createWithSource = new DocumentMutationRequest("", "create", "", "", null,
                "{\"sheets\":[{\"name\":\"A\",\"rows\":[]}]}", Map.of(), List.of(), List.of(), List.of(), "", null, false);
        assertTrue(assertThrows(SprigException.class, () -> ADAPTER.mutate(basic, out, XLSX, createWithSource, List.of()))
                .getMessage().contains("create 操作不应提供已有源文件"));

        DocumentMutationRequest unknown = new DocumentMutationRequest("", "delete_row", "", "sheet:数据!A1", "a", "b",
                Map.of(), List.of(), List.of(), List.of(), "", null, false);
        SprigException unknownError = assertThrows(SprigException.class,
                () -> ADAPTER.mutate(basic, out, XLSX, unknown, List.of()));
        assertTrue(unknownError.getMessage().contains("不支持该变更操作"));
        assertTrue(unknownError.getMessage().contains("create / set_cell / append_row"));

        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.mutate(basic, null, XLSX, setOnNullSource, List.of()))
                .getMessage().contains("临时输出文件路径"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.mutate(basic, out, XLSX, null, List.of()))
                .getMessage().contains("变更请求不能为空"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.mutate(basic, out, DocumentFormat.XLS, unknown, List.of()))
                .getMessage().contains("仅处理 XLSX"));
        assertEquals(0, Files.size(out));

        // 源文件不存在
        assertTrue(assertThrows(SprigException.class,
                () -> setCell(dir.resolve("missing.xlsx"), out, "sheet:数据!B9", "12", "21", Map.of("valueType", "number")))
                .getMessage().contains("文件不存在"));
    }

    @Test
    void setCellOnHiddenSheetAndUnknownSheetNameCaseInsensitiveLookup() throws Exception {
        Path out = emptyFile();
        DocumentMutationDraft draft = setCell(basic, out, "sheet:隐藏页!A1", "隐藏数据", "新隐藏数据", Map.of());
        assertEquals("隐藏页!A1 从 隐藏数据 改到 新隐藏数据，其余单元格不变", draft.summary());
        try (XSSFWorkbook wb = new XSSFWorkbook(out.toFile())) {
            assertEquals("新隐藏数据", wb.getSheet("隐藏页").getRow(0).getCell(0).getStringCellValue());
            assertTrue(wb.isSheetHidden(wb.getSheetIndex("隐藏页")), "隐藏状态不应改变");
        }
        DocumentReadResult read = ADAPTER.read(out, XLSX, DocumentReadRequest.range("sheet:隐藏页!A1", 500));
        assertEquals("A1: 新隐藏数据 [文本]", read.fragments().get(0).body());

        Path out2 = emptyFile();
        DocumentMutationDraft caseInsensitive = setCell(basic, out2, "sheet:数据!b9", "12", "21", Map.of("valueType", "number"));
        assertEquals("数据!B9 从 12 改到 21，其余单元格不变", caseInsensitive.summary());
    }

    // ---------------------------------------------------------------- helpers

    private static DocumentMutationRequest setCellRequest(String location, String oldValue, String newValue,
                                                          Map<String, String> values) {
        return new DocumentMutationRequest("", "set_cell", "", location, oldValue, newValue, values,
                List.of(), List.of(), List.of(), "", null, false);
    }

    private static DocumentMutationDraft setCell(Path source, Path out, String location, String oldValue, String newValue,
                                                 Map<String, String> values) throws IOException {
        return ADAPTER.mutate(source, out, XLSX, setCellRequest(location, oldValue, newValue, values), List.of());
    }

    private static DocumentMutationDraft appendRow(Path source, Path out, String location, Map<String, String> values,
                                                   List<String> rowValues) throws IOException {
        DocumentMutationRequest request = new DocumentMutationRequest("", "append_row", "", location, null, null,
                values, List.of(), List.of(), rowValues, "", null, false);
        return ADAPTER.mutate(source, out, XLSX, request, List.of());
    }

    private static DocumentMutationDraft create(Path out, String newValue, Map<String, String> values) throws IOException {
        DocumentMutationRequest request = new DocumentMutationRequest("", "create", "", "", null, newValue,
                values, List.of(), List.of(), List.of(), "", null, false);
        return ADAPTER.mutate(null, out, XLSX, request, List.of());
    }

    private static Path emptyFile() throws IOException {
        return Files.createTempFile(dir, "work-", ".xlsx");
    }

    private static void assertInvariant(DocumentMutationDraft draft, String expectedPart) {
        assertTrue(draft.invariants().stream().anyMatch(line -> line.contains(expectedPart)),
                "invaraints 缺少「" + expectedPart + "」，实际: " + draft.invariants());
    }

    private static byte[] sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return digest.digest();
    }
}
