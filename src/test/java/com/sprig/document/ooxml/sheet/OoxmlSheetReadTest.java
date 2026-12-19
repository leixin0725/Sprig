package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** XLSX 只读路径：检查、概览、范围/续读/字符偏移、大表提前停止、检索与分批续搜、损坏与加密/活动内容边界。 */
class OoxmlSheetReadTest {

    private static final DocumentFormat XLSX = DocumentFormat.XLSX;
    private static final OoxmlSheetAdapter ADAPTER = new OoxmlSheetAdapter();

    @TempDir
    static Path dir;

    static Path basic;
    static Path media;
    static Path active;
    static Path large;
    static Path wide;
    static Path empty;
    static Path noDim;
    static Path probeBeyond;
    static Path encrypted;
    static Path plainOle;
    static Path badMagic;
    static Path truncated;
    static Path zipOnly;
    static Path corruptSheet;

    @BeforeAll
    static void setUp() throws Exception {
        basic = XlsxFixtures.basic(dir);
        media = XlsxFixtures.media(dir);
        active = XlsxFixtures.withActiveContent(media, dir, "active.xlsx");
        large = XlsxFixtures.large(dir);
        wide = XlsxFixtures.wide(dir);
        empty = XlsxFixtures.empty(dir);
        noDim = XlsxFixtures.withoutDimension(basic, dir, "no-dim.xlsx");
        probeBeyond = XlsxFixtures.beyondRangeProbe(dir);
        encrypted = XlsxFixtures.encryptedOoxml(dir);
        plainOle = XlsxFixtures.plainOle(dir, "plain-ole.xlsx");
        badMagic = dir.resolve("bad-magic.xlsx");
        Files.writeString(badMagic, "this is not a zip container", StandardCharsets.UTF_8);
        truncated = dir.resolve("truncated.xlsx");
        Files.write(truncated, Arrays.copyOf(Files.readAllBytes(media), 40));
        zipOnly = dir.resolve("zip-only.xlsx");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipOnly))) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("<Types/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        corruptSheet = XlsxFixtures.corruptSheet(media, dir, "corrupt-sheet.xlsx");
    }

    // ---------------------------------------------------------------- inspect

    @Test
    void formatsAndVisualAreDeclaredAsXlsxOnly() {
        assertEquals(Set.of(XLSX), ADAPTER.formats());
        SprigException visual = assertThrows(SprigException.class,
                () -> ADAPTER.renderVisual(basic, XLSX, DocumentVisualRequest.parse("")));
        assertTrue(visual.getMessage().contains("不支持视觉渲染"));
        SprigException wrongFormat = assertThrows(SprigException.class,
                () -> ADAPTER.inspect(basic, DocumentFormat.XLS));
        assertTrue(wrongFormat.getMessage().contains("仅处理 XLSX"));
    }

    @Test
    void inspectReportsDefaultLocationExcerptAndCaveats() {
        DocumentInspection inspection = ADAPTER.inspect(basic, XLSX);
        assertEquals(XLSX, inspection.format());
        assertEquals("basic.xlsx", inspection.fileName());
        assertEquals(-1, inspection.pageCount());
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertTrue(inspection.writable());
        assertTrue(inspection.sizeBytes() > 0);
        assertEquals("sheet:数据!A1:G9", inspection.defaultLocation());
        assertTrue(inspection.excerpt().contains("A1: 姓名 [文本]"));
        assertTrue(inspection.excerpt().contains("A2: 张三 [文本] | B2: 90 [数字]"));
        assertTrue(inspection.excerpt().contains("B3: 80 [数字]"));
        assertTrue(inspection.warnings().stream().anyMatch(line -> line.contains("公式") && line.contains("缓存")));
        assertTrue(inspection.warnings().stream().anyMatch(line -> line.contains("隐藏工作表")));
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("未计算公式")));
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("外部链接")));
    }

    @Test
    void inspectCapsDefaultLocationAndHandlesWideLargeAndEmptySheets() throws Exception {
        long started = System.nanoTime();
        DocumentInspection largeInspection = ADAPTER.inspect(large, XLSX);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertEquals("sheet:大表!A1:D20", largeInspection.defaultLocation());
        assertTrue(elapsedMs < 4_000, "大表检查耗时 " + elapsedMs + "ms，疑似加载整表");
        assertTrue(largeInspection.excerpt().contains("A1: 序号 [文本]"));

        DocumentInspection wideInspection = ADAPTER.inspect(wide, XLSX);
        assertEquals("sheet:宽表!A1:Z2", wideInspection.defaultLocation());

        DocumentInspection emptyInspection = ADAPTER.inspect(empty, XLSX);
        assertEquals("sheet:空表!A1", emptyInspection.defaultLocation());
        assertTrue(emptyInspection.excerpt().contains("没有可预览"));

        DocumentInspection noDimInspection = ADAPTER.inspect(noDim, XLSX);
        assertEquals("sheet:数据!A1:G9", noDimInspection.defaultLocation());
    }

    @Test
    void inspectMarksActiveContentAndKeepsReadAvailable() {
        DocumentInspection inspection = ADAPTER.inspect(active, XLSX);
        assertTrue(inspection.activeContent());
        assertFalse(inspection.writable());
        assertTrue(inspection.warnings().stream().anyMatch(line -> line.contains("宏") || line.contains("活动内容")));
        DocumentReadResult read = ADAPTER.read(active, XLSX, DocumentReadRequest.range("sheet:含图!A1:B2", 1000));
        assertTrue(read.complete());
        assertTrue(joinBodies(read).contains("A1: 原值 [文本]"));
    }

    // ---------------------------------------------------------------- overview

    @Test
    void overviewListsSheetsDefaultLocationAndHiddenState() {
        DocumentReadResult result = ADAPTER.read(basic, XLSX, DocumentReadRequest.overview(3000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        String body = joinBodies(result);
        assertTrue(body.startsWith("默认读取位置：sheet:数据!A1:G9"));
        assertTrue(body.contains("工作表 1/4：数据（默认首表）"));
        assertTrue(body.contains("使用范围 A1:G9，9 行 × 7 列"));
        assertTrue(body.contains("工作表 2/4：汇总"));
        assertTrue(body.contains("使用范围 A1:B3，3 行 × 2 列"));
        assertTrue(body.contains("工作表 3/4：备注"));
        assertTrue(body.contains("工作表 4/4：隐藏页（隐藏）"));
        assertTrue(body.length() <= 3000);
        assertTrue(result.coverage().contains("工作簿共 4 张工作表"));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("公式") && line.contains("缓存")));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("外部链接")));
        assertEquals("workbook", result.fragments().get(0).location());
    }

    @Test
    void overviewUsesContinuationWhenBudgetCannotListAllSheets() throws Exception {
        Path many = dir.resolve("many-sheets.xlsx");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            for (int i = 1; i <= 14; i++) {
                String name = String.format(Locale.ROOT, "工作表%02d", i);
                wb.createSheet(name).createRow(0).createCell(0).setCellValue("值" + i);
            }
            XlsxFixtures.write(wb, many);
        }
        List<DocumentReadResult> batches = readAll(many, DocumentReadRequest.overview(500), 20);
        assertEquals(1, batches.get(0).fragments().size());
        assertFalse(batches.get(0).complete());
        assertNotNull(batches.get(0).continuation());
        for (DocumentReadResult batch : batches) {
            assertTrue(joinBodies(batch).length() <= 500, "每批概览正文不得超过 maxChars");
        }
        String firstBody = joinBodies(batches.get(0));
        assertTrue(firstBody.contains("默认读取位置：sheet:工作表01!A1"));
        assertTrue(batches.size() >= 2);
        String all = String.join("\n", batches.stream().map(OoxmlSheetReadTest::joinBodies).toList());
        for (int i = 1; i <= 14; i++) {
            assertTrue(all.contains(String.format(Locale.ROOT, "工作表%02d", i)), "概览批次应覆盖全部工作表");
        }
        DocumentReadResult last = batches.get(batches.size() - 1);
        assertTrue(last.complete());
        assertNull(last.continuation());
        assertTrue(last.coverage().contains("全部"));
    }

    // ---------------------------------------------------------------- range reads

    @Test
    void rangeReadRendersDisplayFormulaTypesAndMerges() {
        DocumentReadResult result = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据!A1:G9", 4000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(8, result.fragments().size());
        assertTrue(totalBody(result) <= 4000);
        String body = joinBodies(result);
        assertEquals("A2: 张三 [文本] | B2: 90 [数字] | C2: 三好学生 [文本] | D2: 2024-01-09 [日期] | E2: TRUE [布尔] | G2: 00123 [文本]",
                fragment(result, "sheet:数据!A2:G2").body());
        String formulaRow = "A6: 合计 [文本] | B6: 300 [公式 =SUM(B2:B5)，缓存结果来自上次保存，可能失效]"
                + " | C6: 75 [公式 =B6/4，缓存结果来自上次保存，可能失效]"
                + " | D6: 张三同学 [公式 =A2&\"同学\"，缓存结果来自上次保存，可能失效；缓存结果类型：文本]"
                + " | E6: TRUE [公式 =B6>200，缓存结果来自上次保存，可能失效；缓存结果类型：布尔]"
                + " | F6: #DIV/0! [公式 =1/0，缓存结果来自上次保存，可能失效；缓存结果类型：错误值]"
                + " | G6: =1+1 [文本]";
        assertEquals(formulaRow, fragment(result, "sheet:数据!A6:G6").body());
        DocumentFragment merged = fragment(result, "sheet:数据!A8:C8");
        assertEquals("A8: 合并标题 [文本] [合并 A8:B8] | C8: 右侧 [文本] [合并 C8:D8]", merged.body());
        assertTrue(body.contains("A9: 缺勤 [文本] | B9: 12 [数字]"));
        assertFalse(body.contains("A7:"));
        assertTrue(result.coverage().contains("已读取 数据!A1:G9"));
        assertTrue(result.coverage().contains("第 1–9 行"));
        assertTrue(result.coverage().contains("本次请求范围已读完"));
        assertTrue(result.coverage().contains("工作表使用范围 A1:G9"));
        assertTrue(result.coverage().contains("合并区 2 处"));
        assertTrue(result.coverage().contains("A8:B8"));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("缓存结果") && line.contains("可能失效")));
        assertTrue(result.fragments().stream().allMatch(DocumentFragment::complete));
    }

    @Test
    void sheetOnlyReadIsBoundedByCharsAndContinuesUntilComplete() {
        DocumentReadResult first = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(totalBody(first) <= 500);
        assertTrue(first.coverage().contains("数据!A1:G9"));
        assertTrue(first.coverage().contains("工作表使用范围 A1:G9"));
        assertTrue(first.coverage().contains("未读完"));

        List<DocumentReadResult> batches = continueAll(basic, first, 500, 30);
        assertTrue(batches.size() >= 2 && batches.size() <= 20);
        StringBuilder seen = new StringBuilder();
        for (DocumentReadResult batch : batches) {
            assertTrue(totalBody(batch) <= 500, "续读每批正文不得超过 maxChars");
            batch.fragments().forEach(fragment -> seen.append(fragment.body()).append('\n'));
        }
        DocumentReadResult last = batches.get(batches.size() - 1);
        assertTrue(last.complete());
        assertNull(last.continuation());
        for (String expected : List.of("A1: 姓名 [文本]", "A4: 王五 [文本]", "B6: 300 [公式 =SUM(B2:B5)",
                "A8: 合并标题 [文本] [合并 A8:B8]", "A9: 缺勤 [文本]", "B9: 12 [数字]")) {
            assertTrue(seen.toString().contains(expected), "续读拼合结果缺少: " + expected);
        }
        assertTrue(last.coverage().contains("已续读 数据!A1:G9"));
        assertTrue(last.coverage().contains("本次请求范围已读完"));
    }

    @Test
    void rangeBeyondUsedAreaCompletesWithoutInventingRows() {
        DocumentReadResult result = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据!A1:D30", 2000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(8, result.fragments().size());
        String body = joinBodies(result);
        assertTrue(body.contains("A6: 合计 [文本] | B6: 300 [公式 =SUM(B2:B5)，缓存结果来自上次保存，可能失效]"));
        assertTrue(body.contains("D6: 张三同学 [公式 =A2&\"同学\""));
        assertFalse(body.contains("E6:"));
        assertFalse(body.contains("A10:"));
        assertTrue(result.coverage().contains("数据!A1:D30"));
        assertTrue(result.coverage().contains("第 1–9 行"));
        assertTrue(result.coverage().contains("本次请求范围已读完"));
        assertTrue(totalBody(result) <= 2000);

        DocumentReadResult single = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据!B6", 500));
        assertTrue(single.complete());
        assertEquals(1, single.fragments().size());
        assertEquals("B6: 300 [公式 =SUM(B2:B5)，缓存结果来自上次保存，可能失效]", single.fragments().get(0).body());
        assertTrue(single.coverage().contains("数据!B6"));
    }

    @Test
    void longCellSplitsByCharacterOffsetAndReassemblesIntact() {
        DocumentReadResult first = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:备注!A2:A2", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertEquals(1, first.fragments().size());
        assertFalse(first.fragments().get(0).complete());
        assertEquals(500, first.fragments().get(0).body().length());
        assertTrue(first.coverage().contains("从 A2 第 501 字符处续读"));
        assertTrue(totalBody(first) <= 500);

        List<DocumentReadResult> batches = continueAll(basic, first, 500, 10);
        assertEquals(2, batches.size());
        StringBuilder joined = new StringBuilder();
        for (DocumentReadResult batch : batches) {
            assertTrue(totalBody(batch) <= 500);
            batch.fragments().forEach(fragment -> joined.append(fragment.body()));
        }
        String expected = "A2: " + XlsxFixtures.LONG_CELL_DISPLAY + " [文本]";
        assertEquals(expected, joined.toString());
        assertTrue(batches.get(1).complete());
        assertTrue(batches.get(1).fragments().get(0).complete());
        assertTrue(batches.get(1).coverage().contains("已续读 备注!A2:A2"));
    }

    @Test
    void emptyRangesAndEmptySheetReturnExplicitEmptyFragment() {
        DocumentReadResult emptyRange = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据!A20:D25", 500));
        assertTrue(emptyRange.complete());
        assertNull(emptyRange.continuation());
        assertEquals(1, emptyRange.fragments().size());
        assertEquals("（该范围内没有非空单元格）", emptyRange.fragments().get(0).body());
        assertTrue(emptyRange.coverage().contains("范围内没有非空单元格"));

        DocumentReadResult emptySheet = ADAPTER.read(empty, XLSX, DocumentReadRequest.range("sheet:空表", 500));
        assertTrue(emptySheet.complete());
        assertEquals("（该范围内没有非空单元格）", emptySheet.fragments().get(0).body());
        assertTrue(emptySheet.coverage().contains("工作表为空"));

        DocumentReadResult overview = ADAPTER.read(empty, XLSX, DocumentReadRequest.overview(1000));
        assertTrue(joinBodies(overview).contains("空工作表（0 行）"));
        assertEquals("sheet:空表!A1", ADAPTER.inspect(empty, XLSX).defaultLocation());
    }

    @Test
    void sheetOnlyReadUsesFullUsedRangeIncludingColumnsBeyondZ() {
        DocumentReadResult result = ADAPTER.read(wide, XLSX, DocumentReadRequest.range("sheet:宽表", 3000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(2, result.fragments().size());
        String body = joinBodies(result);
        assertTrue(body.contains("A1: 列1 [文本]"));
        assertTrue(body.contains("Z1: 列26 [文本]"));
        assertTrue(body.contains("AA1: 列27 [文本]"));
        assertTrue(body.contains("AD2: 列30 [文本]"));
        assertTrue(result.missing().stream().noneMatch(line -> line.contains("默认读取仅覆盖")));
        assertTrue(result.coverage().contains("工作表使用范围 A1:AD2"));
        assertTrue(totalBody(result) <= 3000);
    }

    @Test
    void missingDimensionFallsBackToStreamingStructuralStats() {
        DocumentReadResult range = ADAPTER.read(noDim, XLSX, DocumentReadRequest.range("sheet:数据!A8:D9", 2000));
        assertTrue(range.complete());
        String body = joinBodies(range);
        assertTrue(body.contains("A8: 合并标题 [文本] [合并 A8:B8]"));
        assertTrue(body.contains("C8: 右侧 [文本] [合并 C8:D8]"));
        assertTrue(range.coverage().contains("合并区 2 处"));
        assertTrue(range.coverage().contains("工作表使用范围 A1:G9"));

        DocumentReadResult overview = ADAPTER.read(noDim, XLSX, DocumentReadRequest.overview(3000));
        String text = joinBodies(overview);
        assertTrue(text.contains("非空 8 行"));
        assertTrue(text.contains("公式 5 个"));
        assertTrue(text.contains("合并区 2 处"));
        assertTrue(text.contains("默认读取位置：sheet:数据!A1:G9"));
    }

    // ---------------------------------------------------------------- large table / early stop

    @Test
    void largeTableReadsOnlyRequestedRowsAndStaysFast() {
        long started = System.nanoTime();
        DocumentReadResult result = ADAPTER.read(large, XLSX, DocumentReadRequest.range("sheet:大表!A1:D10", 3000));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(10, result.fragments().size());
        assertTrue(elapsedMs < 4_000, "十万行大表读取 10 行耗时 " + elapsedMs + "ms，疑似加载整表");
        String body = joinBodies(result);
        assertTrue(body.contains("A10: 9 [数字] | B10: 名称9 [文本] | C10: 18 [数字] | D10: 普通说明9 [文本]"));
        assertFalse(body.contains("A11:"));
        assertFalse(body.contains("名称10 ["));
        assertTrue(result.coverage().contains("已读取 大表!A1:D10"));
        assertTrue(result.coverage().contains("第 1–10 行"));
        assertTrue(result.coverage().contains("工作表使用范围 A1:D100001"));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("未扫描表末合并区")));
        assertTrue(totalBody(result) <= 3000);

        started = System.nanoTime();
        DocumentReadResult bounded = ADAPTER.read(large, XLSX, DocumentReadRequest.range("sheet:大表", 1000));
        long defaultElapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertFalse(bounded.complete());
        assertNotNull(bounded.continuation());
        assertTrue(totalBody(bounded) <= 1000);
        assertTrue(defaultElapsedMs < 4_000, "大表有界默认读取耗时 " + defaultElapsedMs + "ms");
        assertTrue(bounded.coverage().contains("大表!A1:D100001"));
        assertTrue(bounded.coverage().contains("未读完"));
        assertFalse(joinBodies(bounded).contains("A5000:"));
    }

    @Test
    void rangeReadStopsBeforeCorruptRowOutsideRequestedRange() {
        // 第 2500 行 B 列指向不存在的共享字符串；只读前 10 行必须完全不触碰它而成功。
        DocumentReadResult head = ADAPTER.read(probeBeyond, XLSX, DocumentReadRequest.range("sheet:大表!A1:D10", 3000));
        assertTrue(head.complete());
        assertEquals(10, head.fragments().size());
        assertTrue(joinBodies(head).contains("A10: 9 [数字] | B10: 名称9 [文本] | C10: 说明9 [文本]"));
        DocumentReadResult beforeCorrupt = ADAPTER.read(probeBeyond, XLSX, DocumentReadRequest.range("sheet:大表!A1:D60", 4000));
        assertTrue(beforeCorrupt.complete());
        assertEquals(60, beforeCorrupt.fragments().size());

        // 一旦请求范围覆盖第 2500 行，就必须在解析到损坏引用时失败，而不是静默返回空值
        String message = assertThrows(SprigException.class,
                () -> ADAPTER.read(probeBeyond, XLSX, DocumentReadRequest.range("sheet:大表!A2490:D2510", 5000)))
                .getMessage();
        assertTrue(message.contains("B2500") || message.contains("共享字符串"), "实际错误: " + message);
    }

    // ---------------------------------------------------------------- search

    @Test
    void searchFindsSheetNameCellAndFormulaCaseInsensitively() {
        DocumentSearchResult byName = search(basic, "数据", "", 8, "", 3000);
        assertTrue(byName.complete());
        assertNull(byName.continuation());
        assertTrue(byName.searchedRange().contains("全部 4 张工作表"));
        List<String> locations = byName.hits().stream().map(DocumentSearchHit::location).toList();
        assertEquals(List.of("sheet:数据", "sheet:汇总!B3", "sheet:隐藏页!A1"), locations);
        assertEquals(List.of("工作表", "公式", "单元格"), byName.hits().stream().map(DocumentSearchHit::kind).toList());
        assertTrue(byName.hits().get(0).excerpt().contains("工作表「数据」"));
        assertTrue(byName.hits().get(1).excerpt().contains("=AVERAGE(数据!B2:B5)"));
        assertTrue(byName.hits().get(1).excerpt().contains("75"));
        assertTrue(byName.hits().get(2).excerpt().contains("隐藏数据"));

        DocumentSearchResult sum = search(basic, "sum", "", 8, "", 3000);
        assertEquals(1, sum.hits().size());
        assertEquals("sheet:数据!B6", sum.hits().get(0).location());
        assertEquals("公式", sum.hits().get(0).kind());
        assertTrue(sum.hits().get(0).excerpt().contains("300 [公式 =SUM(B2:B5)，缓存结果来自上次保存，可能失效]"));
        assertTrue(sum.complete());

        DocumentSearchResult formulaOnly = search(basic, "=A2&", "", 8, "", 3000);
        assertEquals(1, formulaOnly.hits().size());
        assertEquals("sheet:数据!D6", formulaOnly.hits().get(0).location());
        assertEquals("公式", formulaOnly.hits().get(0).kind());
        assertTrue(formulaOnly.hits().get(0).excerpt().contains("=A2&\"同学\""));
        assertTrue(formulaOnly.hits().get(0).excerpt().contains("张三同学"));

        DocumentSearchResult average = search(basic, "average", "", 8, "", 3000);
        assertEquals(List.of("sheet:汇总!B3"), average.hits().stream().map(DocumentSearchHit::location).toList());
    }

    @Test
    void searchMatchesCachedDisplayAndFormulaTextOnSameCell() {
        DocumentSearchResult result = search(basic, "张三", "", 8, "", 3000);
        assertTrue(result.complete());
        assertEquals(List.of("sheet:数据!A2", "sheet:数据!D6"),
                result.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals("单元格", result.hits().get(0).kind());
        assertEquals("单元格", result.hits().get(1).kind());
        String excerpt = result.hits().get(1).excerpt();
        assertTrue(excerpt.contains("张三同学"));
        assertTrue(excerpt.contains("=A2&\"同学\""));
        assertTrue(excerpt.contains("公式"));
        assertTrue(result.searchedRange().contains("全部 4 张工作表"));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("基于上次保存的公式缓存值")));
    }

    @Test
    void searchLocationRestrictsRangeAndSuppressesSheetNameHit() {
        DocumentSearchResult limited = search(basic, "张三", "sheet:数据!A1:B5", 8, "", 3000);
        assertTrue(limited.complete());
        assertEquals(List.of("sheet:数据!A2"), limited.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(limited.searchedRange().contains("数据!A1:B5"));
        assertTrue(limited.searchedRange().contains("全部范围"));

        DocumentSearchResult noNameHit = search(basic, "数据", "sheet:数据!A1:B5", 8, "", 3000);
        assertTrue(noNameHit.hits().isEmpty());
        assertTrue(noNameHit.complete());
        assertTrue(noNameHit.searchedRange().contains("数据!A1:B5"));
        assertTrue(noNameHit.searchedRange().contains("全部范围"));

        DocumentSearchResult sheetOnly = search(basic, "数据", "sheet:数据", 8, "", 3000);
        assertTrue(sheetOnly.complete());
        assertEquals(List.of("工作表"), sheetOnly.hits().stream().map(DocumentSearchHit::kind).toList());
        assertEquals("sheet:数据", sheetOnly.hits().get(0).location());
        assertTrue(sheetOnly.searchedRange().contains("已搜索工作表 数据"));
        DocumentReadResult viaHit = ADAPTER.read(basic, XLSX, DocumentReadRequest.range(sheetOnly.hits().get(0).location(), 1000));
        assertTrue(viaHit.complete());

        DocumentSearchResult hidden = search(basic, "隐藏", "sheet:隐藏页", 8, "", 3000);
        assertEquals(List.of("工作表", "单元格"), hidden.hits().stream().map(DocumentSearchHit::kind).toList());
        assertEquals(List.of("sheet:隐藏页", "sheet:隐藏页!A1"),
                hidden.hits().stream().map(DocumentSearchHit::location).toList());
    }

    @Test
    void searchWithoutContinuationNeverClaimsAbsenceBeforeRangeScanned() {
        DocumentSearchResult result = search(basic, "完全不存在的内容", "", 8, "", 3000);
        assertTrue(result.hits().isEmpty());
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertTrue(result.searchedRange().contains("已搜索全部 4 张工作表"));
        assertTrue(result.missing().stream().noneMatch(line -> line.contains("尚未完成")));
    }

    @Test
    void searchHitLimitReturnsContinuationAndResumesAcrossBatches() {
        DocumentSearchResult first = search(basic, "组员", "", 1, "", 3000);
        assertEquals(1, first.hits().size());
        assertEquals("sheet:数据!C4", first.hits().get(0).location());
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.missing().stream().anyMatch(line -> line.contains("检索尚未完成")));
        assertTrue(first.searchedRange().contains("未搜索") || first.searchedRange().contains("尚未扫完"));

        DocumentSearchResult second = search(basic, "组员", "", 1, first.continuation(), 3000);
        assertEquals(1, second.hits().size());
        assertEquals("sheet:数据!C5", second.hits().get(0).location());
        assertTrue(second.complete());
        assertNull(second.continuation());
        assertTrue(second.searchedRange().contains("全部 4 张工作表"));
    }

    @Test
    void searchSheetNameHitConsumesLimitThenResumesCellsWithoutRepeatingName() {
        DocumentSearchResult first = search(basic, "数据", "", 1, "", 3000);
        assertEquals(1, first.hits().size());
        assertEquals("工作表", first.hits().get(0).kind());
        assertEquals("sheet:数据", first.hits().get(0).location());
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.searchedRange().contains("工作表名"));

        DocumentSearchResult second = search(basic, "数据", "", 1, first.continuation(), 3000);
        assertEquals(1, second.hits().size());
        assertEquals("公式", second.hits().get(0).kind());
        assertEquals("sheet:汇总!B3", second.hits().get(0).location());
        assertFalse(second.complete());
        assertNotNull(second.continuation());
        assertTrue(second.searchedRange().contains("隐藏页 第 1 行"));

        DocumentSearchResult third = search(basic, "数据", "", 1, second.continuation(), 3000);
        assertEquals(1, third.hits().size());
        assertEquals("单元格", third.hits().get(0).kind());
        assertEquals("sheet:隐藏页!A1", third.hits().get(0).location());
        assertTrue(third.complete());
        assertNull(third.continuation());
        assertTrue(third.searchedRange().contains("全部 4 张工作表"));
    }

    @Test
    void largeTableSearchStreamsAcrossBatchesAndFindsLateRow() {
        long started = System.nanoTime();
        DocumentSearchResult first = search(large, "特殊关键词", "", 1, "", 2000);
        long firstMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(firstMs < 4_000, "大表首批检索耗时 " + firstMs + "ms");
        assertEquals(1, first.hits().size());
        assertEquals("sheet:大表!B102", first.hits().get(0).location());
        assertEquals("单元格", first.hits().get(0).kind());
        assertTrue(first.hits().get(0).excerpt().contains("特殊关键词目标行101"));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.searchedRange().contains("第 1–102 行"));
        assertTrue(first.missing().stream().anyMatch(line -> line.contains("尚未完成") || line.contains("检索尚未完成")));

        List<String> locations = new ArrayList<>();
        locations.add(first.hits().get(0).location());
        DocumentSearchResult current = first;
        int calls = 1;
        while (current.continuation() != null && calls < 8) {
            current = search(large, "特殊关键词", "", 1, current.continuation(), 2000);
            calls++;
            if (!current.hits().isEmpty()) {
                assertEquals(1, current.hits().size());
                locations.add(current.hits().get(0).location());
            } else {
                fail("续搜批次未返回预期命中，searchedRange=" + current.searchedRange());
            }
        }
        assertEquals(List.of("sheet:大表!B102", "sheet:大表!D102", "sheet:大表!B90002", "sheet:大表!D90002"), locations);
        assertTrue(calls >= 3 && calls <= 5, "大表分批检索批次数异常: " + calls);
        assertTrue(current.complete());
        assertNull(current.continuation());
        assertTrue(current.searchedRange().contains("全部"));
        assertTrue(current.searchedRange().contains("大表"));
    }

    @Test
    void largeTableSearchFindsOnlyLateRowInSingleStreamingCall() {
        long started = System.nanoTime();
        DocumentSearchResult result = search(large, "末尾关键词", "", 5, "", 2000);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(elapsedMs < 6_000, "十万行大表流式检索耗时 " + elapsedMs + "ms");
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(1, result.hits().size());
        assertEquals("sheet:大表!C90002", result.hits().get(0).location());
        assertTrue(result.hits().get(0).excerpt().contains("末尾关键词90001"));
        assertTrue(result.searchedRange().contains("全部"));
    }

    @Test
    void searchInExplicitRangeDoesNotScanRowsOutsideIt() {
        // 首批命中位于 Excel 第 102 行；限制到 A1:D101 时不得越界命中
        DocumentSearchResult none = search(large, "特殊关键词", "sheet:大表!A1:D101", 8, "", 2000);
        assertTrue(none.hits().isEmpty());
        assertTrue(none.complete());
        assertNull(none.continuation());
        assertTrue(none.searchedRange().contains("大表!A1:D101"));
        assertTrue(none.searchedRange().contains("全部范围"));

        DocumentSearchResult both = search(large, "特殊关键词", "sheet:大表!A1:D102", 8, "", 2000);
        assertEquals(List.of("sheet:大表!B102", "sheet:大表!D102"),
                both.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(both.complete());
        assertTrue(both.searchedRange().contains("大表!A1:D102"));
    }

    @Test
    void searchRejectsBlankKeywordBadCursorAndWrongLocation() {
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.search(basic, XLSX, new DocumentSearchRequest("   ", "", 8, "", 1000)))
                .getMessage().contains("关键词不能为空"));
        SprigException badCursor = assertThrows(SprigException.class,
                () -> search(basic, "组员", "", 8, "garbage-cursor", 1000));
        assertTrue(badCursor.getMessage().contains("cursor"));
        DocumentSearchResult first = search(basic, "组员", "", 1, "", 1000);
        SprigException wrongKeyword = assertThrows(SprigException.class,
                () -> search(basic, "张三", "", 1, first.continuation(), 1000));
        assertTrue(wrongKeyword.getMessage().contains("关键词"));
        SprigException badLocation = assertThrows(SprigException.class,
                () -> search(basic, "组员", "page:1", 8, "", 1000));
        assertTrue(badLocation.getMessage().contains("location"));
        SprigException missingSheet = assertThrows(SprigException.class,
                () -> search(basic, "组员", "sheet:不存在!A1:B2", 8, "", 1000));
        assertTrue(missingSheet.getMessage().contains("工作表不存在"));
        DocumentReadResult read = ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据", 500));
        SprigException readCursorInSearch = assertThrows(SprigException.class,
                () -> search(basic, "组员", "", 8, read.continuation(), 1000));
        assertTrue(readCursorInSearch.getMessage().contains("cursor"));
    }

    @Test
    void readRejectsMissingLocationInvalidRangeAndSearchCursor() {
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLSX, DocumentReadRequest.range("", 1000)))
                .getMessage().contains("location"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:不存在!A1:B2", 1000)))
                .getMessage().contains("工作表不存在"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLSX, DocumentReadRequest.range("sheet:数据!A0:B2", 1000)))
                .getMessage().contains("A0"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLSX, DocumentReadRequest.range("数据!A1:B2", 1000)))
                .getMessage().contains("sheet:"));
        SprigException badCursor = assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLSX, DocumentReadRequest.continuation("not-a-cursor", 1000)));
        assertTrue(badCursor.getMessage().contains("cursor"));
        DocumentSearchResult searchResult = search(basic, "组员", "", 1, "", 1000);
        SprigException searchCursor = assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLSX, DocumentReadRequest.continuation(searchResult.continuation(), 1000)));
        assertTrue(searchCursor.getMessage().contains("检索"));
    }

    // ---------------------------------------------------------------- broken / unsupported containers

    @Test
    void encryptedAndOleContainersAreRejectedWithClearMessages() {
        SprigException encryptedError = assertThrows(SprigException.class, () -> ADAPTER.inspect(encrypted, XLSX));
        assertTrue(encryptedError.getMessage().contains("已加密"), encryptedError.getMessage());
        assertTrue(encryptedError.getMessage().contains("不是有效 XLSX"), encryptedError.getMessage());

        SprigException oleError = assertThrows(SprigException.class, () -> ADAPTER.inspect(plainOle, XLSX));
        assertTrue(oleError.getMessage().contains("不是有效 XLSX"), oleError.getMessage());
        assertTrue(oleError.getMessage().contains("OLE"));
        assertThrows(SprigException.class, () -> ADAPTER.read(plainOle, XLSX, DocumentReadRequest.overview(1000)));
        assertThrows(SprigException.class, () -> search(plainOle, "x", "", 8, "", 1000));
    }

    @Test
    void corruptOrNonXlsxZipFailsWithSprigExceptionAndPreservesCause() {
        SprigException magic = assertThrows(SprigException.class, () -> ADAPTER.inspect(badMagic, XLSX));
        assertTrue(magic.getMessage().contains("不是有效 XLSX"));

        SprigException truncatedError = assertThrows(SprigException.class, () -> ADAPTER.inspect(truncated, XLSX));
        assertNotNull(truncatedError.getCause(), "ZIP 截断应保留底层异常原因");

        SprigException zipOnlyError = assertThrows(SprigException.class, () -> ADAPTER.inspect(zipOnly, XLSX));
        assertTrue(zipOnlyError.getMessage().contains("xl/workbook.xml"), zipOnlyError.getMessage());

        SprigException inspectCorrupt = assertThrows(SprigException.class, () -> ADAPTER.inspect(corruptSheet, XLSX));
        assertTrue(inspectCorrupt.getMessage().contains("XML 解析失败"), inspectCorrupt.getMessage());
        assertNotNull(inspectCorrupt.getCause());

        SprigException readCorrupt = assertThrows(SprigException.class,
                () -> ADAPTER.read(corruptSheet, XLSX, DocumentReadRequest.range("sheet:含图!A1:B2", 1000)));
        assertTrue(readCorrupt.getMessage().contains("XML 解析失败"), readCorrupt.getMessage());
        assertNotNull(readCorrupt.getCause());

        SprigException searchCorrupt = assertThrows(SprigException.class,
                () -> search(corruptSheet, "原值", "", 8, "", 1000));
        assertTrue(searchCorrupt.getMessage().contains("XML 解析失败"), searchCorrupt.getMessage());
        assertNotNull(searchCorrupt.getCause());

        SprigException missingFile = assertThrows(SprigException.class,
                () -> ADAPTER.inspect(dir.resolve("does-not-exist.xlsx"), XLSX));
        assertTrue(missingFile.getMessage().contains("文件不存在"));
        assertThrows(SprigException.class, () -> ADAPTER.read(null, XLSX, DocumentReadRequest.overview(1000)));
    }

    // ---------------------------------------------------------------- helpers

    private static DocumentSearchResult search(Path file, String keyword, String location, int maxHits,
                                               String cursor, int maxChars) {
        return ADAPTER.search(file, XLSX, new DocumentSearchRequest(keyword, location, maxHits, cursor, maxChars));
    }

    private static List<DocumentReadResult> readAll(Path file, DocumentReadRequest firstRequest, int maxCalls) {
        List<DocumentReadResult> results = new ArrayList<>();
        DocumentReadResult current = ADAPTER.read(file, XLSX, firstRequest);
        results.add(current);
        int guard = 1;
        while (current.continuation() != null && guard < maxCalls) {
            current = ADAPTER.read(file, XLSX, DocumentReadRequest.continuation(current.continuation(), firstRequest.maxChars()));
            results.add(current);
            guard++;
        }
        assertNull(current.continuation(), "续读在最大批次数内未结束");
        return results;
    }

    private static List<DocumentReadResult> continueAll(Path file, DocumentReadResult first, int maxChars, int maxCalls) {
        List<DocumentReadResult> results = new ArrayList<>();
        results.add(first);
        DocumentReadResult current = first;
        int guard = 1;
        while (current.continuation() != null && guard < maxCalls) {
            current = ADAPTER.read(file, XLSX, DocumentReadRequest.continuation(current.continuation(), maxChars));
            results.add(current);
            guard++;
        }
        assertNull(current.continuation(), "续读在最大批次数内未结束");
        return results;
    }

    private static String joinBodies(DocumentReadResult result) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < result.fragments().size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(result.fragments().get(i).body());
        }
        return sb.toString();
    }

    private static int totalBody(DocumentReadResult result) {
        return result.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
    }

    private static DocumentFragment fragment(DocumentReadResult result, String location) {
        return result.fragments().stream().filter(f -> f.location().equals(location)).findFirst()
                .orElseThrow(() -> new AssertionError("缺少片段 " + location + "，实际: "
                        + result.fragments().stream().map(DocumentFragment::location).toList()));
    }

    private static void fail(String message) {
        org.junit.jupiter.api.Assertions.fail(message);
    }
}
