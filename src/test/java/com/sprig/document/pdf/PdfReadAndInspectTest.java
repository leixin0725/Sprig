package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfReadAndInspectTest {

    @TempDir
    Path dir;

    private final PdfAdapter adapter = new PdfAdapter();

    @Test
    void inspectAndOverviewExposeMetadataOutlineLabelsAndFirstPages() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        assertEquals(Set.of(DocumentFormat.PDF), adapter.formats());

        DocumentInspection inspection = adapter.inspect(pdf, DocumentFormat.PDF);
        assertEquals(DocumentFormat.PDF, inspection.format());
        assertEquals("book.pdf", inspection.fileName());
        assertEquals(Files.size(pdf), inspection.sizeBytes());
        assertEquals(20, inspection.pageCount());
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertEquals("page:1", inspection.defaultLocation());
        assertTrue(inspection.excerpt().contains("第 1 页 普通章节内容"));
        assertTrue(inspection.excerpt().length() <= 80);
        assertTrue(inspection.warnings().stream().anyMatch(text -> text.contains("印刷页标签")),
                "应提示印刷页标签存在: " + inspection.warnings());
        assertTrue(inspection.missing().isEmpty(), "正常样本不应有 missing: " + inspection.missing());

        DocumentReadResult overview = adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.overview(6000));
        assertEquals(DocumentFormat.PDF, overview.format());
        assertEquals("测试文档：第六章样本", overview.title());
        assertTrue(overview.complete());
        assertNull(overview.continuation());
        assertTrue(overview.coverage().startsWith("物理页 1-3 / 共 20 页"), overview.coverage());
        assertTrue(overview.coverage().contains("印刷页标签 P1-P3"), overview.coverage());
        long totalBody = overview.fragments().stream().mapToLong(fragment -> fragment.body().length()).sum();
        assertTrue(totalBody <= 6000, "正文预算被突破: " + totalBody);
        String combined = overview.fragments().stream().map(DocumentFragment::body).collect(Collectors.joining("\n"));
        assertTrue(combined.contains("PDF 文档概览"));
        assertTrue(combined.contains("文档标题：测试文档：第六章样本"));
        assertTrue(combined.contains("物理页数：20 页"));
        assertTrue(combined.contains("印刷页标签：P1、P2、P3、P4、P5、…、P19、P20"));
        assertTrue(combined.contains("书签目录：4 条"));

        DocumentFragment chapter = overview.fragments().stream()
                .filter(fragment -> "OUTLINE".equals(fragment.extraction())
                        && "page:12".equals(fragment.location())
                        && fragment.body().contains("第六章 结论"))
                .findFirst().orElseThrow(() -> new AssertionError("缺少指向 page:12 的第六章书签片段"));
        assertTrue(chapter.body().contains("page:12"), chapter.body());
        assertTrue(chapter.complete());
        assertTrue(overview.fragments().stream().anyMatch(fragment -> "OUTLINE".equals(fragment.extraction())
                && "page:13".equals(fragment.location()) && fragment.body().contains("6.1 实验数据")));
        assertTrue(overview.fragments().stream().anyMatch(fragment -> "OUTLINE".equals(fragment.extraction())
                && "page:20".equals(fragment.location()) && fragment.body().contains("附录 公式表")));

        List<String> textLayerLocations = overview.fragments().stream()
                .filter(fragment -> "TEXT_LAYER".equals(fragment.extraction()))
                .map(DocumentFragment::location)
                .toList();
        assertEquals(List.of("page:1", "page:2", "page:3"), textLayerLocations);
        assertTrue(combined.contains("第 1 页 普通章节内容"));
        assertTrue(overview.missing().isEmpty(), "正常样本概览不应有 missing: " + overview.missing());
    }

    @Test
    void rangeUsesPhysicalPagesAndPrintedLabels() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentReadResult range = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("pages:12-13", 6000));
        assertTrue(range.complete());
        assertNull(range.continuation());
        assertEquals("物理页 12-13 / 共 20 页；印刷页标签 P12-P13", range.coverage());
        assertEquals(List.of("page:12", "page:13"),
                range.fragments().stream().map(DocumentFragment::location).toList());
        assertTrue(range.fragments().get(0).body().contains("实验数据 第六章 结论 公式"));
        assertTrue(range.fragments().get(1).body().contains("后续正文 实验数据"));
        assertTrue(range.fragments().stream().allMatch(DocumentFragment::complete));
        assertTrue(range.missing().isEmpty());

        DocumentReadResult single = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:12", 6000));
        assertTrue(single.complete());
        assertEquals("物理页 12 / 共 20 页；印刷页标签 P12", single.coverage());
        assertEquals("page:12", single.fragments().get(0).location());
        assertTrue(single.fragments().get(0).body().contains("第六章 结论"));

        DocumentReadResult pagesAlias = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("pages:12", 6000));
        assertEquals("page:12", pagesAlias.fragments().get(0).location());

        // 文档约定的 page:N@offset 可直接从该页字符偏移开始读；后续可继续用返回的 cursor。
        String page12 = PdfTestFixtures.pageTexts(pdf).get(11);
        DocumentReadResult fromOffset = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:12@5", 6000));
        assertTrue(fromOffset.complete());
        assertNull(fromOffset.continuation());
        assertEquals("page:12", fromOffset.fragments().get(0).location());
        assertEquals(page12.substring(5), fromOffset.fragments().get(0).body());
        assertTrue(fromOffset.fragments().get(0).complete());
        SprigException badOffset = assertThrows(SprigException.class, () -> adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:12@9999", 6000)));
        assertTrue(badOffset.getMessage().contains("偏移") || badOffset.getMessage().contains("游标"),
                badOffset.getMessage());
    }

    @Test
    void longPageResumesByCharacterOffsetAndReassemblesExactly() throws Exception {
        Path pdf = PdfTestFixtures.longPagePdf(dir.resolve("long.pdf"));
        String reference = PdfTestFixtures.pageTexts(pdf).get(0);
        assertTrue(reference.length() > 6000, "样本应超过 6000 字: " + reference.length());

        DocumentReadResult first = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:1", 6000));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.continuation().startsWith("page:1@"), first.continuation());
        assertTrue(first.coverage().contains("物理页 1 / 共 1 页"), first.coverage());
        assertTrue(first.coverage().contains("未读完"), first.coverage());
        assertTrue(first.coverage().contains("续读见 continuation"), first.coverage());
        assertEquals(1, first.fragments().size());
        assertFalse(first.fragments().get(0).complete());
        assertTrue(first.fragments().get(0).body().length() <= 6000);
        assertTrue(first.fragments().get(0).body().length() >= 5000, "预算应被充分利用");

        StringBuilder collected = new StringBuilder(first.fragments().get(0).body());
        DocumentReadResult current = first;
        int calls = 1;
        while (current.continuation() != null) {
            current = adapter.read(pdf, DocumentFormat.PDF,
                    DocumentReadRequest.continuation(current.continuation(), 6000));
            calls++;
            assertTrue(calls <= 10, "续读未收敛");
            int bodyChars = current.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
            assertTrue(bodyChars <= 6000, "续读正文超预算: " + bodyChars);
            for (DocumentFragment fragment : current.fragments()) {
                assertEquals("page:1", fragment.location());
                assertEquals("TEXT_LAYER", fragment.extraction());
                collected.append(fragment.body());
            }
            if (current.continuation() != null) {
                assertFalse(current.complete());
                assertTrue(current.coverage().contains("续读见 continuation"), current.coverage());
            }
        }
        assertTrue(calls >= 2);
        assertTrue(current.complete());
        assertNull(current.continuation());
        assertTrue(current.coverage().startsWith("物理页 1 / 共 1 页"), current.coverage());
        assertEquals(reference, collected.toString(), "续读片段拼接后应与整页文字完全一致");
        assertTrue(current.fragments().stream().allMatch(DocumentFragment::complete));
    }

    @Test
    void multiPageRangeHonoursBudgetAndContinuationCoversEveryPage() throws Exception {
        Path pdf = PdfTestFixtures.multiPageLongPdf(dir.resolve("multi.pdf"), 3, 30);
        List<String> pages = PdfTestFixtures.pageTexts(pdf);
        assertTrue(pages.stream().mapToInt(String::length).sum() > 1500);

        DocumentReadResult full = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("pages:1-3", 6000));
        assertTrue(full.complete());
        assertNull(full.continuation());
        assertEquals("物理页 1-3 / 共 3 页", full.coverage());
        assertEquals(List.of("page:1", "page:2", "page:3"),
                full.fragments().stream().map(DocumentFragment::location).toList());
        assertTrue(full.fragments().stream().allMatch(DocumentFragment::complete));
        assertEquals(pages, full.fragments().stream().map(DocumentFragment::body).toList());

        DocumentReadResult current = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("pages:1-3", 500));
        assertFalse(current.complete());
        assertNotNull(current.continuation());
        assertTrue(current.coverage().startsWith("物理页 1-3 / 共 3 页"), current.coverage());
        assertTrue(current.coverage().contains("未读完"), current.coverage());
        assertTrue(current.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum() <= 500);

        List<StringBuilder> collected = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            collected.add(new StringBuilder());
        }
        int calls = 1;
        appendToPages(current, collected);
        while (current.continuation() != null) {
            current = adapter.read(pdf, DocumentFormat.PDF,
                    DocumentReadRequest.continuation(current.continuation(), 500));
            calls++;
            assertTrue(calls <= 20, "多页续读未收敛");
            int bodyChars = current.fragments().stream().mapToInt(fragment -> fragment.body().length()).sum();
            assertTrue(bodyChars <= 500, "续读正文超预算: " + bodyChars);
            appendToPages(current, collected);
        }
        assertTrue(calls >= 2);
        assertTrue(current.complete());
        assertNull(current.continuation());
        for (int page = 0; page < 3; page++) {
            assertEquals(pages.get(page), collected.get(page).toString(), "第 " + (page + 1) + " 页续读拼接不一致");
        }
    }

    private static void appendToPages(DocumentReadResult result, List<StringBuilder> collected) {
        for (DocumentFragment fragment : result.fragments()) {
            int page = Integer.parseInt(fragment.location().substring("page:".length()));
            collected.get(page - 1).append(fragment.body());
        }
    }

    @Test
    void overviewStaysWithinSmallBudgetAndOffersContinuation() throws Exception {
        Path pdf = PdfTestFixtures.longPagePdf(dir.resolve("long.pdf"));
        String reference = PdfTestFixtures.pageTexts(pdf).get(0);

        DocumentReadResult first = adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.overview(500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.coverage().startsWith("物理页 1 / 共 1 页"), first.coverage());
        assertTrue(first.coverage().contains("续读见 continuation"), first.coverage());
        long total = first.fragments().stream().mapToLong(fragment -> fragment.body().length()).sum();
        assertTrue(total <= 500, "概览正文超预算: " + total);
        List<DocumentFragment> textFragments = first.fragments().stream()
                .filter(fragment -> "TEXT_LAYER".equals(fragment.extraction())).toList();
        assertEquals(1, textFragments.size());
        assertFalse(textFragments.get(0).complete());
        StringBuilder collected = new StringBuilder(textFragments.get(0).body());
        DocumentReadResult current = first;
        int calls = 1;
        while (current.continuation() != null) {
            current = adapter.read(pdf, DocumentFormat.PDF,
                    DocumentReadRequest.continuation(current.continuation(), 6000));
            calls++;
            assertTrue(calls <= 10);
            current.fragments().forEach(fragment -> collected.append(fragment.body()));
        }
        assertTrue(current.complete());
        assertEquals(reference, collected.toString());
    }

    @Test
    void scannedPdfReportsNoTextLayerWithoutPretendingToRead() throws Exception {
        Path pdf = PdfTestFixtures.scannedPdf(dir.resolve("scan.pdf"));
        DocumentInspection inspection = adapter.inspect(pdf, DocumentFormat.PDF);
        assertEquals(2, inspection.pageCount());
        assertFalse(inspection.hasTextLayer());
        assertEquals("", inspection.excerpt());
        assertTrue(inspection.missing().stream().anyMatch(text -> text.contains("第 1 页无文字层")),
                inspection.missing().toString());
        assertTrue(inspection.missing().stream().anyMatch(text -> text.contains("visual")),
                "无文字层提示应给出视觉识别入口: " + inspection.missing());
        assertTrue(inspection.warnings().stream().anyMatch(text -> text.contains("扫描") || text.contains("未检测到文字层")),
                inspection.warnings().toString());

        DocumentReadResult range = adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.range("page:2", 6000));
        assertTrue(range.fragments().isEmpty(), "无文字层页不能伪造正文片段");
        assertTrue(range.complete());
        assertNull(range.continuation());
        assertTrue(range.missing().contains("第 2 页无文字层，可用 mode=visual, location=page:2 进一步识别"),
                range.missing().toString());
        assertEquals("物理页 2 / 共 2 页", range.coverage());

        DocumentReadResult overview = adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.overview(6000));
        assertTrue(overview.fragments().stream().noneMatch(fragment -> "TEXT_LAYER".equals(fragment.extraction())));
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("第 1 页无文字层")));
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("前 2 页均无文字层")));
        assertTrue(overview.complete());
        assertEquals("物理页 1-2 / 共 2 页", overview.coverage());
    }

    @Test
    void encryptedPdfIsRejectedWithActionableMessage() throws Exception {
        for (boolean userPassword : new boolean[]{true, false}) {
            Path pdf = PdfTestFixtures.encryptedPdf(
                    dir.resolve(userPassword ? "enc-user.pdf" : "enc-owner.pdf"), userPassword);
            assertEncrypted(() -> adapter.inspect(pdf, DocumentFormat.PDF));
            assertEncrypted(() -> adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.overview(6000)));
            assertEncrypted(() -> adapter.search(pdf, DocumentFormat.PDF,
                    new DocumentSearchRequest("实验", "", 8, "", 6000)));
            assertEncrypted(() -> adapter.renderVisual(pdf, DocumentFormat.PDF, DocumentVisualRequest.parse("page:1")));
            Path temp = PdfTestFixtures.tempOutput(dir, "enc-out-" + userPassword + ".pdf");
            assertEncrypted(() -> adapter.mutate(pdf, temp, DocumentFormat.PDF,
                    PdfTestFixtures.fillRequest(pdf.getFileName().toString(), "", "", null, Map.of("姓名", "张三")),
                    List.of()));
            assertEquals(0L, Files.size(temp), "被拒绝的操作不应写入临时文件");
        }
    }

    private static void assertEncrypted(org.junit.jupiter.api.function.Executable executable) {
        SprigException error = assertThrows(SprigException.class, executable);
        assertTrue(error.getMessage().contains("加密"), "加密错误应明确包含“加密”: " + error.getMessage());
    }

    @Test
    void corruptMagicMissingAndEmptyFilesAreRejectedAsSprigException() throws Exception {
        Path corrupt = PdfTestFixtures.corruptPdf(dir.resolve("corrupt.pdf"));
        SprigException corruptError = assertThrows(SprigException.class, () -> adapter.inspect(corrupt, DocumentFormat.PDF));
        assertTrue(corruptError.getMessage().contains("损坏") || corruptError.getMessage().contains("解析"),
                corruptError.getMessage());
        assertNotNull(corruptError.getCause(), "损坏文件错误应保留 cause");
        assertThrows(SprigException.class, () -> adapter.read(corrupt, DocumentFormat.PDF, DocumentReadRequest.overview(6000)));
        assertThrows(SprigException.class, () -> adapter.search(corrupt, DocumentFormat.PDF,
                new DocumentSearchRequest("实验", "", 8, "", 6000)));
        Path temp = PdfTestFixtures.tempOutput(dir, "corrupt-out.pdf");
        SprigException corruptMutate = assertThrows(SprigException.class, () -> adapter.mutate(corrupt, temp,
                DocumentFormat.PDF, PdfTestFixtures.reorderRequest(corrupt.getFileName().toString(), "", List.of("1")),
                List.of()));
        assertTrue(corruptMutate.getMessage().contains("损坏") || corruptMutate.getMessage().contains("解析"),
                corruptMutate.getMessage());

        Path notPdf = PdfTestFixtures.notPdf(dir.resolve("not-pdf.pdf"));
        SprigException magicError = assertThrows(SprigException.class, () -> adapter.inspect(notPdf, DocumentFormat.PDF));
        assertTrue(magicError.getMessage().contains("不是有效的 PDF") && magicError.getMessage().contains("%PDF-"),
                magicError.getMessage());

        Path empty = PdfTestFixtures.emptyPdf(dir.resolve("empty.pdf"));
        SprigException emptyError = assertThrows(SprigException.class, () -> adapter.inspect(empty, DocumentFormat.PDF));
        assertTrue(emptyError.getMessage().contains("为空"), emptyError.getMessage());

        Path missing = dir.resolve("missing.pdf");
        SprigException missingError = assertThrows(SprigException.class, () -> adapter.inspect(missing, DocumentFormat.PDF));
        assertTrue(missingError.getMessage().contains("不存在"), missingError.getMessage());

        Path valid = PdfTestFixtures.textPdf(dir.resolve("valid.pdf"), "有效", List.of("正文"));
        SprigException formatError = assertThrows(SprigException.class,
                () -> adapter.inspect(valid, DocumentFormat.DOCX));
        assertTrue(formatError.getMessage().contains("PDF"), formatError.getMessage());
        SprigException nullFormat = assertThrows(SprigException.class, () -> adapter.inspect(valid, null));
        assertTrue(nullFormat.getMessage().contains("PDF"), nullFormat.getMessage());
        assertThrows(SprigException.class, () -> adapter.read(valid, DocumentFormat.PDF, null));
        assertThrows(SprigException.class, () -> adapter.search(valid, DocumentFormat.PDF, null));
        assertThrows(SprigException.class, () -> adapter.renderVisual(valid, DocumentFormat.PDF, null));
    }

    @Test
    void signedPdfsAreReadableInspectedWithWarningsButWritesRejected() throws Exception {
        Path signed = PdfTestFixtures.signedPdf(dir.resolve("signed.pdf"));
        DocumentInspection signedInspection = adapter.inspect(signed, DocumentFormat.PDF);
        assertFalse(signedInspection.activeContent());
        assertTrue(signedInspection.hasTextLayer());
        assertTrue(signedInspection.warnings().stream().anyMatch(text -> text.contains("数字签名")),
                signedInspection.warnings().toString());

        DocumentReadResult readable = adapter.read(signed, DocumentFormat.PDF,
                DocumentReadRequest.range("page:1", 6000));
        assertTrue(readable.complete());
        assertTrue(readable.fragments().get(0).body().contains("已签名样本 实验数据"));

        Path signedTemp = PdfTestFixtures.tempOutput(dir, "signed-out.pdf");
        SprigException reorder = assertThrows(SprigException.class, () -> adapter.mutate(signed, signedTemp,
                DocumentFormat.PDF, PdfTestFixtures.reorderRequest("signed.pdf", "", List.of("1")), List.of()));
        assertTrue(reorder.getMessage().contains("签名"), reorder.getMessage());
        SprigException fill = assertThrows(SprigException.class, () -> adapter.mutate(signed, signedTemp,
                DocumentFormat.PDF, PdfTestFixtures.fillRequest("signed.pdf", "", "", null, Map.of("姓名", "张三")),
                List.of()));
        assertTrue(fill.getMessage().contains("签名"), fill.getMessage());
        assertEquals(0L, Files.size(signedTemp), "已签名 PDF 的写入应在落盘前被拒绝");

        Path unsigned = PdfTestFixtures.unsignedSignaturePdf(dir.resolve("unsigned-sig.pdf"));
        DocumentInspection unsignedInspection = adapter.inspect(unsigned, DocumentFormat.PDF);
        assertTrue(unsignedInspection.warnings().stream().anyMatch(text -> text.contains("签名域")),
                unsignedInspection.warnings().toString());
        SprigException unsignedFill = assertThrows(SprigException.class, () -> adapter.mutate(unsigned, signedTemp,
                DocumentFormat.PDF, PdfTestFixtures.fillRequest("unsigned-sig.pdf", "", "", null, Map.of("姓名", "张三")),
                List.of()));
        assertTrue(unsignedFill.getMessage().contains("签名"), unsignedFill.getMessage());
    }

    @Test
    void invalidReadArgumentsAreRejectedAsSprigException() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        for (String location : List.of("", "chapter:1", "page:0", "page:abc", "pages:5-3", "page:21", "pages:19-21")) {
            SprigException error = assertThrows(SprigException.class,
                    () -> adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.range(location, 6000)),
                    "location=" + location);
            assertNotNull(error.getMessage());
            assertFalse(error.getMessage().isBlank());
        }
        SprigException noLocation = assertThrows(SprigException.class, () -> adapter.read(pdf, DocumentFormat.PDF,
                new DocumentReadRequest(DocumentReadRequest.Mode.RANGE, "", "", 6000)));
        assertTrue(noLocation.getMessage().contains("page:N") || noLocation.getMessage().contains("location"),
                noLocation.getMessage());

        SprigException noCursor = assertThrows(SprigException.class, () -> adapter.read(pdf, DocumentFormat.PDF,
                new DocumentReadRequest(DocumentReadRequest.Mode.CONTINUE, "", "", 6000)));
        assertTrue(noCursor.getMessage().contains("continuation"), noCursor.getMessage());
        for (String cursor : List.of("garbage", "page:12", "page:0@0", "page:12@0-99", "page:21@0")) {
            SprigException error = assertThrows(SprigException.class,
                    () -> adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.continuation(cursor, 6000)),
                    "cursor=" + cursor);
            assertTrue(error.getMessage().contains("游标"), error.getMessage());
        }
        SprigException offsetTooLarge = assertThrows(SprigException.class, () -> adapter.read(pdf, DocumentFormat.PDF,
                DocumentReadRequest.continuation("page:12@99999", 6000)));
        assertTrue(offsetTooLarge.getMessage().contains("续读游标已失效"), offsetTooLarge.getMessage());
    }

    @Test
    void outlineProblemsAreToleratedAndReportedInMissing() throws Exception {
        Path pdf = PdfTestFixtures.outlineWithProblemsPdf(dir.resolve("bad-outline.pdf"));
        DocumentReadResult overview = adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.overview(6000));
        assertTrue(overview.complete(), "坏书签应被容错记录，不应让概览失败");
        assertTrue(overview.missing().stream()
                        .anyMatch(text -> text.contains("坏书签") && text.contains("目标页无法解析")),
                overview.missing().toString());
        assertTrue(overview.fragments().stream().anyMatch(fragment -> "OUTLINE".equals(fragment.extraction())
                && "page:1".equals(fragment.location()) && fragment.body().contains("有效书签")));
        assertTrue(overview.fragments().stream().anyMatch(fragment -> "OUTLINE".equals(fragment.extraction())
                && "outline".equals(fragment.location()) && fragment.body().contains("坏书签")
                && fragment.body().contains("目标页无法解析")));
        assertTrue(overview.fragments().stream().anyMatch(fragment -> "TEXT_LAYER".equals(fragment.extraction())
                && fragment.body().contains("有效书签目标")), "坏书签不应阻断正文预览");

        DocumentSearchResult bad = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("坏书签", "", 8, "", 6000));
        assertTrue(bad.hits().isEmpty(), "无法定位的坏书签不应生成 location 命中");
        assertTrue(bad.missing().stream()
                        .anyMatch(text -> text.contains("坏书签") && text.contains("目标页无法解析")),
                bad.missing().toString());
        assertTrue(bad.complete());

        DocumentSearchResult good = adapter.search(pdf, DocumentFormat.PDF,
                new DocumentSearchRequest("有效书签", "", 8, "", 6000));
        assertFalse(good.hits().isEmpty());
        assertEquals("目录书签", good.hits().get(0).kind());
        assertEquals("page:1", good.hits().get(0).location());
        assertEquals("有效书签", good.hits().get(0).title());
    }

    @Test
    void overviewTruncatesLongBookmarkListAndMarksIncomplete() throws Exception {
        Path pdf = PdfTestFixtures.manyBookmarksPdf(dir.resolve("many-bookmarks.pdf"), 100);
        DocumentReadResult overview = adapter.read(pdf, DocumentFormat.PDF, DocumentReadRequest.overview(6000));
        assertFalse(overview.complete(), "书签未列全时不能声称概览完整");
        assertNull(overview.continuation());
        assertTrue(overview.missing().stream()
                        .anyMatch(text -> text.contains("书签目录共 100 条") && text.contains("概览仅列出前")),
                overview.missing().toString());
        long total = overview.fragments().stream().mapToLong(fragment -> fragment.body().length()).sum();
        assertTrue(total <= 6000, "概览正文超预算: " + total);
        long listed = overview.fragments().stream().filter(fragment -> "OUTLINE".equals(fragment.extraction())).count() - 1;
        assertTrue(listed > 0 && listed < 100, "应只列出部分书签: " + listed);
        assertTrue(overview.fragments().stream().anyMatch(fragment -> "TEXT_LAYER".equals(fragment.extraction())
                && fragment.body().contains("多书签样本文本")), "书签截断不应挤掉首几页正文");
    }
}
