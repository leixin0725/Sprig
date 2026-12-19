package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PPTX 检查、概览/范围续读与检索：全部样本由 POI 在 @TempDir 现场生成。 */
class OoxmlSlideAdapterReadTest {

    @TempDir
    Path dir;

    private final OoxmlSlideAdapter adapter = new OoxmlSlideAdapter();
    private static final DocumentFormat PPTX = DocumentFormat.PPTX;

    private Path rich;
    private Path paged;
    private Path manyTitles;

    @BeforeEach
    void setUp() throws IOException {
        rich = dir.resolve("rich.pptx");
        paged = dir.resolve("paged.pptx");
        manyTitles = dir.resolve("many-titles.pptx");
        PptxTestFixtures.createRichDeck(rich);
        PptxTestFixtures.createPagedDeck(paged);
        PptxTestFixtures.createManyTitlesDeck(manyTitles);
    }

    @Test
    void inspectReportsOverviewAndLimitations() {
        DocumentInspection inspection = adapter.inspect(rich, PPTX);
        assertAll(
                () -> assertEquals(PPTX, inspection.format()),
                () -> assertEquals("rich.pptx", inspection.fileName()),
                () -> assertTrue(inspection.sizeBytes() > 0),
                () -> assertEquals(3, inspection.pageCount()),
                () -> assertFalse(inspection.activeContent()),
                () -> assertTrue(inspection.hasTextLayer()),
                () -> assertEquals("slide:1", inspection.defaultLocation()),
                () -> assertTrue(inspection.excerpt().contains("年度总结")),
                () -> assertTrue(inspection.excerpt().length() <= 200),
                () -> assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("复杂效果"))),
                () -> assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("复杂效果"))));
    }

    @Test
    void inspectFlagsMacroActiveXAndEmbeddedContent() throws IOException {
        Path macro = dir.resolve("macro.pptx");
        Path activeX = dir.resolve("activex.pptx");
        Path embedding = dir.resolve("embedding.pptx");
        PptxTestFixtures.writeMacroCopy(rich, macro);
        PptxTestFixtures.writeActiveXCopy(rich, activeX);
        PptxTestFixtures.writeEmbeddingCopy(rich, embedding);
        assertTrue(adapter.inspect(macro, PPTX).activeContent());
        assertTrue(adapter.inspect(activeX, PPTX).activeContent());
        assertTrue(adapter.inspect(embedding, PPTX).activeContent());
        assertFalse(adapter.inspect(rich, PPTX).activeContent());
        assertTrue(adapter.inspect(macro, PPTX).warnings().stream().anyMatch(w -> w.contains("活动内容") && w.contains("宏")));
        DocumentInspection macroInspection = adapter.inspect(macro, PPTX);
        assertFalse(macroInspection.writable());
        assertTrue(macroInspection.missing().stream().anyMatch(m -> m.contains("复杂效果")));
    }

    @Test
    void inspectRejectsEncryptedAndCorruptFiles() throws IOException {
        Path encrypted = dir.resolve("encrypted.pptx");
        PptxTestFixtures.writeFakeEncryptedOle(encrypted);
        SprigException encryptedError = assertThrows(SprigException.class, () -> adapter.inspect(encrypted, PPTX));
        assertTrue(encryptedError.getMessage().contains("已加密"), encryptedError.getMessage());
        assertTrue(encryptedError.getMessage().contains("PPTX"), encryptedError.getMessage());

        Path plainZip = dir.resolve("not-pptx.pptx");
        PptxTestFixtures.writePlainZip(plainZip);
        SprigException zipError = assertThrows(SprigException.class, () -> adapter.inspect(plainZip, PPTX));
        assertTrue(zipError.getMessage().contains("PPTX"), zipError.getMessage());

        Path garbage = dir.resolve("garbage.pptx");
        Files.writeString(garbage, "这不是一个演示文稿");
        SprigException garbageError = assertThrows(SprigException.class, () -> adapter.inspect(garbage, PPTX));
        assertTrue(garbageError.getMessage().contains("PPTX"), garbageError.getMessage());

        Path truncated = dir.resolve("truncated.pptx");
        PptxTestFixtures.writeTruncated(rich, truncated);
        SprigException truncatedError = assertThrows(SprigException.class, () -> adapter.inspect(truncated, PPTX));
        assertFalse(truncatedError.getMessage().isBlank());

        Path missing = dir.resolve("missing.pptx");
        assertThrows(SprigException.class, () -> adapter.inspect(missing, PPTX));
        assertThrows(SprigException.class, () -> adapter.inspect(rich, DocumentFormat.DOCX));
    }

    @Test
    void readOverviewListsSlideCountsAndDefaultLocation() {
        DocumentReadResult result = adapter.read(rich, PPTX, DocumentReadRequest.overview(6000));
        String body = single(result);
        assertAll(
                () -> assertTrue(result.complete()),
                () -> assertNull(result.continuation()),
                () -> assertEquals(1, result.fragments().size()),
                () -> assertTrue(result.coverage().contains("概览")),
                () -> assertTrue(body.contains("演示文稿：rich.pptx")),
                () -> assertTrue(body.contains("幻灯片总数：3")),
                () -> assertTrue(body.contains("默认定位：slide:1")),
                () -> assertTrue(body.contains("[幻灯片 1] 标题：年度总结 | 形状：5 | 备注：有 | 表格：1 | 图表：1 | 图片：1")),
                () -> assertTrue(body.contains("[幻灯片 2] 标题：第二页 · 表格与文本 | 形状：3 | 备注：无 | 表格：0 | 图表：0 | 图片：0")),
                () -> assertTrue(body.length() <= 6000));
    }

    @Test
    void overviewContinuesByCharacterOffsetWhenTooLong() {
        String full = single(adapter.read(manyTitles, PPTX, DocumentReadRequest.overview(6000)));
        assertTrue(full.length() > 500, "14 页概览应超过 500 字符");
        DocumentReadResult first = adapter.read(manyTitles, PPTX, DocumentReadRequest.overview(500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertEquals("overview@500", first.continuation());
        assertTrue(first.fragments().get(0).body().length() <= 500);
        assertTrue(first.missing().stream().anyMatch(m -> m.contains("概览")));
        StringBuilder rebuilt = new StringBuilder(single(first));
        DocumentReadResult current = first;
        int rounds = 0;
        while (!current.complete() && rounds++ < 20) {
            current = adapter.read(manyTitles, PPTX, DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(current.fragments().stream().allMatch(f -> f.body().length() <= 500));
            rebuilt.append(single(current));
        }
        assertTrue(current.complete());
        assertNull(current.continuation());
        assertEquals(full, rebuilt.toString());
        assertTrue(rounds >= 1);
    }

    @Test
    void readRangeOutputsShapesTablePictureChartAndNotes() {
        DocumentReadResult result = adapter.read(rich, PPTX, DocumentReadRequest.range("slides:1-3", 6000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(3, result.fragments().size());
        assertTrue(result.fragments().stream().allMatch(DocumentFragment::complete));
        assertTrue(result.coverage().contains("slides:1-3"));
        String first = result.fragments().get(0).body();
        assertAll(
                () -> assertTrue(first.contains("=== 幻灯片 1 · 年度总结 ===")),
                () -> assertTrue(first.contains("[形状 1 | 标题] 年度总结")),
                () -> assertTrue(first.contains("[形状 2 | 正文] 营收同比增长 20%")),
                () -> assertTrue(first.contains("Alpha 项目按期交付")),
                () -> assertTrue(first.contains("成本保持稳定")),
                () -> assertTrue(first.contains("[形状 3 | 表格] 2 行 × 3 列")),
                () -> assertTrue(first.contains("A1: 项目 | B1: Q1 | C1: Q2")),
                () -> assertTrue(first.contains("A2: 营收 Alpha | B2: 120 | C2: 150")),
                () -> assertTrue(first.contains("[形状 4 | 图片 1] image1.png（PNG，160 × 100 像素；显示 160 × 100 pt）")),
                () -> assertTrue(first.contains("[形状 5 | 图表 1] 标题：季度营收")),
                () -> assertTrue(first.contains("系列 1「营收」：一季度 = 120；二季度 = 150；三季度 = 130")),
                () -> assertTrue(first.contains("系列 2「成本」：一季度 = 80；二季度 = 90.5；三季度 = 85")),
                () -> assertTrue(first.contains("备注：\n第一页备注：Alpha 关键字出现在备注中\n第二行备注")));
        String second = result.fragments().get(1).body();
        assertTrue(second.contains("[形状 1 | 标题] 第二页 · 表格与文本"));
        assertTrue(second.contains("[形状 2 | 正文] Alpha 关键字在正文中\n多段文本示例"));
        assertTrue(second.contains("[形状 3 | 文本] 可替换的原始文本"));
        assertTrue(second.contains("备注：（无）"));
        String third = result.fragments().get(2).body();
        assertTrue(third.contains("[形状 3 | 文本] 旧文本加粗强调"));
        assertTrue(third.contains("[形状 4 | 文本] 第一段 Alpha\n第二段内容"));
        assertTrue(third.contains("[形状 5 | 文本] 短"));
        assertTrue(third.contains("[形状 6 | 组合] 组合内文本 1 段"));
        assertTrue(third.contains("组合内文字 GroupWord"));
        assertTrue(result.missing().isEmpty(), "图表缓存完整时不应报告 missing: " + result.missing());
    }

    @Test
    void readRangeAcceptsFragmentLocationsFromSearchHits() {
        DocumentReadResult notes = adapter.read(rich, PPTX, DocumentReadRequest.range("slide:1!notes", 6000));
        assertEquals(1, notes.fragments().size());
        assertTrue(notes.fragments().get(0).body().contains("年度总结"));
        DocumentReadResult cell = adapter.read(rich, PPTX, DocumentReadRequest.range("slide:1!table:1!B2", 6000));
        assertEquals(1, cell.fragments().size());
        assertTrue(cell.fragments().get(0).body().contains("A2: 营收 Alpha | B2: 120 | C2: 150"));
    }

    @Test
    void readRejectsInvalidLocations() {
        for (String bad : List.of("slide:0", "slide:99", "slides:3-1", "slides:1-9", "page:1", "slide:abc", "slides:99-100")) {
            SprigException error = assertThrows(SprigException.class,
                    () -> adapter.read(rich, PPTX, DocumentReadRequest.range(bad, 6000)), bad);
            assertFalse(error.getMessage().isBlank(), bad);
        }
    }

    @Test
    void longSingleSlideUsesOffsetCursorAndReconstructs() {
        String full = single(adapter.read(paged, PPTX, DocumentReadRequest.range("slide:1", 6000)));
        assertTrue(full.length() > 500, "长页应超过 500 字符");
        DocumentReadResult first = adapter.read(paged, PPTX, DocumentReadRequest.range("slide:1", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().startsWith("slide:1@"), first.continuation());
        assertEquals(1, first.fragments().size());
        assertFalse(first.fragments().get(0).complete());
        assertEquals(500, first.fragments().get(0).body().length());
        assertTrue(first.missing().stream().anyMatch(m -> m.contains("截断")));
        StringBuilder rebuilt = new StringBuilder(single(first));
        DocumentReadResult current = first;
        int rounds = 0;
        while (!current.complete() && rounds++ < 20) {
            int total = current.fragments().stream().mapToInt(f -> f.body().length()).sum();
            assertTrue(total <= 500, "单次返回正文不得超过 maxChars");
            current = adapter.read(paged, PPTX, DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(current.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
            rebuilt.append(single(current));
        }
        assertTrue(current.complete());
        assertNull(current.continuation());
        assertEquals(full, rebuilt.toString());
        assertTrue(rounds >= 1);
    }

    @Test
    void pageBoundaryStopPrefersWholePagesThenContinues() {
        DocumentReadResult first = adapter.read(paged, PPTX, DocumentReadRequest.range("slides:2-5", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().matches("slide:\\d+@0(!\\d+)?"), first.continuation());
        assertFalse(first.fragments().isEmpty());
        assertTrue(first.fragments().stream().allMatch(DocumentFragment::complete), "应停在页边界，不应拆开下一页");
        assertTrue(first.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
        assertTrue(first.missing().stream().anyMatch(m -> m.contains("续")));

        StringBuilder rebuilt = new StringBuilder();
        first.fragments().forEach(f -> rebuilt.append(f.body()));
        DocumentReadResult current = first;
        int rounds = 0;
        while (!current.complete() && rounds++ < 20) {
            current = adapter.read(paged, PPTX, DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(current.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
            current.fragments().forEach(f -> rebuilt.append(f.body()));
        }
        assertTrue(current.complete());
        StringBuilder expected = new StringBuilder();
        adapter.read(paged, PPTX, DocumentReadRequest.range("slides:2-5", 6000)).fragments()
                .forEach(f -> expected.append(f.body()));
        assertEquals(expected.toString(), rebuilt.toString());
        assertTrue(rebuilt.toString().contains("第 2 页标题"));
        assertTrue(rebuilt.toString().contains("第 5 页标题"));
    }

    @Test
    void rangeContinuationNeverSpillsBeyondRequestedRange() {
        DocumentReadResult first = adapter.read(paged, PPTX, DocumentReadRequest.range("slides:1-3", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().startsWith("slide:1@"), first.continuation());
        assertTrue(first.continuation().endsWith("!3"), "多页范围游标应携带结束页: " + first.continuation());
        StringBuilder rebuilt = new StringBuilder(single(first));
        DocumentReadResult current = first;
        int rounds = 0;
        while (!current.complete() && rounds++ < 30) {
            current = adapter.read(paged, PPTX, DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(current.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
            rebuilt.append(single(current));
        }
        assertTrue(current.complete());
        assertNull(current.continuation());
        StringBuilder expected = new StringBuilder();
        adapter.read(paged, PPTX, DocumentReadRequest.range("slides:1-3", 6000)).fragments()
                .forEach(f -> expected.append(f.body()));
        assertEquals(expected.toString(), rebuilt.toString());
        assertTrue(rebuilt.toString().contains("第 3 页标题"));
        assertFalse(rebuilt.toString().contains("第 4 页标题"), "续读不得越过原请求范围");
        assertFalse(rebuilt.toString().contains("第 5 页标题"));
    }

    @Test
    void readRejectsBadContinuationCursors() {
        for (String bad : List.of("", "garbage", "slide:0@0", "slide:99@0", "slide:1@999999", "overview@999999", "slide:1@-1")) {
            assertThrows(SprigException.class,
                    () -> adapter.read(paged, PPTX, new DocumentReadRequest(DocumentReadRequest.Mode.CONTINUE, "", bad, 500)), bad);
        }
    }

    @Test
    void searchIsCaseInsensitiveAndLocatesShapesTablesNotesCharts() {
        DocumentSearchResult result = adapter.search(rich, PPTX,
                new DocumentSearchRequest("ALPHA", "", 20, "", 6000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(List.of("slide:1!shape:2", "slide:1!table:1!A2", "slide:1!notes",
                        "slide:2!shape:2", "slide:3!shape:4"),
                result.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals(List.of("正文", "表格单元格", "备注", "正文", "文本"),
                result.hits().stream().map(DocumentSearchHit::kind).toList());
        assertEquals("年度总结", result.hits().get(0).title());
        assertTrue(result.hits().stream().allMatch(h -> h.excerpt().toLowerCase().contains("alpha")));
        assertEquals("slides:1-3", result.searchedRange());
        assertTrue(result.missing().isEmpty());

        DocumentSearchResult chart = adapter.search(rich, PPTX,
                new DocumentSearchRequest("营收", "slide:1", 20, "", 6000));
        assertTrue(chart.complete());
        assertEquals("slide:1", chart.searchedRange());
        List<String> locations = chart.hits().stream().map(DocumentSearchHit::location).toList();
        assertTrue(locations.contains("slide:1!shape:2"));
        assertTrue(locations.contains("slide:1!table:1!A2"));
        assertTrue(locations.contains("slide:1!chart:1!title"));
        assertTrue(locations.contains("slide:1!chart:1!series:1"));
        assertTrue(chart.hits().stream().filter(h -> h.kind().equals("图表"))
                .anyMatch(h -> h.location().equals("slide:1!chart:1!title") && h.excerpt().contains("季度营收")));

        DocumentSearchResult value = adapter.search(rich, PPTX,
                new DocumentSearchRequest("90.5", "", 20, "", 6000));
        assertEquals(1, value.hits().size());
        assertEquals("slide:1!chart:1!series:2!point:2", value.hits().get(0).location());
        assertEquals("图表", value.hits().get(0).kind());
        assertTrue(value.hits().get(0).excerpt().contains("90.5"));

        DocumentSearchResult limited = adapter.search(rich, PPTX,
                new DocumentSearchRequest("Alpha", "slides:1-2", 20, "", 6000));
        assertEquals(4, limited.hits().size());
        assertTrue(limited.hits().stream().noneMatch(h -> h.location().startsWith("slide:3")));
        assertEquals("slides:1-2", limited.searchedRange());
        assertTrue(limited.complete());

        DocumentSearchResult group = adapter.search(rich, PPTX, new DocumentSearchRequest("groupword", "", 20, "", 6000));
        assertEquals(1, group.hits().size());
        assertEquals("slide:3!shape:6", group.hits().get(0).location());
        assertEquals("组合文本", group.hits().get(0).kind());
    }

    @Test
    void searchRespectsMaxCharsBudgetAndContinues() {
        List<String> fullLocations = collectAllSearchLocations("要点", 20, 6000);
        assertTrue(fullLocations.size() > 20, "样本应有超过 20 个命中以触发续搜");
        List<String> locations = new ArrayList<>();
        DocumentSearchResult current = adapter.search(paged, PPTX, new DocumentSearchRequest("要点", "", 20, "", 500));
        int rounds = 0;
        boolean sawContinuation = false;
        while (true) {
            int excerptChars = current.hits().stream().mapToInt(h -> h.excerpt().length()).sum();
            assertTrue(excerptChars <= 500, "单次检索摘要总字符 " + excerptChars + " 不得超过 maxChars=500");
            locations.addAll(current.hits().stream().map(DocumentSearchHit::location).toList());
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            sawContinuation = true;
            assertNotNull(current.continuation());
            assertTrue(rounds++ < 30);
            current = adapter.search(paged, PPTX, new DocumentSearchRequest("要点", "", 20, current.continuation(), 500));
        }
        assertTrue(sawContinuation, "maxChars=500 时应在返回完所有命中前触发续搜");
        assertEquals(fullLocations, locations);
    }

    private List<String> collectAllSearchLocations(String keyword, int maxHits, int maxChars) {
        List<String> locations = new ArrayList<>();
        DocumentSearchResult current = adapter.search(paged, PPTX, new DocumentSearchRequest(keyword, "", maxHits, "", maxChars));
        int rounds = 0;
        while (true) {
            locations.addAll(current.hits().stream().map(DocumentSearchHit::location).toList());
            if (current.complete()) {
                return locations;
            }
            assertTrue(rounds++ < 50);
            current = adapter.search(paged, PPTX, new DocumentSearchRequest(keyword, "", maxHits, current.continuation(), maxChars));
        }
    }

    @Test
    void searchContinuesUntilAllHitsReturned() {
        DocumentSearchResult full = adapter.search(rich, PPTX, new DocumentSearchRequest("alpha", "", 20, "", 6000));
        assertEquals(5, full.hits().size());
        List<String> locations = new ArrayList<>();
        DocumentSearchResult current = adapter.search(rich, PPTX, new DocumentSearchRequest("alpha", "", 2, "", 6000));
        int rounds = 0;
        while (true) {
            assertTrue(current.hits().size() <= 2);
            locations.addAll(current.hits().stream().map(DocumentSearchHit::location).toList());
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(rounds++ < 10, "续搜应在有限轮次内结束");
            current = adapter.search(rich, PPTX, new DocumentSearchRequest("alpha", "", 2, current.continuation(), 6000));
        }
        assertEquals(full.hits().stream().map(DocumentSearchHit::location).toList(), locations);
        assertTrue(rounds >= 1);
        assertEquals("slides:1-3", current.searchedRange());

        List<String> slideOne = new ArrayList<>();
        DocumentSearchResult one = adapter.search(rich, PPTX, new DocumentSearchRequest("alpha", "slide:1", 1, "", 6000));
        int guard = 0;
        while (true) {
            assertEquals(1, one.hits().size());
            slideOne.add(one.hits().get(0).location());
            if (one.complete()) {
                break;
            }
            assertTrue(guard++ < 10);
            one = adapter.search(rich, PPTX, new DocumentSearchRequest("alpha", "slide:1", 1, one.continuation(), 6000));
        }
        assertEquals(List.of("slide:1!shape:2", "slide:1!table:1!A2", "slide:1!notes"), slideOne);
    }

    @Test
    void searchRejectsInvalidRequestAndCursor() {
        assertThrows(SprigException.class, () -> adapter.search(rich, PPTX, new DocumentSearchRequest("  ", "", 8, "", 500)));
        assertThrows(SprigException.class, () -> adapter.search(rich, PPTX, new DocumentSearchRequest("Alpha", "page:1", 8, "", 500)));
        assertThrows(SprigException.class, () -> adapter.search(rich, PPTX, new DocumentSearchRequest("Alpha", "", 8, "bogus", 500)));
        DocumentSearchResult first = adapter.search(rich, PPTX, new DocumentSearchRequest("Alpha", "slides:1-2", 1, "", 500));
        assertNotNull(first.continuation());
        SprigException mismatch = assertThrows(SprigException.class,
                () -> adapter.search(rich, PPTX, new DocumentSearchRequest("Alpha", "slide:1", 1, first.continuation(), 500)));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
    }

    @Test
    void emptyChartDeckReportsMissingCache() throws IOException {
        Path emptyChart = dir.resolve("empty-chart.pptx");
        PptxTestFixtures.createEmptyChartDeck(emptyChart);
        DocumentInspection inspection = adapter.inspect(emptyChart, PPTX);
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("没有可读的系列数据")));
        DocumentReadResult read = adapter.read(emptyChart, PPTX, DocumentReadRequest.range("slide:1", 6000));
        String body = single(read);
        assertTrue(body.contains("标题：空数据图表"));
        assertTrue(body.contains("没有可读的系列数据"));
        assertTrue(read.missing().stream().anyMatch(m -> m.contains("没有可读的系列数据")));
        DocumentSearchResult search = adapter.search(emptyChart, PPTX, new DocumentSearchRequest("空数据图表", "", 8, "", 6000));
        assertEquals(1, search.hits().size());
        assertEquals("slide:1!chart:1!title", search.hits().get(0).location());
        assertTrue(search.missing().stream().anyMatch(m -> m.contains("没有可读的系列数据")));
    }

    private static String single(DocumentReadResult result) {
        return result.fragments().stream().map(DocumentFragment::body).collect(Collectors.joining());
    }
}
