package com.sprig.document.legacy.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 旧版 XLS 只读适配器：OLE/宏检测、概览与范围续读、DataFormatter 显示、公式缓存、长表续读、检索续搜、只读拒写与损坏/加密报错。 */
class LegacySheetAdapterTest {

    private static final DocumentFormat XLS = DocumentFormat.XLS;
    private static final LegacySheetAdapter ADAPTER = new LegacySheetAdapter();

    @TempDir
    static Path dir;

    static Path basic;
    static Path large;
    static Path macro;
    static Path encrypted;
    static Path notWorkbook;
    static Path corruptOle;
    static Path text;
    static Path zipAsXls;

    @BeforeAll
    static void setUp() throws Exception {
        basic = XlsFixtures.basic(dir);
        large = XlsFixtures.large(dir);
        macro = XlsFixtures.macro(dir);
        encrypted = XlsFixtures.encrypted(dir);
        notWorkbook = XlsFixtures.notWorkbook(dir);
        corruptOle = XlsFixtures.corruptOle(dir);
        text = XlsFixtures.text(dir);
        zipAsXls = XlsFixtures.zipAsXls(dir);
    }

    // ---------------------------------------------------------------- read-only / inspect

    @Test
    void formatsAreXlsOnlyAndEveryMutationIsRejectedAsReadOnly() {
        assertEquals(Set.of(XLS), ADAPTER.formats());
        Path target = dir.resolve("should-not-exist.xls");
        DocumentMutationRequest setCell = new DocumentMutationRequest("", "set_cell", "", "sheet:旧数据!B2", "90", "95",
                Map.of("valueType", "number"), List.of(), List.of(), List.of(), "", null, false);
        SprigException error = assertThrows(SprigException.class,
                () -> ADAPTER.mutate(basic, target, XLS, setCell, List.of()));
        assertEquals("旧版 XLS 首期只读，写入需后续实测", error.getMessage());
        assertTrue(error.getMessage().contains("旧版 XLS 首期只读，写入需后续实测"));
        assertFalse(Files.exists(target), "只读拒绝不得创建输出文件");
        assertEquals("旧版 XLS 首期只读，写入需后续实测",
                assertThrows(SprigException.class, () -> ADAPTER.mutate(null, target, XLS,
                        new DocumentMutationRequest("", "create", "", "", null, "x", Map.of(), List.of(), List.of(),
                                List.of(), "", null, false), List.of())).getMessage());
        assertThrows(SprigException.class, () -> ADAPTER.mutate(macro, target, XLS, setCell, List.of()));
        assertFalse(Files.exists(target));

        SprigException visual = assertThrows(SprigException.class,
                () -> ADAPTER.renderVisual(basic, XLS, DocumentVisualRequest.parse("")));
        assertTrue(visual.getMessage().contains("不支持视觉渲染"));
        SprigException wrong = assertThrows(SprigException.class, () -> ADAPTER.inspect(basic, DocumentFormat.XLSX));
        assertTrue(wrong.getMessage().contains("仅处理 XLS"));
    }

    @Test
    void inspectReportsOleMetadataDefaultLocationExcerptAndCaveats() throws Exception {
        DocumentInspection inspection = ADAPTER.inspect(basic, XLS);
        assertEquals(XLS, inspection.format());
        assertEquals("legacy.xls", inspection.fileName());
        assertEquals(Files.size(basic), inspection.sizeBytes());
        assertEquals(-1, inspection.pageCount());
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertFalse(inspection.writable());
        assertEquals("sheet:旧数据!A1:F5", inspection.defaultLocation());
        String excerpt = inspection.excerpt();
        assertTrue(excerpt.contains("A1: 姓名 [文本]"), excerpt);
        assertTrue(excerpt.contains("B2: 90 [数字]"), excerpt);
        assertTrue(excerpt.contains("C2: 180 [公式 =B2*2，缓存结果来自上次保存，可能失效]"), excerpt);
        assertTrue(excerpt.contains("D3: 张三同学 [公式 =A2&\"同学\""), excerpt);
        assertTrue(excerpt.contains("F3: #DIV/0! [公式 =1/0"), excerpt);
        assertTrue(inspection.warnings().stream().anyMatch(line -> line.contains("缓存值") && line.contains("可能失效")));
        assertTrue(inspection.warnings().stream().anyMatch(line -> line.contains("只读")));
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("缓存值") && line.contains("可能失效")));
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("maxChars") && line.contains("缓存值")));
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("只读")));
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("未重新计算公式")));

        DocumentInspection largeInspection = ADAPTER.inspect(large, XLS);
        assertEquals("sheet:长表!A1:C20", largeInspection.defaultLocation());
        assertTrue(largeInspection.excerpt().contains("A1: 序号 [文本]"));
        assertTrue(largeInspection.excerpt().length() <= 400);
    }

    @Test
    void macroWorkbookIsFlaggedActiveContentButStillReadable() {
        DocumentInspection inspection = ADAPTER.inspect(macro, XLS);
        assertTrue(inspection.activeContent());
        assertFalse(inspection.writable());
        assertTrue(inspection.warnings().stream().anyMatch(line -> line.contains("宏") && line.contains("禁止写入")),
                "宏工作簿应明确提示只读并禁写: " + inspection.warnings());
        assertTrue(inspection.missing().stream().anyMatch(line -> line.contains("只读")));

        DocumentReadResult read = ADAPTER.read(macro, XLS, DocumentReadRequest.range("sheet:旧数据!A1:B2", 1000));
        assertTrue(read.complete());
        assertTrue(joinBodies(read).contains("A2: 张三 [文本] | B2: 90 [数字]"));
        assertTrue(read.missing().stream().anyMatch(line -> line.contains("宏") && line.contains("只读")),
                "读取结果应提示宏仅只读、不执行: " + read.missing());

        DocumentSearchResult search = ADAPTER.search(macro, XLS, new DocumentSearchRequest("张", "", 8, "", 2000));
        assertTrue(search.complete());
        assertEquals(List.of("sheet:旧数据!A2", "sheet:旧数据!D3"),
                search.hits().stream().map(DocumentSearchHit::location).toList());
    }

    // ---------------------------------------------------------------- read

    @Test
    void rangeReadUsesDataFormatterForDatesNumbersAndFormulaCaches() {
        DocumentReadResult result = ADAPTER.read(basic, XLS, DocumentReadRequest.range("sheet:旧数据!A1:F5", 4000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(5, result.fragments().size());
        assertTrue(totalBody(result) <= 4000);
        assertEquals("A1: 姓名 [文本] | B1: 成绩 [文本] | C1: 备注 [文本] | D1: 日期 [文本] | E1: 是否及格 [文本] | F1: 校验 [文本]",
                fragment(result, "sheet:旧数据!A1:F1").body());
        assertEquals("A2: 张三 [文本] | B2: 90 [数字] | C2: 180 [公式 =B2*2，缓存结果来自上次保存，可能失效] | E2: TRUE [布尔]",
                fragment(result, "sheet:旧数据!A2:E2").body());
        assertEquals("A3: 李四 [文本] | B3: 80 [数字] | C3: 170 [公式 =SUM(B2:B3)，缓存结果来自上次保存，可能失效]"
                        + " | D3: 张三同学 [公式 =A2&\"同学\"，缓存结果来自上次保存，可能失效；缓存结果类型：文本]"
                        + " | F3: #DIV/0! [公式 =1/0，缓存结果来自上次保存，可能失效；缓存结果类型：错误值]",
                fragment(result, "sheet:旧数据!A3:F3").body());
        assertEquals("A4: 合计 [文本] | B4: 170 [公式 =B2+B3，缓存结果来自上次保存，可能失效] | C4: =1+1 [文本] | E4: FALSE [布尔]",
                fragment(result, "sheet:旧数据!A4:E4").body());
        assertEquals("A5: 2024-01-09 [日期] | B5: 合并标题 [文本] [合并 B5:C5]",
                fragment(result, "sheet:旧数据!A5:B5").body());

        assertTrue(result.coverage().contains("已读取 旧数据!A1:F5"));
        assertTrue(result.coverage().contains("第 1–5 行"));
        assertTrue(result.coverage().contains("本次请求范围已读完"));
        assertTrue(result.coverage().contains("工作表使用范围 A1:F5"));
        assertTrue(result.coverage().contains("合并区 1 处（B5:C5）"));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("旧版 XLS 首期只读")));
        assertTrue(result.missing().stream().anyMatch(line -> line.contains("缓存结果") && line.contains("可能失效")));
        assertFalse(result.fragments().stream().anyMatch(f -> !f.complete()));
    }

    @Test
    void sheetOnlyReadCoversWholeUsedRangeWithinBudget() {
        DocumentReadResult result = ADAPTER.read(basic, XLS, DocumentReadRequest.range("sheet:旧数据", 500));
        assertTrue(totalBody(result) <= 500);
        assertTrue(result.complete(), "该工作表正文 459 字符，在 500 字符预算内应一次读完");
        assertNull(result.continuation());
        assertEquals(5, result.fragments().size());
        assertTrue(result.coverage().contains("已读取 旧数据!A1:F5"));
        assertTrue(result.coverage().contains("本次请求范围已读完"));
        assertTrue(result.coverage().contains("工作表使用范围 A1:F5"));
        assertTrue(result.coverage().contains("合并区 1 处（B5:C5）"));
        String seen = joinBodies(result);
        for (String expected : List.of("A1: 姓名 [文本]", "A2: 张三 [文本]", "C4: =1+1 [文本]",
                "A5: 2024-01-09 [日期]", "B5: 合并标题 [文本] [合并 B5:C5]")) {
            assertTrue(seen.contains(expected), "默认范围读取缺少: " + expected);
        }
    }

    @Test
    void emptyRangeAndInvalidLocationsAreHandled() {
        DocumentReadResult empty = ADAPTER.read(basic, XLS, DocumentReadRequest.range("sheet:旧数据!A20:B25", 500));
        assertTrue(empty.complete());
        assertNull(empty.continuation());
        assertEquals("（该范围内没有非空单元格）", empty.fragments().get(0).body());
        assertTrue(empty.coverage().contains("范围内没有非空单元格"));

        DocumentReadResult single = ADAPTER.read(basic, XLS, DocumentReadRequest.range("sheet:汇总!B1", 500));
        assertEquals("B1: 170 [公式 =SUM(旧数据!B2:B3)，缓存结果来自上次保存，可能失效]", single.fragments().get(0).body());

        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLS, DocumentReadRequest.range("", 1000))).getMessage().contains("location"));
        SprigException missingSheet = assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLS, DocumentReadRequest.range("sheet:不存在!A1:B2", 1000)));
        assertTrue(missingSheet.getMessage().contains("工作表不存在"));
        assertTrue(missingSheet.getMessage().contains("旧数据"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLS, DocumentReadRequest.range("sheet:旧数据!A0:B2", 1000)))
                .getMessage().contains("A0"));
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLS, DocumentReadRequest.continuation("garbage", 1000)))
                .getMessage().contains("cursor"));
        DocumentSearchResult firstHit = ADAPTER.search(basic, XLS, new DocumentSearchRequest("张", "", 1, "", 1000));
        SprigException searchCursor = assertThrows(SprigException.class,
                () -> ADAPTER.read(basic, XLS, DocumentReadRequest.continuation(firstHit.continuation(), 1000)));
        assertTrue(searchCursor.getMessage().contains("检索"));
    }

    @Test
    void longTableReadContinuesByRowAndCharacterBudget() {
        DocumentReadResult first = ADAPTER.read(large, XLS, DocumentReadRequest.range("sheet:长表", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(totalBody(first) <= 500);
        assertTrue(first.coverage().contains("长表!A1:C121"));
        assertTrue(first.coverage().contains("工作表使用范围 A1:C121"));
        assertTrue(first.coverage().contains("未读完"));

        List<DocumentReadResult> batches = continueAll(large, first, 500, 80);
        assertTrue(batches.size() >= 10 && batches.size() <= 40, "长表续读批次数异常: " + batches.size());
        StringBuilder seen = new StringBuilder();
        for (DocumentReadResult batch : batches) {
            assertTrue(totalBody(batch) <= 500, "每批正文不得超过 maxChars");
            assertTrue(batch.coverage().contains("长表!A1:C121"));
            batch.fragments().forEach(f -> seen.append(f.body()).append('\n'));
        }
        DocumentReadResult last = batches.get(batches.size() - 1);
        assertTrue(last.complete());
        assertNull(last.continuation());
        String all = seen.toString();
        for (String expected : List.of("A2: 1 [数字]", "A12: 11 [数字]", "A121: 120 [数字]",
                "C11: 特殊检索词出现在第10行 [文本]", "C111: 特殊检索词出现在第110行 [文本]")) {
            assertTrue(all.contains(expected), "长表续读缺少: " + expected);
        }

        // 显式范围续读：只返回范围内的行
        DocumentReadResult scoped = ADAPTER.read(large, XLS, DocumentReadRequest.range("sheet:长表!A1:C8", 500));
        assertFalse(scoped.complete());
        List<DocumentReadResult> scopedBatches = continueAll(large, scoped, 500, 20);
        String scopedText = String.join("\n", scopedBatches.stream().map(LegacySheetAdapterTest::joinBodies).toList());
        assertTrue(scopedText.contains("A2: 1 [数字]"));
        assertTrue(scopedText.contains("A8: 7 [数字]"));
        assertFalse(scopedText.contains("A9:"));
        assertTrue(scopedBatches.get(scopedBatches.size() - 1).complete());
        assertTrue(scopedBatches.get(0).coverage().contains("长表!A1:C8"));

        DocumentReadResult fits = ADAPTER.read(large, XLS, DocumentReadRequest.range("sheet:长表!A1:C5", 1000));
        assertTrue(fits.complete());
        assertEquals(5, fits.fragments().size());
    }

    // ---------------------------------------------------------------- search

    @Test
    void searchFindsCellsAndFormulaCachesCaseInsensitively() {
        DocumentSearchResult zhang = search(basic, "张", "", 8, "", 3000);
        assertTrue(zhang.complete());
        assertNull(zhang.continuation());
        assertEquals(List.of("sheet:旧数据!A2", "sheet:旧数据!D3"),
                zhang.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals(List.of("单元格", "单元格"), zhang.hits().stream().map(DocumentSearchHit::kind).toList());
        assertTrue(zhang.hits().get(1).excerpt().contains("张三同学"));
        assertTrue(zhang.hits().get(1).excerpt().contains("=A2&\"同学\""));
        assertTrue(zhang.searchedRange().contains("全部 2 张工作表"));
        assertTrue(zhang.searchedRange().contains("旧数据"));
        assertTrue(zhang.searchedRange().contains("汇总"));
        assertTrue(zhang.missing().stream().anyMatch(line -> line.contains("公式缓存值")));

        DocumentSearchResult sum = search(basic, "sum", "", 8, "", 3000);
        assertEquals(List.of("sheet:旧数据!C3", "sheet:汇总!B1"),
                sum.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals(List.of("公式", "公式"), sum.hits().stream().map(DocumentSearchHit::kind).toList());
        assertTrue(sum.hits().get(0).excerpt().contains("170 [公式 =SUM(B2:B3)"));
        assertTrue(sum.hits().get(1).excerpt().contains("=SUM(旧数据!B2:B3)"));
        assertTrue(sum.complete());

        DocumentSearchResult name = search(basic, "旧数据", "", 8, "", 3000);
        assertEquals(List.of("工作表", "公式"), name.hits().stream().map(DocumentSearchHit::kind).toList());
        assertEquals(List.of("sheet:旧数据", "sheet:汇总!B1"),
                name.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(name.hits().get(0).excerpt().contains("工作表「旧数据」"));
    }

    @Test
    void searchLocationRestrictsScopeAndSuppressesSheetNameHit() {
        DocumentSearchResult limited = search(basic, "张", "sheet:旧数据!A1:B2", 8, "", 3000);
        assertEquals(List.of("sheet:旧数据!A2"), limited.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(limited.complete());
        assertTrue(limited.searchedRange().contains("旧数据!A1:B2"));
        assertTrue(limited.searchedRange().contains("全部范围"));

        DocumentSearchResult noName = search(basic, "旧数据", "sheet:旧数据!A1:B2", 8, "", 3000);
        assertTrue(noName.hits().isEmpty());
        assertTrue(noName.complete());
        assertTrue(noName.searchedRange().contains("旧数据!A1:B2"));

        DocumentSearchResult sheetOnly = search(basic, "旧数据", "sheet:旧数据", 8, "", 3000);
        assertTrue(sheetOnly.complete());
        assertEquals(List.of("工作表"), sheetOnly.hits().stream().map(DocumentSearchHit::kind).toList());
        assertEquals("sheet:旧数据", sheetOnly.hits().get(0).location());
        assertTrue(sheetOnly.searchedRange().contains("已搜索工作表 旧数据"));
        DocumentReadResult viaHit = ADAPTER.read(basic, XLS, DocumentReadRequest.range(sheetOnly.hits().get(0).location(), 500));
        assertTrue(viaHit.complete());

        DocumentSearchResult limitedTest = search(basic, "张", "sheet:汇总!A1:B1", 8, "", 3000);
        assertTrue(limitedTest.hits().isEmpty());
        assertTrue(limitedTest.complete());
        assertTrue(limitedTest.searchedRange().contains("汇总!A1:B1"));
    }

    @Test
    void searchHitLimitContinuesThroughRowsWithoutClaimingAbsence() {
        DocumentSearchResult first = search(large, "特殊检索词", "sheet:长表", 1, "", 2000);
        assertEquals(1, first.hits().size());
        assertEquals("sheet:长表!C11", first.hits().get(0).location());
        assertEquals("单元格", first.hits().get(0).kind());
        assertTrue(first.hits().get(0).excerpt().contains("特殊检索词出现在第10行"));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.missing().stream().anyMatch(line -> line.contains("检索尚未完成") && line.contains("不能据此断定")));
        assertTrue(first.searchedRange().contains("长表 第 1–111 行"));
        assertTrue(first.searchedRange().contains("未搜索") || first.searchedRange().contains("尚未扫完"));

        DocumentSearchResult second = search(large, "特殊检索词", "sheet:长表", 1, first.continuation(), 2000);
        assertEquals(1, second.hits().size());
        assertEquals("sheet:长表!C111", second.hits().get(0).location());
        assertTrue(second.hits().get(0).excerpt().contains("特殊检索词出现在第110行"));
        assertTrue(second.complete());
        assertNull(second.continuation());
        assertTrue(second.searchedRange().contains("已搜索工作表 长表（全部非空行）"));

        DocumentSearchResult none = search(large, "不存在的关键词", "", 8, "", 3000);
        assertTrue(none.hits().isEmpty());
        assertTrue(none.complete());
        assertNull(none.continuation());
        assertTrue(none.searchedRange().contains("已搜索全部 2 张工作表"));
        assertTrue(none.missing().stream().noneMatch(line -> line.contains("检索尚未完成")));
    }

    @Test
    void searchRejectsBlankKeywordBadCursorAndWrongLocation() {
        assertTrue(assertThrows(SprigException.class,
                () -> ADAPTER.search(basic, XLS, new DocumentSearchRequest(" ", "", 8, "", 1000)))
                .getMessage().contains("关键词不能为空"));
        assertTrue(assertThrows(SprigException.class,
                () -> search(basic, "张", "", 8, "bad-cursor", 1000)).getMessage().contains("cursor"));
        DocumentSearchResult first = search(basic, "张", "", 1, "", 1000);
        assertTrue(assertThrows(SprigException.class,
                () -> search(basic, "sum", "", 1, first.continuation(), 1000)).getMessage().contains("关键词"));
        assertTrue(assertThrows(SprigException.class,
                () -> search(basic, "张", "page:1", 8, "", 1000)).getMessage().contains("location"));
        assertTrue(assertThrows(SprigException.class,
                () -> search(basic, "张", "sheet:不存在!A1:B2", 8, "", 1000)).getMessage().contains("工作表不存在"));
        // 把读取 cursor 传给检索：必须报 cursor 无效，而不是静默从头检索
        DocumentReadResult readWithCursor = ADAPTER.read(large, XLS, DocumentReadRequest.range("sheet:长表", 500));
        assertNotNull(readWithCursor.continuation());
        assertTrue(assertThrows(SprigException.class,
                () -> search(basic, "张", "", 8, readWithCursor.continuation(), 1000)).getMessage().contains("cursor"));
    }

    // ---------------------------------------------------------------- corrupt / encrypted

    @Test
    void encryptedAndNonOleFilesFailWithActionableMessages() {
        SprigException encryptedError = assertThrows(SprigException.class, () -> ADAPTER.inspect(encrypted, XLS));
        assertTrue(encryptedError.getMessage().contains("已加密"), encryptedError.getMessage());
        assertTrue(encryptedError.getMessage().contains("暂不支持解密读取"), encryptedError.getMessage());
        assertThrows(SprigException.class, () -> ADAPTER.read(encrypted, XLS, DocumentReadRequest.overview(1000)));
        assertThrows(SprigException.class, () -> search(encrypted, "张", "", 8, "", 1000));

        SprigException textError = assertThrows(SprigException.class, () -> ADAPTER.inspect(text, XLS));
        assertTrue(textError.getMessage().contains("不是有效的旧版 XLS"), textError.getMessage());
        assertTrue(textError.getMessage().contains("OLE"));
        assertTrue(assertThrows(SprigException.class, () -> ADAPTER.inspect(zipAsXls, XLS))
                .getMessage().contains("不是有效的旧版 XLS"));
        assertThrows(SprigException.class, () -> ADAPTER.read(text, XLS, DocumentReadRequest.overview(1000)));
    }

    @Test
    void corruptOleAndNonWorkbookOlePreserveUnderlyingCause() {
        SprigException corrupt = assertThrows(SprigException.class, () -> ADAPTER.inspect(corruptOle, XLS));
        assertNotNull(corrupt.getCause(), "损坏的 OLE 应保留底层异常");
        assertTrue(corrupt.getMessage().contains("复合文档") || corrupt.getMessage().contains("无法读取"),
                corrupt.getMessage());

        SprigException notWorkbookError = assertThrows(SprigException.class, () -> ADAPTER.inspect(notWorkbook, XLS));
        assertTrue(notWorkbookError.getMessage().contains("无法解析旧版 XLS"), notWorkbookError.getMessage());
        assertNotNull(notWorkbookError.getCause(), "缺少 Workbook 流的 OLE 应保留 HSSF 异常原因");
        assertThrows(SprigException.class, () -> ADAPTER.read(notWorkbook, XLS, DocumentReadRequest.overview(1000)));
        assertThrows(SprigException.class, () -> search(notWorkbook, "张", "", 8, "", 1000));

        SprigException missing = assertThrows(SprigException.class, () -> ADAPTER.inspect(dir.resolve("nope.xls"), XLS));
        assertTrue(missing.getMessage().contains("文件不存在"));
        assertThrows(SprigException.class, () -> ADAPTER.inspect(null, XLS));
    }

    // ---------------------------------------------------------------- helpers

    private static DocumentSearchResult search(Path file, String keyword, String location, int maxHits,
                                               String cursor, int maxChars) {
        return ADAPTER.search(file, XLS, new DocumentSearchRequest(keyword, location, maxHits, cursor, maxChars));
    }

    private static List<DocumentReadResult> continueAll(Path file, DocumentReadResult first, int maxChars, int maxCalls) {
        List<DocumentReadResult> results = new ArrayList<>();
        results.add(first);
        DocumentReadResult current = first;
        int guard = 1;
        while (current.continuation() != null && guard < maxCalls) {
            current = ADAPTER.read(file, XLS, DocumentReadRequest.continuation(current.continuation(), maxChars));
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
        return result.fragments().stream().mapToInt(f -> f.body().length()).sum();
    }

    private static DocumentFragment fragment(DocumentReadResult result, String location) {
        return result.fragments().stream().filter(f -> f.location().equals(location)).findFirst()
                .orElseThrow(() -> new AssertionError("缺少片段 " + location + "，实际: "
                        + result.fragments().stream().map(DocumentFragment::location).toList()));
    }
}
