package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfCreateAndPageOpsTest {

    @TempDir
    Path dir;

    private final PdfAdapter adapter = new PdfAdapter();

    @Test
    void createChineseTextPdfEmbedsSubsetFontAndCanBeExtractedAgain() throws Exception {
        String text = "实验数据\n\n"
                + "第一段：本报告记录第十二页的公式与实验数据，用于验证中文可被重新抽取。\n"
                + "第二行：公式说明与数据核对。\n\n"
                + "第十二页\n"
                + "结尾：实验数据核对完成。";
        Path temp = PdfTestFixtures.tempOutput(dir, "created.pdf");
        DocumentMutationDraft draft = adapter.mutate(null, temp, DocumentFormat.PDF,
                PdfTestFixtures.createRequest("files/实验报告.pdf", "实验数据报告", text), List.of());
        assertTrue(draft.summary().contains("新建 PDF"), draft.summary());
        assertTrue(draft.summary().contains("files/实验报告.pdf"), draft.summary());
        assertTrue(draft.summary().contains("实验数据报告"), draft.summary());
        assertFalse(draft.warnings().isEmpty(), "新建应记录纯文本排版的保真限制");
        assertTrue(draft.invariants().stream().anyMatch(item -> item.contains("重新打开核对")),
                draft.invariants().toString());
        assertTrue(Files.size(temp) > 0);
        assertTrue(Files.size(temp) < 1_000_000, "应使用子集字体而不是整份 2.5MB 字体: " + Files.size(temp));

        List<String> pages = PdfTestFixtures.pageTexts(temp);
        assertEquals(1, pages.size());
        String extracted = pages.get(0);
        assertTrue(extracted.contains("实验数据报告"));
        assertTrue(extracted.contains("实验数据"));
        assertTrue(extracted.contains("第十二页"));
        assertTrue(extracted.contains("公式"));
        assertEquals(PdfTestFixtures.withoutWhitespace("实验数据报告" + text),
                PdfTestFixtures.withoutWhitespace(extracted), "重建文字应包含标题与全部正文");

        try (PDDocument document = Loader.loadPDF(temp.toFile())) {
            assertEquals(1, document.getNumberOfPages());
            assertEquals("实验数据报告", document.getDocumentInformation().getTitle());
            List<String> embedded = new ArrayList<>();
            for (PDPage page : document.getPages()) {
                PDResources resources = page.getResources();
                assertNotNull(resources);
                for (COSName name : resources.getFontNames()) {
                    PDFont font = resources.getFont(name);
                    if (font.getName() != null && font.getName().contains("SprigSC400") && font.isEmbedded()) {
                        embedded.add(font.getName());
                    }
                }
            }
            assertFalse(embedded.isEmpty(), "应检测到已嵌入的 SprigSC400 字体");
            assertTrue(embedded.get(0).contains("+"), "嵌入字体应为子集名称（AAAAAA+SprigSC400）: " + embedded);
        }

        DocumentInspection inspection = adapter.inspect(temp, DocumentFormat.PDF);
        assertEquals(1, inspection.pageCount());
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertTrue(inspection.excerpt().contains("实验数据报告"));
        assertTrue(inspection.missing().isEmpty(), inspection.missing().toString());

        DocumentReadResult overview = adapter.read(temp, DocumentFormat.PDF, DocumentReadRequest.overview(6000));
        assertEquals("实验数据报告", overview.title());
        assertTrue(overview.complete());
        assertEquals("物理页 1 / 共 1 页", overview.coverage());
        String overviewText = overview.fragments().stream().map(fragment -> fragment.body()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(overviewText.contains("文档标题：实验数据报告"));
        assertTrue(overviewText.contains("实验数据"));

        DocumentReadResult range = adapter.read(temp, DocumentFormat.PDF,
                DocumentReadRequest.range("page:1", 6000));
        assertTrue(range.complete());
        assertTrue(range.fragments().get(0).body().contains("第十二页"));
        assertTrue(range.fragments().get(0).body().contains("实验数据"));
    }

    @Test
    void createLongTextProducesMultipleA4PagesWithoutLosingCharacters() throws Exception {
        StringBuilder text = new StringBuilder();
        for (int index = 1; index <= 80; index++) {
            if (index > 1) {
                text.append("\n\n");
            }
            text.append("第 ").append(index).append(" 段：")
                    .append("实验数据与公式说明用于验证自动折行和分页。".repeat(3));
        }
        Path temp = PdfTestFixtures.tempOutput(dir, "multi-created.pdf");
        DocumentMutationDraft draft = adapter.mutate(null, temp, DocumentFormat.PDF,
                PdfTestFixtures.createRequest("files/长文.pdf", null, text.toString()), List.of());
        assertFalse(draft.summary().contains("标题"), "没有 title 时摘要不应出现标题: " + draft.summary());
        List<String> pages = PdfTestFixtures.pageTexts(temp);
        assertTrue(pages.size() >= 3, "长文应自动分成多页 A4，实际 " + pages.size() + " 页");
        assertTrue(pages.stream().allMatch(page -> !page.isBlank()), "自动分页不应产生空白页");
        String extracted = PdfTestFixtures.allText(temp);
        assertEquals(PdfTestFixtures.withoutWhitespace(text.toString()),
                PdfTestFixtures.withoutWhitespace(extracted), "分页与折行后文字不应丢失或重复");
        assertTrue(extracted.contains("实验数据"));
        assertTrue(extracted.contains("公式"));

        DocumentReadResult overview = adapter.read(temp, DocumentFormat.PDF, DocumentReadRequest.overview(6000));
        assertTrue(overview.complete());
        assertTrue(overview.coverage().startsWith("物理页 1-3 / 共 " + pages.size() + " 页"), overview.coverage());
        assertEquals(4, overview.fragments().size(), "概览头部 + 前 3 页正文");
    }

    @Test
    void createRejectsMissingGlyphsBlankAndControlCharactersBeforeWriting() throws Exception {
        Path temp = PdfTestFixtures.tempOutput(dir, "rejected.pdf");
        SprigException missing = assertThrows(SprigException.class, () -> adapter.mutate(null, temp,
                DocumentFormat.PDF, PdfTestFixtures.createRequest("files/a.pdf", "标题", "实验数据 😀 结尾"), List.of()));
        assertTrue(missing.getMessage().contains("缺字"), missing.getMessage());
        assertTrue(missing.getMessage().contains("U+1F600"), missing.getMessage());
        assertEquals(0L, Files.size(temp), "缺字失败不应写出半成品");

        SprigException titleMissing = assertThrows(SprigException.class, () -> adapter.mutate(null, temp,
                DocumentFormat.PDF, PdfTestFixtures.createRequest("files/a.pdf", "标题✓", "正文实验数据"), List.of()));
        assertTrue(titleMissing.getMessage().contains("缺字"), titleMissing.getMessage());
        assertTrue(titleMissing.getMessage().contains("U+2713"), titleMissing.getMessage());
        assertEquals(0L, Files.size(temp));

        SprigException blank = assertThrows(SprigException.class, () -> adapter.mutate(null, temp,
                DocumentFormat.PDF, PdfTestFixtures.createRequest("files/a.pdf", null, "   \n  "), List.of()));
        assertTrue(blank.getMessage().contains("非空"), blank.getMessage());
        SprigException nullText = assertThrows(SprigException.class, () -> adapter.mutate(null, temp,
                DocumentFormat.PDF, PdfTestFixtures.createRequest("files/a.pdf", null, null), List.of()));
        assertTrue(nullText.getMessage().contains("非空"), nullText.getMessage());
        SprigException control = assertThrows(SprigException.class, () -> adapter.mutate(null, temp,
                DocumentFormat.PDF, PdfTestFixtures.createRequest("files/a.pdf", null, "实验\u0007数据"), List.of()));
        assertTrue(control.getMessage().contains("控制字符"), control.getMessage());
        assertEquals(0L, Files.size(temp));
    }

    @Test
    void extractPagesWritesSelectedOrderAndLeavesSourceUntouched() throws Exception {
        Path source = PdfTestFixtures.textPdf(dir.resolve("source.pdf"), "五页文档",
                List.of("第一页 甲", "第二页 乙", "第三页 丙", "第四页 丁", "第五页 戊"));
        byte[] before = Files.readAllBytes(source);
        List<String> sourceTexts = PdfTestFixtures.pageTexts(source);
        Path temp = PdfTestFixtures.tempOutput(dir, "extracted.pdf");

        DocumentMutationDraft draft = adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of("3", "1-2")), List.of());
        assertEquals("第 3、1-2 页提取到 files/提取.pdf，共 3 页", draft.summary());
        assertFalse(draft.warnings().isEmpty());
        assertTrue(draft.invariants().stream().anyMatch(item -> item.contains("重新打开核对")),
                draft.invariants().toString());
        assertTrue(draft.invariants().stream().anyMatch(item -> item.contains("第 3、1-2 页")),
                draft.invariants().toString());

        assertEquals(List.of(sourceTexts.get(2), sourceTexts.get(0), sourceTexts.get(1)),
                PdfTestFixtures.pageTexts(temp));
        assertArrayEquals(before, Files.readAllBytes(source), "source 不应被改动");
        assertEquals(5, PdfTestFixtures.pageTexts(source).size());
        assertEquals("五页文档", adapter.read(temp, DocumentFormat.PDF, DocumentReadRequest.overview(6000)).title());
        assertTrue(adapter.read(temp, DocumentFormat.PDF, DocumentReadRequest.range("page:1", 6000))
                .fragments().get(0).body().contains("第三页 丙"));
    }

    @Test
    void extractPagesRejectsInvalidPagesAndTargetsWithoutWriting() throws Exception {
        Path source = PdfTestFixtures.textPdf(dir.resolve("source.pdf"), "五页文档",
                List.of("第一页 甲", "第二页 乙", "第三页 丙", "第四页 丁", "第五页 戊"));
        byte[] before = Files.readAllBytes(source);
        Path temp = PdfTestFixtures.tempOutput(dir, "bad-extract.pdf");

        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "", List.of("1")), List.of()), "targetPath");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "source.pdf", List.of("1")), List.of()), "targetPath");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.txt", List.of("1")), List.of()), ".pdf");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of()), List.of()), "pages");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of("0")), List.of()), "从 1 开始");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of("1-9")), List.of()), "超出文档范围");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of("1", "1")), List.of()), "重复");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of("abc")), List.of()), "无法识别");
        assertThrows(SprigException.class, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.extractRequest("source.pdf", "files/提取.pdf", List.of("5-3")), List.of()));
        assertArrayEquals(before, Files.readAllBytes(source));
    }

    @Test
    void mergePagesConcatenatesCurrentThenResolvedSourcesInOrder() throws Exception {
        Path first = PdfTestFixtures.textPdf(dir.resolve("A.pdf"), "当前文档", List.of("甲一", "甲二"));
        Path second = PdfTestFixtures.textPdf(dir.resolve("B.pdf"), "来源乙", List.of("乙一"));
        Path third = PdfTestFixtures.textPdf(dir.resolve("C.pdf"), "来源丙", List.of("丙一", "丙二", "丙三"));
        byte[] beforeA = Files.readAllBytes(first);
        byte[] beforeB = Files.readAllBytes(second);
        byte[] beforeC = Files.readAllBytes(third);
        Path temp = PdfTestFixtures.tempOutput(dir, "merged.pdf");

        DocumentMutationDraft draft = adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of("B.pdf", "C.pdf")),
                List.of(second, third));
        assertTrue(draft.summary().contains("合并 3 个 PDF"), draft.summary());
        assertTrue(draft.summary().contains("files/合并.pdf"), draft.summary());
        assertTrue(draft.summary().contains("共 6 页"), draft.summary());
        assertTrue(draft.summary().contains("当前文件 2 页"), draft.summary());
        assertTrue(draft.summary().contains("2 个来源共 4 页"), draft.summary());
        assertFalse(draft.warnings().isEmpty());
        assertTrue(draft.invariants().stream().anyMatch(item -> item.contains("重新打开核对")),
                draft.invariants().toString());

        assertEquals(List.of("甲一", "甲二", "乙一", "丙一", "丙二", "丙三"), PdfTestFixtures.pageTexts(temp));
        assertEquals("当前文档", adapter.read(temp, DocumentFormat.PDF, DocumentReadRequest.overview(6000)).title());
        assertArrayEquals(beforeA, Files.readAllBytes(first));
        assertArrayEquals(beforeB, Files.readAllBytes(second));
        assertArrayEquals(beforeC, Files.readAllBytes(third));
    }

    @Test
    void mergePagesValidatesSourcesAndTarget() throws Exception {
        Path first = PdfTestFixtures.textPdf(dir.resolve("A.pdf"), "当前文档", List.of("甲一", "甲二"));
        Path second = PdfTestFixtures.textPdf(dir.resolve("B.pdf"), "来源乙", List.of("乙一"));
        Path temp = PdfTestFixtures.tempOutput(dir, "bad-merge.pdf");

        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of()), List.of()), "sourcePaths");
        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of("B.pdf")),
                List.of(second, second)), "不一致");
        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "", List.of("B.pdf")), List.of(second)), "targetPath");
        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "A.pdf", List.of("B.pdf")), List.of(second)), "targetPath");

        Path signed = PdfTestFixtures.signedPdf(dir.resolve("signed-b.pdf"));
        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of("signed-b.pdf")), List.of(signed)),
                "签名");
        Path encrypted = PdfTestFixtures.encryptedPdf(dir.resolve("enc-b.pdf"), false);
        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of("enc-b.pdf")), List.of(encrypted)),
                "加密");
        Path corrupt = PdfTestFixtures.corruptPdf(dir.resolve("corrupt-b.pdf"));
        assertRejected(temp, () -> adapter.mutate(first, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of("corrupt-b.pdf")), List.of(corrupt)),
                "损坏");
        assertThrows(SprigException.class, () -> adapter.mutate(null, temp, DocumentFormat.PDF,
                PdfTestFixtures.mergeRequest("A.pdf", "files/合并.pdf", List.of("B.pdf")), List.of(second)));
    }

    @Test
    void reorderPagesSupportsInPlaceAndSaveAsAndVerifiesCoverage() throws Exception {
        Path source = PdfTestFixtures.textPdf(dir.resolve("four.pdf"), "四页文档",
                List.of("页一", "页二", "页三", "页四"));
        byte[] before = Files.readAllBytes(source);

        Path inPlaceTemp = PdfTestFixtures.tempOutput(dir, "reordered.pdf");
        DocumentMutationDraft inPlace = adapter.mutate(source, inPlaceTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "", List.of("4", "2-3", "1")), List.of());
        assertEquals("PDF 页序已重排为 4、2-3、1，并写回 four.pdf，共 4 页", inPlace.summary());
        assertFalse(inPlace.warnings().isEmpty());
        assertTrue(inPlace.invariants().stream().anyMatch(item -> item.contains("重新打开核对")),
                inPlace.invariants().toString());
        assertEquals(List.of("页四", "页二", "页三", "页一"), PdfTestFixtures.pageTexts(inPlaceTemp));
        assertEquals("四页文档", adapter.read(inPlaceTemp, DocumentFormat.PDF, DocumentReadRequest.overview(6000)).title());
        assertArrayEquals(before, Files.readAllBytes(source), "适配器只写临时输出，source 保持原样");
        assertEquals(List.of("页一", "页二", "页三", "页四"), PdfTestFixtures.pageTexts(source));

        Path saveAsTemp = PdfTestFixtures.tempOutput(dir, "reordered-as.pdf");
        DocumentMutationDraft saveAs = adapter.mutate(source, saveAsTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "files/重排.pdf", List.of("2-4", "1")), List.of());
        assertTrue(saveAs.summary().contains("重排为 2-4、1"), saveAs.summary());
        assertTrue(saveAs.summary().contains("并另存到 files/重排.pdf"), saveAs.summary());
        assertTrue(saveAs.summary().contains("共 4 页"), saveAs.summary());
        assertEquals(List.of("页二", "页三", "页四", "页一"), PdfTestFixtures.pageTexts(saveAsTemp));

        Path badTemp = PdfTestFixtures.tempOutput(dir, "bad-reorder.pdf");
        assertRejected(badTemp, () -> adapter.mutate(source, badTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "", List.of("1", "2")), List.of()), "缺少第 3、4 页");
        assertRejected(badTemp, () -> adapter.mutate(source, badTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "", List.of("1", "1", "2", "3")), List.of()), "重复第 1 页");
        assertRejected(badTemp, () -> adapter.mutate(source, badTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "", List.of("1-4", "2")), List.of()), "重复第 2 页");
        assertRejected(badTemp, () -> adapter.mutate(source, badTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "", List.of("1", "2", "3", "5")), List.of()), "超出文档范围");
        assertRejected(badTemp, () -> adapter.mutate(source, badTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "", List.of()), List.of()), "pages");
        assertRejected(badTemp, () -> adapter.mutate(source, badTemp, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("four.pdf", "files/重排.txt", List.of("4", "3", "2", "1")), List.of()),
                ".pdf");
        assertArrayEquals(before, Files.readAllBytes(source));
    }

    @Test
    void unknownOperationsAndUnsafeMutationsAreRejected() throws Exception {
        Path source = PdfTestFixtures.textPdf(dir.resolve("plain.pdf"), "普通", List.of("正文"));
        Path temp = PdfTestFixtures.tempOutput(dir, "unknown.pdf");
        SprigException unsupported = assertThrows(SprigException.class, () -> adapter.mutate(source, temp,
                DocumentFormat.PDF, new com.sprig.domain.document.DocumentMutationRequest("plain.pdf", "delete_pages",
                        "", "", null, null, Map.of(), List.of("1"), List.of(), List.of(), "", null, false), List.of()));
        assertTrue(unsupported.getMessage().contains("不支持"), unsupported.getMessage());
        assertTrue(unsupported.getMessage().contains("delete_pages"), unsupported.getMessage());
        assertTrue(unsupported.getMessage().contains("fill_form"), unsupported.getMessage());

        // extract 操作带 source=null 必须拒绝
        SprigException nullSource = assertThrows(SprigException.class, () -> adapter.mutate(null, temp,
                DocumentFormat.PDF, PdfTestFixtures.extractRequest("plain.pdf", "files/out.pdf", List.of("1")), List.of()));
        assertTrue(nullSource.getMessage().contains("源文件"), nullSource.getMessage());
        // 临时输出等于源文件时拒绝
        SprigException sameFile = assertThrows(SprigException.class, () -> adapter.mutate(source, source,
                DocumentFormat.PDF, PdfTestFixtures.reorderRequest("plain.pdf", "", List.of("1")), List.of()));
        assertTrue(sameFile.getMessage().contains("源文件") && sameFile.getMessage().contains("相同"), sameFile.getMessage());
        assertThrows(SprigException.class, () -> adapter.mutate(source, temp, DocumentFormat.DOCX,
                PdfTestFixtures.reorderRequest("plain.pdf", "", List.of("1")), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(source, temp, DocumentFormat.PDF, null, List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(source, dir, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("plain.pdf", "", List.of("1")), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(source, null, DocumentFormat.PDF,
                PdfTestFixtures.reorderRequest("plain.pdf", "", List.of("1")), List.of()));
    }

    private static void assertRejected(Path temp, org.junit.jupiter.api.function.Executable executable, String expected)
            throws Exception {
        SprigException error = assertThrows(SprigException.class, executable);
        if (!expected.isEmpty()) {
            assertTrue(error.getMessage().contains(expected),
                    "错误信息应包含『" + expected + "』: " + error.getMessage());
        }
        assertEquals(0L, Files.size(temp), "失败的操作不应向临时文件写入内容");
    }
}
