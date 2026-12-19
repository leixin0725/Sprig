package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 旧版 PPT 只读适配器：HSLF 现场生成样本覆盖检查、范围续读、检索、备注、坏/加密拒绝与只读边界。 */
class LegacySlideAdapterTest {

    @TempDir
    Path dir;

    private final LegacySlideAdapter adapter = new LegacySlideAdapter();
    private static final DocumentFormat PPT = DocumentFormat.PPT;
    private Path deck;
    private Path paged;

    @BeforeEach
    void setUp() throws IOException {
        deck = dir.resolve("legacy.ppt");
        paged = dir.resolve("legacy-paged.ppt");
        LegacyPptFixtures.createDeck(deck);
        LegacyPptFixtures.createPagedDeck(paged);
    }

    @Test
    void inspectReportsSlidesTextAndLegacyLimitations() {
        DocumentInspection inspection = adapter.inspect(deck, PPT);
        assertAll(
                () -> assertEquals(PPT, inspection.format()),
                () -> assertEquals("legacy.ppt", inspection.fileName()),
                () -> assertTrue(inspection.sizeBytes() > 0),
                () -> assertEquals(3, inspection.pageCount()),
                () -> assertFalse(inspection.activeContent()),
                () -> assertTrue(inspection.hasTextLayer()),
                () -> assertEquals("slide:1", inspection.defaultLocation()),
                () -> assertTrue(inspection.excerpt().contains("旧版标题一")),
                () -> assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("只读"))),
                () -> assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("旧版 PPT 的图表"))));
        assertEquals(List.of(DocumentFormat.PPT), List.copyOf(adapter.formats()));
    }

    @Test
    void inspectFlagsMacrosAndRejectsBadContainers() throws IOException {
        Path macro = dir.resolve("macro.ppt");
        LegacyPptFixtures.writeMacroCopy(deck, macro);
        DocumentInspection macroInspection = adapter.inspect(macro, PPT);
        assertTrue(macroInspection.activeContent());
        assertEquals(3, macroInspection.pageCount());
        assertTrue(macroInspection.warnings().stream().anyMatch(w -> w.contains("宏") || w.contains("活动")));
        assertFalse(macroInspection.writable());
        // 带宏旧版 PPT 仍只读可读，不执行宏；源样本不应被改造成宏文档。
        assertFalse(adapter.inspect(deck, PPT).activeContent());
        DocumentReadResult macroRead = adapter.read(macro, PPT, DocumentReadRequest.overview(6000));
        assertTrue(macroRead.complete());
        assertEquals(1, macroRead.fragments().size());
        assertTrue(single(macroRead).contains("幻灯片总数：3"));

        Path encrypted = dir.resolve("encrypted.ppt");
        LegacyPptFixtures.writeFakeEncryptedOle(encrypted);
        SprigException encryptedError = assertThrows(SprigException.class, () -> adapter.inspect(encrypted, PPT));
        assertTrue(encryptedError.getMessage().contains("已加密"), encryptedError.getMessage());
        assertTrue(assertThrows(SprigException.class, () -> adapter.read(encrypted, PPT, DocumentReadRequest.overview(500)))
                .getMessage().contains("已加密"));

        Path garbage = dir.resolve("garbage.ppt");
        Files.writeString(garbage, "这不是旧版演示文稿");
        SprigException garbageError = assertThrows(SprigException.class, () -> adapter.inspect(garbage, PPT));
        assertTrue(garbageError.getMessage().contains("PPT"), garbageError.getMessage());

        Path zip = dir.resolve("plain.zip.ppt");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("hello.txt"));
            out.write("zip content".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        SprigException zipError = assertThrows(SprigException.class, () -> adapter.inspect(zip, PPT));
        assertTrue(zipError.getMessage().contains("ZIP"), zipError.getMessage());

        Path truncated = dir.resolve("truncated.ppt");
        LegacyPptFixtures.writeTruncated(deck, truncated);
        SprigException truncatedError = assertThrows(SprigException.class, () -> adapter.inspect(truncated, PPT));
        assertFalse(truncatedError.getMessage().isBlank());
        assertThrows(SprigException.class, () -> adapter.inspect(dir.resolve("missing.ppt"), PPT));
        assertThrows(SprigException.class, () -> adapter.inspect(deck, DocumentFormat.PPTX));
    }

    @Test
    void readOverviewAndRangeCoverShapesTablePictureGroup() {
        DocumentReadResult overview = adapter.read(deck, PPT, DocumentReadRequest.overview(6000));
        assertTrue(overview.complete());
        assertNull(overview.continuation());
        String summary = single(overview);
        assertTrue(summary.contains("演示文稿：legacy.ppt"));
        assertTrue(summary.contains("幻灯片总数：3"));
        assertTrue(summary.contains("默认定位：slide:1"));
        assertTrue(summary.contains("[幻灯片 1] 标题：旧版标题一 | 形状：5 | 备注：无 | 表格：1 | 图表：0 | 图片：1"));
        assertTrue(summary.contains("[幻灯片 2] 标题：第二页 · Alpha 检索 | 形状：2 | 备注：无 | 表格：0 | 图表：0 | 图片：0"));
        assertTrue(summary.contains("[幻灯片 3] 标题：第三页 · 空页 | 形状：1 | 备注：无 | 表格：0 | 图表：0 | 图片：0"));

        DocumentReadResult range = adapter.read(deck, PPT, DocumentReadRequest.range("slides:1-3", 6000));
        assertTrue(range.complete());
        assertEquals(3, range.fragments().size());
        assertTrue(range.fragments().stream().allMatch(DocumentFragment::complete));
        assertTrue(range.missing().isEmpty(), range.missing().toString());
        String first = range.fragments().get(0).body();
        assertAll(
                () -> assertTrue(first.contains("=== 幻灯片 1 · 旧版标题一 ===")),
                () -> assertTrue(first.contains("[形状 1 | 标题] 旧版标题一")),
                () -> assertTrue(first.contains("[形状 2 | 文本] 要点一：旧版正文 Alpha")),
                () -> assertTrue(first.contains("要点二：表格与图片")),
                () -> assertTrue(first.contains("[形状 3 | 表格] 2 行 × 3 列")),
                () -> assertTrue(first.contains("A1: 项目 | B1: Q1 | C1: Q2")),
                () -> assertTrue(first.contains("A2: 营收 | B2: 120 | C2: 150")),
                () -> assertTrue(first.contains("[形状 4 | 图片 1] PNG（image/png；160 × 100 像素；显示 160 × 100 pt）")),
                () -> assertTrue(first.contains("[形状 5 | 组合] 组合内文本 1 段")),
                () -> assertTrue(first.contains("组合内文字 GroupWord")),
                () -> assertTrue(first.contains("备注：（无）")));
        String second = range.fragments().get(1).body();
        assertTrue(second.contains("[形状 1 | 标题] 第二页 · Alpha 检索"));
        assertTrue(second.contains("[形状 2 | 文本] Alpha 关键字在第二页正文中\n普通文本段落"));
        String third = range.fragments().get(2).body();
        assertTrue(third.contains("=== 幻灯片 3 · 第三页 · 空页 ==="));

        DocumentReadResult fragment = adapter.read(deck, PPT, DocumentReadRequest.range("slide:1!notes", 6000));
        assertEquals(1, fragment.fragments().size());
        assertTrue(fragment.fragments().get(0).body().contains("旧版标题一"));
    }

    @Test
    void readLongSlideAndPageBoundaryContinuationReconstructContent() {
        String fullLong = single(adapter.read(paged, PPT, DocumentReadRequest.range("slide:1", 6000)));
        assertTrue(fullLong.length() > 500, "旧版长页应超过 500 字符");
        DocumentReadResult first = adapter.read(paged, PPT, DocumentReadRequest.range("slide:1", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().startsWith("slide:1@"), first.continuation());
        assertFalse(first.fragments().get(0).complete());
        assertEquals(500, first.fragments().get(0).body().length());
        assertTrue(first.missing().stream().anyMatch(m -> m.contains("截断")));
        StringBuilder rebuilt = new StringBuilder(single(first));
        DocumentReadResult current = first;
        int rounds = 0;
        while (!current.complete() && rounds++ < 20) {
            assertTrue(current.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
            current = adapter.read(paged, PPT, DocumentReadRequest.continuation(current.continuation(), 500));
            rebuilt.append(single(current));
        }
        assertTrue(current.complete());
        assertNull(current.continuation());
        assertEquals(fullLong, rebuilt.toString());

        DocumentReadResult boundary = adapter.read(paged, PPT, DocumentReadRequest.range("slides:2-4", 500));
        assertFalse(boundary.complete());
        assertNotNull(boundary.continuation());
        assertTrue(boundary.continuation().matches("slide:\\d+@0(!\\d+)?"), boundary.continuation());
        assertTrue(boundary.fragments().stream().allMatch(DocumentFragment::complete));
        assertTrue(boundary.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
        StringBuilder boundaryText = new StringBuilder();
        boundary.fragments().forEach(f -> boundaryText.append(f.body()));
        current = boundary;
        rounds = 0;
        while (!current.complete() && rounds++ < 20) {
            current = adapter.read(paged, PPT, DocumentReadRequest.continuation(current.continuation(), 500));
            current.fragments().forEach(f -> boundaryText.append(f.body()));
        }
        assertTrue(current.complete());
        StringBuilder expected = new StringBuilder();
        adapter.read(paged, PPT, DocumentReadRequest.range("slides:2-4", 6000)).fragments().forEach(f -> expected.append(f.body()));
        assertEquals(expected.toString(), boundaryText.toString());
        assertTrue(boundaryText.toString().contains("旧版第 2 页标题"));
        assertTrue(boundaryText.toString().contains("旧版第 4 页标题"));
    }

    @Test
    void rangeContinuationNeverSpillsBeyondRequestedRange() {
        DocumentReadResult first = adapter.read(paged, PPT, DocumentReadRequest.range("slides:1-3", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().startsWith("slide:1@"), first.continuation());
        assertTrue(first.continuation().endsWith("!3"), "多页范围游标应携带结束页: " + first.continuation());
        StringBuilder rebuilt = new StringBuilder(single(first));
        DocumentReadResult current = first;
        int rounds = 0;
        while (!current.complete() && rounds++ < 30) {
            current = adapter.read(paged, PPT, DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(current.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
            rebuilt.append(single(current));
        }
        assertTrue(current.complete());
        assertNull(current.continuation());
        StringBuilder expected = new StringBuilder();
        adapter.read(paged, PPT, DocumentReadRequest.range("slides:1-3", 6000)).fragments()
                .forEach(f -> expected.append(f.body()));
        assertEquals(expected.toString(), rebuilt.toString());
        assertTrue(rebuilt.toString().contains("旧版第 3 页标题"));
        assertFalse(rebuilt.toString().contains("旧版第 4 页标题"), "续读不得越过原请求范围");
    }

    @Test
    void readRejectsBadLocationsAndCursors() {
        for (String bad : List.of("slide:0", "slide:99", "slides:3-1", "page:1", "slides:abc")) {
            assertThrows(SprigException.class, () -> adapter.read(deck, PPT, DocumentReadRequest.range(bad, 6000)), bad);
        }
        for (String bad : List.of("", "garbage", "slide:0@0", "slide:99@0", "slide:1@999999", "overview@999999")) {
            assertThrows(SprigException.class, () -> adapter.read(deck, PPT,
                    new DocumentReadRequest(DocumentReadRequest.Mode.CONTINUE, "", bad, 500)), bad);
        }
    }

    @Test
    void searchLocatesBodyTitleTableGroupAndContinuation() {
        DocumentSearchResult alpha = adapter.search(deck, PPT, new DocumentSearchRequest("ALPHA", "", 20, "", 6000));
        assertTrue(alpha.complete());
        assertNull(alpha.continuation());
        assertEquals(List.of("slide:1!shape:2", "slide:2!shape:1", "slide:2!shape:2"),
                alpha.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals(List.of("文本", "标题", "文本"), alpha.hits().stream().map(DocumentSearchHit::kind).toList());
        assertEquals("旧版标题一", alpha.hits().get(0).title());
        assertTrue(alpha.hits().stream().allMatch(h -> h.excerpt().toLowerCase().contains("alpha")));
        assertEquals("slides:1-3", alpha.searchedRange());

        DocumentSearchResult group = adapter.search(deck, PPT, new DocumentSearchRequest("groupword", "", 20, "", 6000));
        assertEquals(1, group.hits().size());
        assertEquals("slide:1!shape:5", group.hits().get(0).location());
        assertEquals("组合文本", group.hits().get(0).kind());

        DocumentSearchResult table = adapter.search(deck, PPT, new DocumentSearchRequest("120", "slide:1", 20, "", 6000));
        assertEquals(1, table.hits().size());
        assertEquals("slide:1!table:1!B2", table.hits().get(0).location());
        assertEquals("表格单元格", table.hits().get(0).kind());
        assertEquals("slide:1", table.searchedRange());

        List<String> paginated = new ArrayList<>();
        DocumentSearchResult current = adapter.search(deck, PPT, new DocumentSearchRequest("alpha", "", 1, "", 6000));
        int rounds = 0;
        while (true) {
            assertEquals(1, current.hits().size());
            paginated.add(current.hits().get(0).location());
            if (current.complete()) {
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(rounds++ < 10);
            current = adapter.search(deck, PPT, new DocumentSearchRequest("alpha", "", 1, current.continuation(), 6000));
        }
        assertEquals(alpha.hits().stream().map(DocumentSearchHit::location).toList(), paginated);
        assertTrue(current.complete());
        assertEquals("slides:1-3", current.searchedRange());
    }

    @Test
    void searchRespectsMaxCharsBudgetAndContinues() {
        List<String> fullLocations = collectAllSearchLocations("要点", 20, 6000);
        assertTrue(fullLocations.size() > 20, "样本应有超过 20 个命中以触发续搜");
        List<String> locations = new ArrayList<>();
        DocumentSearchResult current = adapter.search(paged, PPT, new DocumentSearchRequest("要点", "", 20, "", 500));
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
            current = adapter.search(paged, PPT, new DocumentSearchRequest("要点", "", 20, current.continuation(), 500));
        }
        assertTrue(sawContinuation, "maxChars=500 时应在返回完所有命中前触发续搜");
        assertEquals(fullLocations, locations);
    }

    private List<String> collectAllSearchLocations(String keyword, int maxHits, int maxChars) {
        List<String> locations = new ArrayList<>();
        DocumentSearchResult current = adapter.search(paged, PPT, new DocumentSearchRequest(keyword, "", maxHits, "", maxChars));
        int rounds = 0;
        while (true) {
            locations.addAll(current.hits().stream().map(DocumentSearchHit::location).toList());
            if (current.complete()) {
                return locations;
            }
            assertTrue(rounds++ < 50);
            current = adapter.search(paged, PPT, new DocumentSearchRequest(keyword, "", maxHits, current.continuation(), maxChars));
        }
    }

    @Test
    void searchRejectsInvalidRequests() {
        assertThrows(SprigException.class, () -> adapter.search(deck, PPT, new DocumentSearchRequest("  ", "", 8, "", 500)));
        assertThrows(SprigException.class, () -> adapter.search(deck, PPT, new DocumentSearchRequest("Alpha", "page:1", 8, "", 500)));
        assertThrows(SprigException.class, () -> adapter.search(deck, PPT, new DocumentSearchRequest("Alpha", "", 8, "bogus", 500)));
        DocumentSearchResult first = adapter.search(deck, PPT, new DocumentSearchRequest("Alpha", "slides:1-2", 1, "", 500));
        assertNotNull(first.continuation());
        SprigException mismatch = assertThrows(SprigException.class,
                () -> adapter.search(deck, PPT, new DocumentSearchRequest("Alpha", "slide:1", 1, first.continuation(), 500)));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
    }

    @Test
    void embeddedNotesFixtureSupportsNotesReadAndSearch() throws IOException {
        Path notes = dir.resolve("notes.ppt");
        LegacyNotesFixture.writeTo(notes);
        DocumentInspection inspection = adapter.inspect(notes, PPT);
        assertEquals(2, inspection.pageCount());
        assertFalse(inspection.activeContent());
        assertTrue(inspection.excerpt().contains("季度复盘"));

        DocumentReadResult overview = adapter.read(notes, PPT, DocumentReadRequest.overview(6000));
        String summary = single(overview);
        assertTrue(summary.contains("[幻灯片 1] 标题：季度复盘"), summary);
        assertTrue(summary.contains("备注：有"), summary);
        assertTrue(summary.contains("[幻灯片 2] 标题：下一步计划"), summary);
        assertTrue(summary.contains("备注：无"), summary);

        DocumentReadResult slide1 = adapter.read(notes, PPT, DocumentReadRequest.range("slide:1", 6000));
        String body1 = slide1.fragments().get(0).body();
        assertTrue(body1.contains("[形状 1 | 标题] 季度复盘"));
        assertTrue(body1.contains("[形状 2 | 正文] 收入增长 20%"));
        assertTrue(body1.contains("[形状 3 | 表格] 2 行 × 2 列"));
        assertTrue(body1.contains("A1: 项目 | B1: 状态"));
        assertTrue(body1.contains("A2: 交付 | B2: 完成"));
        assertTrue(body1.contains("备注：\n第一页备注：Alpha 关键字"), body1);
        DocumentReadResult slide2 = adapter.read(notes, PPT, DocumentReadRequest.range("slide:2", 6000));
        String body2 = slide2.fragments().get(0).body();
        assertTrue(body2.contains("继续推进 Alpha 项目"));
        assertTrue(body2.contains("备注：（无）"));

        DocumentSearchResult search = adapter.search(notes, PPT, new DocumentSearchRequest("alpha", "", 20, "", 6000));
        assertTrue(search.complete());
        assertEquals(List.of("slide:1!notes", "slide:2!shape:2"),
                search.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals("备注", search.hits().get(0).kind());
        assertTrue(search.hits().get(0).excerpt().contains("第一页备注"));
        assertTrue(search.hits().get(1).excerpt().contains("Alpha 项目"));
    }

    @Test
    void mutateIsReadOnlyAndLeavesFilesUntouched() throws IOException {
        Path out = Files.createFile(dir.resolve("out.ppt"));
        byte[] before = Files.readAllBytes(deck);
        DocumentMutationRequest request = new DocumentMutationRequest("legacy.ppt", "set_shape_text", "", "slide:1!shape:2",
                "要点一：旧版正文 Alpha\n要点二：表格与图片\n要点三：用于搜索定位", "不应写入", null, null, null, null, "", null, false);
        SprigException error = assertThrows(SprigException.class, () -> adapter.mutate(deck, out, PPT, request, List.of()));
        assertEquals("旧版 PPT 首期只读，写入需后续实测", error.getMessage());
        assertEquals(0, Files.size(out));
        assertEquals(before.length, Files.readAllBytes(deck).length);
        SprigException createError = assertThrows(SprigException.class, () -> adapter.mutate(null, out, PPT,
                new DocumentMutationRequest("", "create", "", "", null, "标题", null, null, null, null, "", null, false), List.of()));
        assertTrue(createError.getMessage().contains("只读"));
    }

    private static String single(DocumentReadResult result) {
        return result.fragments().stream().map(DocumentFragment::body).collect(Collectors.joining());
    }
}
