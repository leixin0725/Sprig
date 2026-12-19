package com.sprig.document.ooxml.word;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DOCX 检索测试：大小写不敏感、段落/表格/页眉/页脚命中可回读、范围限定、命中上限与字符预算的 continuation 分批。
 */
class OoxmlWordSearchTest {

    @TempDir
    Path tempDir;

    private final OoxmlWordAdapter adapter = new OoxmlWordAdapter();

    private DocumentSearchResult search(Path file, String keyword, String location, int maxHits, String cursor, int maxChars) {
        return adapter.search(file, DocumentFormat.DOCX,
                new DocumentSearchRequest(keyword, location, maxHits, cursor, maxChars));
    }

    @Test
    void searchesParagraphsTablesHeadersAndFootersWithReadableLocations() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentSearchResult hello = search(file, "hello", "", 20, "", 6000);
        assertTrue(hello.complete());
        assertNull(hello.continuation());
        assertEquals(3, hello.hits().size(), "大小写不敏感：P2 一处 + P3 两处");
        assertEquals(List.of("paragraph:2", "paragraph:3", "paragraph:3"),
                hello.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(hello.hits().stream().allMatch(hit -> hit.kind().equals("段落")));
        for (DocumentSearchHit hit : hello.hits()) {
            assertTrue(hit.excerpt().toLowerCase().contains("hello"), hit.excerpt());
            assertReadbackContains(file, hit.location(), "hello");
        }
        assertTrue(hello.searchedRange().contains("已搜索完请求范围") && hello.searchedRange().contains("共命中 3 条"),
                hello.searchedRange());
        assertTrue(hello.missing().stream().anyMatch(text -> text.contains("未检索")), hello.missing().toString());

        DocumentSearchResult price = search(file, "80", "", 20, "", 6000);
        assertEquals(2, price.hits().size());
        assertEquals(List.of("paragraph:2", "table:1!B2"),
                price.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals("段落", price.hits().get(0).kind());
        assertEquals("表格", price.hits().get(1).kind());
        assertReadbackContains(file, "table:1!B2", "80");
        assertReadbackContains(file, "paragraph:2", "80");

        DocumentSearchResult header = search(file, "sprig 报告", "", 20, "", 6000);
        assertEquals(1, header.hits().size());
        assertEquals("header:1", header.hits().get(0).location());
        assertEquals("页眉", header.hits().get(0).kind());
        assertEquals(WordTestDocuments.HEADER_TEXT,
                adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range(header.hits().get(0).location(), 6000))
                        .fragments().get(0).body());

        DocumentSearchResult footer = search(file, "内部资料", "", 20, "", 6000);
        assertEquals(1, footer.hits().size());
        assertEquals("footer:1", footer.hits().get(0).location());
        assertEquals("页脚", footer.hits().get(0).kind());

        DocumentSearchResult cell = search(file, "姓名", "", 20, "", 6000);
        assertEquals(1, cell.hits().size());
        assertEquals("table:1!A1", cell.hits().get(0).location());
        assertEquals("表格", cell.hits().get(0).kind());
        assertReadbackContains(file, "table:1!A1", "姓名");

        DocumentSearchResult none = search(file, "完全不存在的关键词xyz", "", 20, "", 6000);
        assertTrue(none.hits().isEmpty());
        assertTrue(none.complete());
        assertNull(none.continuation());
        assertTrue(none.searchedRange().contains("共命中 0 条") && none.searchedRange().contains("未找到"),
                none.searchedRange());
        assertFalse(none.missing().isEmpty());
    }

    @Test
    void scopesSearchToParagraphRangeOrTable() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentSearchResult p23 = search(file, "Hello", "paragraph:2-3", 20, "", 6000);
        assertEquals(List.of("paragraph:2", "paragraph:3", "paragraph:3"),
                p23.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(p23.complete());
        assertTrue(p23.searchedRange().contains("paragraph:2-3"));

        DocumentSearchResult p3 = search(file, "Hello", "paragraph:3", 20, "", 6000);
        assertEquals(2, p3.hits().size());
        assertTrue(p3.hits().stream().allMatch(hit -> hit.location().equals("paragraph:3")));

        DocumentSearchResult p4 = search(file, "Hello", "paragraph:4", 20, "", 6000);
        assertTrue(p4.hits().isEmpty());
        assertTrue(p4.complete(), "限定范围内搜完且无命中时 complete=true");
        assertNull(p4.continuation());

        DocumentSearchResult table = search(file, "80", "table:1", 20, "", 6000);
        assertEquals(1, table.hits().size());
        assertEquals("table:1!B2", table.hits().get(0).location());
        assertTrue(table.complete());

        DocumentSearchResult tableRange = search(file, "80", "table:1!B1:B3", 20, "", 6000);
        assertEquals(List.of("table:1!B2"), tableRange.hits().stream().map(DocumentSearchHit::location).toList());
        DocumentSearchResult tableRangeMiss = search(file, "姓名", "table:1!A2:B2", 20, "", 6000);
        assertTrue(tableRangeMiss.hits().isEmpty());
        assertTrue(tableRangeMiss.complete());

        DocumentSearchResult headerOnly = search(file, "项目报告", "header:1", 20, "", 6000);
        assertTrue(headerOnly.hits().isEmpty(), "header:1 只含页眉文字，不含正文标题");
        assertTrue(headerOnly.complete());

        assertThrows(SprigException.class, () -> search(file, "Hello", "page:1", 20, "", 6000));
        SprigException badTable = assertThrows(SprigException.class, () -> search(file, "Hello", "table:9", 20, "", 6000));
        assertTrue(badTable.getMessage().contains("不存在"));
        SprigException badParagraph = assertThrows(SprigException.class,
                () -> search(file, "Hello", "paragraph:99-100", 20, "", 6000));
        assertTrue(badParagraph.getMessage().contains("超出"));
        assertThrows(SprigException.class, () -> search(file, "Hello", "slide:1", 20, "", 6000));
        assertThrows(SprigException.class, () -> adapter.search(file, DocumentFormat.DOCX,
                new DocumentSearchRequest("  ", "", 20, "", 6000)));
    }

    @Test
    void batchesHitsWithContinuationUntilScopeComplete() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        List<DocumentSearchHit> collected = new ArrayList<>();
        DocumentSearchResult current = search(file, "hello", "", 1, "", 6000);
        int calls = 0;
        while (true) {
            calls++;
            assertTrue(current.hits().size() <= 1);
            collected.addAll(current.hits());
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertFalse(current.hits().isEmpty(), "未搜完且有后续命中时不应返回空批");
            assertNotNull(current.continuation());
            assertTrue(current.searchedRange().contains("尚未搜完") && current.searchedRange().contains("continuation"),
                    current.searchedRange());
            current = search(file, "hello", "", 1, current.continuation(), 6000);
            assertTrue(calls < 10);
        }
        assertEquals(3, calls);
        assertEquals(List.of("paragraph:2", "paragraph:3", "paragraph:3"),
                collected.stream().map(DocumentSearchHit::location).toList());
        assertTrue(current.searchedRange().contains("已搜索完请求范围"));

        // 同一 location 与 cursor 搭配继续；换了不匹配的 location 必须明确报错。
        DocumentSearchResult scoped = search(file, "Hello", "paragraph:2-3", 1, "", 6000);
        assertFalse(scoped.complete());
        assertNotNull(scoped.continuation());
        SprigException mismatch = assertThrows(SprigException.class,
                () -> search(file, "Hello", "paragraph:4-6", 1, scoped.continuation(), 6000));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
        DocumentSearchResult resumed = search(file, "Hello", "paragraph:2-3", 1, scoped.continuation(), 6000);
        assertEquals("paragraph:3", resumed.hits().get(0).location());
        DocumentSearchResult resumed2 = search(file, "Hello", "", 10, resumed.continuation(), 6000);
        assertTrue(resumed2.complete());
        assertEquals(1, resumed2.hits().size());

        assertThrows(SprigException.class, () -> search(file, "Hello", "", 5, "not-a-cursor", 6000));
        assertThrows(SprigException.class, () -> search(file, "Hello", "", 5, "search|all|p:999@0", 6000));
        assertThrows(SprigException.class, () -> search(file, "Hello", "paragraph:2-2", 5,
                "search|paragraph:2-2|p:2@9999", 6000));
    }

    @Test
    void maxHitsAndCharBudgetBothProduceContinuation() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentSearchResult limited = search(file, "Hello", "", 2, "", 6000);
        assertEquals(2, limited.hits().size());
        assertFalse(limited.complete());
        assertNotNull(limited.continuation());
        assertTrue(limited.searchedRange().contains("尚未搜完"));
        DocumentSearchResult rest = search(file, "Hello", "", 20, limited.continuation(), 6000);
        assertTrue(rest.complete());
        assertEquals(1, rest.hits().size());
        assertEquals("paragraph:3", rest.hits().get(0).location());
    }

    @Test
    void searchRespectsCharBudgetAndReassemblesAllHits() throws Exception {
        Path file = WordTestDocuments.longDocument(tempDir, "long-search.docx");
        int expectedHits = WordTestDocuments.LONG_A_REPEAT;
        List<DocumentSearchHit> collected = new ArrayList<>();
        DocumentSearchResult current = search(file, "甲", "paragraph:2", 20, "", 500);
        int calls = 0;
        int firstBatch = -1;
        while (true) {
            calls++;
            int excerptChars = current.hits().stream().mapToInt(hit -> hit.excerpt().length()).sum();
            assertTrue(excerptChars <= 500, "命中摘要总字符必须 <= maxChars，实际 " + excerptChars);
            assertTrue(current.hits().size() <= 20);
            if (firstBatch < 0) {
                firstBatch = current.hits().size();
            }
            collected.addAll(current.hits());
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(current.searchedRange().contains("尚未搜完"));
            current = search(file, "甲", "paragraph:2", 20, current.continuation(), 500);
            assertTrue(calls < 80, "字符预算分批循环异常");
        }
        assertTrue(firstBatch >= 1 && firstBatch < 20, "500 字预算应先被字符预算限制而非命中上限: " + firstBatch);
        assertTrue(calls > 1);
        assertEquals(expectedHits, collected.size(), "续读不得漏掉或重复命中");
        assertTrue(collected.stream().allMatch(hit -> hit.location().equals("paragraph:2")));
        assertTrue(collected.stream().allMatch(hit -> hit.excerpt().contains("甲")));
        assertTrue(current.searchedRange().contains("已搜索完请求范围"));
    }

    @Test
    void mergedCellsSearchedOnlyAtAnchorAndComplexDocumentsExplainBoundaries() throws Exception {
        Path merged = WordTestDocuments.merged(tempDir, "merged.docx");
        DocumentSearchResult crossRow = search(merged, "跨行内容", "", 20, "", 6000);
        assertEquals(1, crossRow.hits().size(), "纵向合并覆盖位置不重复命中");
        assertEquals("table:1!A3", crossRow.hits().get(0).location());
        assertTrue(crossRow.complete());
        assertTrue(crossRow.missing().stream().anyMatch(text -> text.contains("合并单元格")), crossRow.missing().toString());
        DocumentSearchResult headerCell = search(merged, "合并表头", "", 20, "", 6000);
        assertEquals(1, headerCell.hits().size());
        assertEquals("table:1!A1", headerCell.hits().get(0).location());

        Path active = WordTestDocuments.withActiveContent(WordTestDocuments.rich(tempDir, "rich.docx"),
                tempDir.resolve("active-search.docx"));
        DocumentSearchResult activeResult = search(active, "项目", "", 20, "", 6000);
        assertFalse(activeResult.hits().isEmpty());
        assertTrue(activeResult.missing().stream().anyMatch(text -> text.contains("活动内容") || text.contains("宏")),
                activeResult.missing().toString());

        Path revisions = WordTestDocuments.withRevisions(WordTestDocuments.rich(tempDir, "rich.docx"),
                tempDir.resolve("revisions-search.docx"));
        DocumentSearchResult revisionResult = search(revisions, "修订", "", 20, "", 6000);
        assertTrue(revisionResult.missing().stream().anyMatch(text -> text.contains("修订")),
                revisionResult.missing().toString());
    }

    private void assertReadbackContains(Path file, String location, String keyword) {
        DocumentReadResult read = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range(location, 6000));
        String body = read.fragments().stream().map(fragment -> fragment.body()).reduce("", String::concat);
        assertTrue(body.toLowerCase().contains(keyword.toLowerCase()),
                "命中位置 " + location + " 回读应包含关键词，实际: " + body);
    }
}
