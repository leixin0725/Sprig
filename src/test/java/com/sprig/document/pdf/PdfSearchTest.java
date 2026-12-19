package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfSearchTest {

    @TempDir
    Path dir;

    private final PdfAdapter adapter = new PdfAdapter();

    @Test
    void searchesSixHundredPagePdfAndHitsReadBackNearbyPages() throws Exception {
        Path pdf = PdfTestFixtures.largeSearchPdf(dir.resolve("large.pdf"));
        DocumentSearchResult result = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("第六章", "", 8, "", 6000));
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals("物理页 1-600 / 共 600 页", result.searchedRange());
        assertEquals(List.of("page:12", "page:112", "page:589"),
                result.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(result.hits().stream().allMatch(hit -> "正文".equals(hit.kind())));
        assertTrue(result.hits().stream().allMatch(hit -> hit.excerpt().contains("第六章")));
        assertTrue(result.hits().get(0).title().contains("第 12 页"));
        assertTrue(result.hits().get(1).title().contains("第 112 页"));
        assertTrue(result.missing().isEmpty(), result.missing().toString());

        // 用命中的 location 回读附近数页
        DocumentReadResult nearby12 = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("pages:12-13", 6000));
        assertTrue(nearby12.fragments().get(0).body().contains("第六章 结论"));
        assertEquals("第12页 普通内容 第六章 结论", nearby12.fragments().get(0).body());
        DocumentReadResult nearby112 = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:112", 6000));
        assertTrue(nearby112.fragments().get(0).body().contains("第六章 结论"));
        DocumentReadResult nearby589 = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:589", 6000));
        assertTrue(nearby589.fragments().get(0).body().contains("第六章 结论"));
    }

    @Test
    void bookmarkTitleHitsUseOutlineKindAndPhysicalPageLocation() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentSearchResult chapter = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("第六章", "", 8, "", 6000));
        assertTrue(chapter.complete());
        assertEquals("物理页 1-20 / 共 20 页", chapter.searchedRange());
        assertEquals(2, chapter.hits().size(), chapter.hits().toString());
        DocumentSearchHit outlineHit = chapter.hits().get(0);
        assertEquals("目录书签", outlineHit.kind());
        assertEquals("page:12", outlineHit.location());
        assertEquals("第六章 结论", outlineHit.title());
        assertTrue(outlineHit.excerpt().contains("第六章"));
        DocumentSearchHit bodyHit = chapter.hits().get(1);
        assertEquals("正文", bodyHit.kind());
        assertEquals("page:12", bodyHit.location());
        assertTrue(bodyHit.excerpt().contains("第六章 结论"));
        assertTrue(bodyHit.excerpt().contains("实验数据"));

        DocumentReadResult readBack = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range(outlineHit.location(), 6000));
        assertTrue(readBack.fragments().get(0).body().contains("第六章 结论"));

        DocumentSearchResult data = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验数据", "", 8, "", 6000));
        assertTrue(data.complete());
        assertEquals(3, data.hits().size(), data.hits().toString());
        DocumentSearchHit childBookmark = data.hits().get(0);
        assertEquals("目录书签", childBookmark.kind());
        assertEquals("page:13", childBookmark.location());
        assertEquals("6.1 实验数据", childBookmark.title());
        assertEquals(List.of("page:12", "page:13"), data.hits().subList(1, 3).stream()
                .map(DocumentSearchHit::location).toList());
        assertTrue(data.hits().subList(1, 3).stream().allMatch(hit -> "正文".equals(hit.kind())));
    }

    @Test
    void locationRestrictsSearchRangeAndCaseIsIgnored() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentSearchResult page13 = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验数据", "page:13", 8, "", 6000));
        assertTrue(page13.complete());
        assertEquals("物理页 13 / 共 20 页", page13.searchedRange());
        assertEquals(2, page13.hits().size(), page13.hits().toString());
        assertTrue(page13.hits().stream().allMatch(hit -> "page:13".equals(hit.location())));
        assertEquals("目录书签", page13.hits().get(0).kind());
        assertEquals("正文", page13.hits().get(1).kind());

        DocumentSearchResult none = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验数据", "pages:2-11", 8, "", 6000));
        assertTrue(none.hits().isEmpty());
        assertTrue(none.complete());
        assertNull(none.continuation());
        assertEquals("物理页 2-11 / 共 20 页", none.searchedRange());

        DocumentSearchResult chapterOnly = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("第六章", "page:12", 8, "", 6000));
        assertEquals("物理页 12 / 共 20 页", chapterOnly.searchedRange());
        assertEquals(2, chapterOnly.hits().size());

        Path mixed = PdfTestFixtures.textPdf(dir.resolve("mixed.pdf"), "大小写样本",
                List.of("Alpha Beta gamma", "第二页 实验数据", "Formula E=mc2"));
        DocumentSearchResult lower = adapter.search(mixed, DocumentFormat.PDF,
                new DocumentSearchRequest("alpha", "", 8, "", 6000));
        assertEquals(1, lower.hits().size());
        assertEquals("page:1", lower.hits().get(0).location());
        assertTrue(lower.hits().get(0).excerpt().contains("Alpha"));
        assertEquals("正文", lower.hits().get(0).kind());

        DocumentSearchResult upper = adapter.search(mixed, DocumentFormat.PDF,
                new DocumentSearchRequest("FORMULA", "", 8, "", 6000));
        assertEquals(1, upper.hits().size());
        assertEquals("page:3", upper.hits().get(0).location());
        assertTrue(upper.hits().get(0).excerpt().contains("Formula"));

        DocumentSearchResult chinese = adapter.search(mixed, DocumentFormat.PDF,
                new DocumentSearchRequest("实验", "", 8, "", 6000));
        assertEquals("page:2", chinese.hits().get(0).location());
        assertEquals("物理页 1-3 / 共 3 页", chinese.searchedRange());

        DocumentSearchResult absent = adapter.search(mixed, DocumentFormat.PDF,
                new DocumentSearchRequest("不存在的词", "", 8, "", 6000));
        assertTrue(absent.hits().isEmpty());
        assertTrue(absent.complete());
        assertNull(absent.continuation());
    }

    @Test
    void maxHitsTruncationReturnsContinuationUntilAllHitsCollected() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentSearchResult all = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验数据", "", 20, "", 6000));
        List<String> expectedKeys = all.hits().stream().map(hit -> hit.kind() + "|" + hit.location()).toList();
        assertEquals(3, expectedKeys.size());

        List<String> collected = new ArrayList<>();
        DocumentSearchResult current = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验数据", "", 1, "", 6000));
        int calls = 1;
        assertFalse(current.complete());
        assertNotNull(current.continuation());
        assertTrue(current.continuation().startsWith("search:1-20@"), current.continuation());
        assertEquals("物理页 1-20 / 共 20 页", current.searchedRange());
        while (true) {
            assertEquals(1, current.hits().size(), "每次 maxHits=1 应只返回一条");
            DocumentSearchHit hit = current.hits().get(0);
            collected.add(hit.kind() + "|" + hit.location());
            if (current.continuation() == null) {
                break;
            }
            assertFalse(current.complete(), "还有 continuation 时 complete 必须为 false");
            assertTrue(current.searchedRange().startsWith("物理页 1-20 / 共 20 页"));
            current = adapter.search(pdf, DocumentFormat.PDF,
                    new DocumentSearchRequest("实验数据", "", 1, current.continuation(), 6000));
            calls++;
            assertTrue(calls <= 10, "检索续读未收敛");
        }
        assertTrue(current.complete());
        assertNull(current.continuation());
        assertEquals(expectedKeys, collected);

        SprigException mismatch = assertThrows(SprigException.class, () -> adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验数据", "pages:1-10", 1,
                        "search:1-20@1", 6000)));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
    }

    @Test
    void maxCharsBudgetTruncatesExcerptsAndContinues() throws Exception {
        List<String> pages = IntStream.rangeClosed(1, 10)
                .mapToObj(page -> "第" + page + "页 " + "前缀内容".repeat(20) + "重复关键词" + "后缀内容".repeat(20))
                .toList();
        Path pdf = PdfTestFixtures.textPdf(dir.resolve("repeat.pdf"), "重复关键词样本", pages);

        DocumentSearchResult first = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("重复关键词", "", 20, "", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.hits().size() < 10, "500 字预算不应容纳 10 条 80 字摘录: " + first.hits().size());
        assertTrue(first.hits().stream().mapToInt(hit -> hit.excerpt().length()).sum() <= 500);
        assertTrue(first.hits().stream().allMatch(hit -> hit.excerpt().contains("重复关键词")));

        List<String> locations = new ArrayList<>();
        locations.addAll(first.hits().stream().map(DocumentSearchHit::location).toList());
        DocumentSearchResult current = first;
        int calls = 1;
        while (current.continuation() != null) {
            current = adapter.search(pdf, DocumentFormat.PDF,
                    new DocumentSearchRequest("重复关键词", "", 20, current.continuation(), 500));
            calls++;
            assertTrue(calls <= 6, "按 maxChars 分批应很快收敛");
            assertTrue(current.hits().stream().mapToInt(hit -> hit.excerpt().length()).sum() <= 500);
            locations.addAll(current.hits().stream().map(DocumentSearchHit::location).toList());
            if (current.continuation() == null) {
                assertTrue(current.complete());
            }
        }
        assertTrue(current.complete());
        assertEquals(IntStream.rangeClosed(1, 10).mapToObj(page -> "page:" + page).toList(), locations);
        assertEquals("物理页 1-10 / 共 10 页", current.searchedRange());
    }

    @Test
    void scannedPdfSearchReportsMissingTextLayer() throws Exception {
        Path pdf = PdfTestFixtures.scannedPdf(dir.resolve("scan.pdf"));
        DocumentSearchResult result = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("实验", "", 8, "", 6000));
        assertTrue(result.hits().isEmpty());
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals("物理页 1-2 / 共 2 页", result.searchedRange());
        assertTrue(result.missing().stream().anyMatch(text -> text.contains("无文字层")),
                result.missing().toString());
        assertTrue(result.missing().stream().anyMatch(text -> text.contains("visual") || text.contains("扫描")),
                result.missing().toString());
    }

    @Test
    void invalidSearchArgumentsAreRejected() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        SprigException blank = assertThrows(SprigException.class, () -> adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("   ", "", 8, "", 6000)));
        assertTrue(blank.getMessage().contains("关键词"), blank.getMessage());

        for (String location : List.of("chapter:1", "page:0", "pages:5-3", "page:21", "pages:19-21")) {
            SprigException error = assertThrows(SprigException.class, () -> adapter.search(pdf, DocumentFormat.PDF,
                    new DocumentSearchRequest("第六章", location, 8, "", 6000)), "location=" + location);
            assertNotNull(error.getMessage());
        }
        for (String cursor : List.of("garbage", "search:1-20", "search:0-20@0", "search:1-99@0")) {
            SprigException error = assertThrows(SprigException.class, () -> adapter.search(pdf, DocumentFormat.PDF,
                    new DocumentSearchRequest("第六章", "", 8, cursor, 6000)), "cursor=" + cursor);
            assertTrue(error.getMessage().contains("游标"), error.getMessage());
        }
        SprigException stale = assertThrows(SprigException.class, () -> adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("第六章", "", 8, "search:1-20@99", 6000)));
        assertTrue(stale.getMessage().contains("游标已失效"), stale.getMessage());
        assertTrue("目录书签".toLowerCase(Locale.ROOT).contains("目录"));
    }
}
