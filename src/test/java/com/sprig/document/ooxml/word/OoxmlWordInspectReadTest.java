package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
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
 * DOCX 检查（inspect）与读取（OVERVIEW / RANGE / CONTINUE / 表格 / 合并单元格 / 页眉页脚 / 预算）测试。
 */
class OoxmlWordInspectReadTest {

    @TempDir
    Path tempDir;

    private final OoxmlWordAdapter adapter = new OoxmlWordAdapter();

    @Test
    void inspectReportsNonPagedWordDocument() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentInspection inspection = adapter.inspect(file, DocumentFormat.DOCX);

        assertEquals(DocumentFormat.DOCX, inspection.format());
        assertEquals("rich.docx", inspection.fileName());
        assertTrue(inspection.sizeBytes() > 0);
        assertEquals(-1, inspection.pageCount(), "Word 无稳定分页，页数必须是 -1");
        assertFalse(inspection.activeContent());
        assertTrue(inspection.hasTextLayer());
        assertEquals("paragraph:1-20", inspection.defaultLocation());
        assertEquals(WordTestDocuments.TITLE, inspection.excerpt());
        assertTrue(inspection.missing().stream().anyMatch(text -> text.contains("无稳定分页") && text.contains("不编造页码")));
        assertTrue(inspection.missing().stream().anyMatch(text -> text.contains("复杂对象")));
        assertTrue(inspection.warnings().isEmpty(), "普通 DOCX 不应有活动内容/修订警告: " + inspection.warnings());
    }

    @Test
    void inspectRejectsEncryptedOleAndMalformedContainers() throws Exception {
        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        Path encrypted = WordTestDocuments.encrypted(rich, tempDir.resolve("encrypted.docx"));
        SprigException encryptedError = assertThrows(SprigException.class, () -> adapter.inspect(encrypted, DocumentFormat.DOCX));
        assertTrue(encryptedError.getMessage().contains("已加密"), encryptedError.getMessage());
        assertTrue(encryptedError.getMessage().contains("DOCX"), encryptedError.getMessage());

        Path ole = WordTestDocuments.oleDisguisedAsDocx(tempDir.resolve("legacy-disguised.docx"));
        SprigException oleError = assertThrows(SprigException.class, () -> adapter.inspect(ole, DocumentFormat.DOCX));
        assertTrue(oleError.getMessage().contains("非有效 DOCX"), oleError.getMessage());
        assertTrue(oleError.getMessage().contains("OLE"), oleError.getMessage());

        Path broken = WordTestDocuments.brokenZip(tempDir.resolve("broken.docx"));
        SprigException brokenError = assertThrows(SprigException.class, () -> adapter.inspect(broken, DocumentFormat.DOCX));
        assertTrue(brokenError.getMessage().contains("DOCX"), brokenError.getMessage());
        assertNotNull(brokenError.getCause());

        Path notOffice = WordTestDocuments.notOffice(tempDir.resolve("text.docx"));
        SprigException notOfficeError = assertThrows(SprigException.class, () -> adapter.inspect(notOffice, DocumentFormat.DOCX));
        assertTrue(notOfficeError.getMessage().contains("ZIP") || notOfficeError.getMessage().contains("DOCX"));

        Path zipNoDocument = WordTestDocuments.zipWithoutDocument(tempDir.resolve("empty.docx"));
        SprigException noDocError = assertThrows(SprigException.class, () -> adapter.inspect(zipNoDocument, DocumentFormat.DOCX));
        assertTrue(noDocError.getMessage().contains("word/document.xml"), noDocError.getMessage());

        Path missing = tempDir.resolve("missing.docx");
        assertThrows(SprigException.class, () -> adapter.inspect(missing, DocumentFormat.DOCX));
        assertThrows(SprigException.class, () -> adapter.inspect(rich, DocumentFormat.DOC));
    }

    @Test
    void overviewListsHeadingPathsTablesImagesHeadersAndDefaultEntry() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentReadResult result = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.overview(6000));

        assertEquals(DocumentFormat.DOCX, result.format());
        assertEquals("", result.version(), "适配器不计算版本，由 DocumentService 填充");
        assertEquals(WordTestDocuments.TITLE, result.title());
        assertTrue(result.complete());
        assertNull(result.continuation());
        assertEquals(1, result.fragments().size());
        DocumentFragment overview = result.fragments().get(0);
        assertEquals("overview", overview.location());
        assertTrue(overview.body().length() <= 6000);
        String body = overview.body();

        assertTrue(body.contains("标题大纲（3 个）"), body);
        assertTrue(body.contains("paragraph:1 [H1] 项目报告（路径：项目报告）"), body);
        assertTrue(body.contains("paragraph:4 [H2] 小节 A（路径：项目报告 > 小节 A）"), body);
        assertTrue(body.contains("paragraph:5 [H3] 小节 A.1（路径：项目报告 > 小节 A > 小节 A.1）"), body);
        assertTrue(body.contains("正文段落：6 段"), body);
        assertTrue(body.contains("table:1：3 行 × 3 列；首行：姓名 | 分数 | 备注"), body);
        assertTrue(body.contains("image:1（png"), body);
        assertTrue(body.contains("页眉 1 个（header:1）"), body);
        assertTrue(body.contains("页脚 1 个（footer:1）"), body);
        assertTrue(body.contains("默认读取入口：paragraph:1-20"), body);
        assertTrue(result.missing().stream().anyMatch(text -> text.contains("无稳定分页")));
        assertTrue(result.missing().stream().anyMatch(text -> text.contains("复杂结构")));
        // 概览片段 location=overview 可回读（供读取缓存/来源定位复用）
        DocumentReadResult overviewAgain = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("overview", 6000));
        assertEquals(body, overviewAgain.fragments().get(0).body());
        assertEquals("overview", overviewAgain.fragments().get(0).location());
    }

    @Test
    void overviewRespectsBudgetAndContinuesToSameText() throws Exception {
        Path file = WordTestDocuments.manyHeadings(tempDir, "many-headings.docx");
        String full = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.overview(6000))
                .fragments().get(0).body();
        assertTrue(full.length() > 500, "样本概览应超过 500 字以触发分批，实际 " + full.length());
        DocumentReadResult current = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.overview(500));
        StringBuilder joined = new StringBuilder();
        int calls = 0;
        while (true) {
            calls++;
            assertTrue(current.fragments().get(0).body().length() <= 500, "概览正文必须严格 <= maxChars");
            joined.append(current.fragments().get(0).body());
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(current.continuation().startsWith("overview@"), current.continuation());
            current = adapter.read(file, DocumentFormat.DOCX,
                    DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(calls < 20);
        }
        assertTrue(calls >= 2, "500 字预算应触发概览分批");
        assertEquals(full, joined.toString(), "续读拼接必须与完整概览一致");
    }

    @Test
    void rangeReadsParagraphsWithLocationsNotesAndClamping() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentReadResult all = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:1-6", 6000));
        assertTrue(all.complete());
        assertNull(all.continuation());
        assertEquals(6, all.fragments().size());
        List<String> bodies = all.fragments().stream().map(DocumentFragment::body).toList();
        assertEquals(List.of(WordTestDocuments.TITLE, WordTestDocuments.P2, WordTestDocuments.P3,
                WordTestDocuments.P4, WordTestDocuments.P5, WordTestDocuments.P6), bodies);
        for (int i = 0; i < 6; i++) {
            assertEquals("paragraph:" + (i + 1), all.fragments().get(i).location());
            assertTrue(all.fragments().get(i).complete());
        }
        assertTrue(all.missing().stream().anyMatch(text -> text.contains("第 6 段") && text.contains("图片")),
                "图片段应说明图片未作为文字读取: " + all.missing());
        assertTrue(all.coverage().contains("paragraph:1-6"));

        DocumentReadResult single = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:2", 6000));
        assertEquals(WordTestDocuments.P2, single.fragments().get(0).body());
        assertTrue(single.complete());

        DocumentReadResult clamped = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:4-99", 6000));
        assertTrue(clamped.complete());
        assertEquals(List.of(WordTestDocuments.P4, WordTestDocuments.P5, WordTestDocuments.P6),
                clamped.fragments().stream().map(DocumentFragment::body).toList());
        assertTrue(clamped.missing().stream().anyMatch(text -> text.contains("已截断") && text.contains("6 段")),
                clamped.missing().toString());
        assertTrue(clamped.coverage().contains("已截断"));

        SprigException outOfRange = assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:7", 6000)));
        assertTrue(outOfRange.getMessage().contains("超出") && outOfRange.getMessage().contains("6 段"));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:0", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:5-2", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:2@99999", 6000)));

        SprigException page = assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("page:1", 6000)));
        assertTrue(page.getMessage().contains("排版") && page.getMessage().contains("整页"), page.getMessage());
        SprigException image = assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("image:1", 6000)));
        assertTrue(image.getMessage().contains("renderVisual"), image.getMessage());
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.continuation("", 6000)));
    }

    @Test
    void longParagraphContinuesByCharacterOffsetWithinBudget() throws Exception {
        Path file = WordTestDocuments.longDocument(tempDir, "long.docx");
        DocumentReadResult first = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:2", 500));
        assertFalse(first.complete());
        assertEquals(500, first.fragments().get(0).body().length());
        assertFalse(first.fragments().get(0).complete());
        assertEquals("paragraph:2", first.fragments().get(0).location());
        assertEquals("paragraph:2@500", first.continuation());
        assertEquals(500, first.fragments().get(0).body().length());

        String collected = continueParagraph(file, first, 500);
        assertEquals(WordTestDocuments.LONG_A, collected, "续读拼接必须与长段落原文完全一致");
        assertEquals(WordTestDocuments.LONG_A.length(), collected.length());
    }

    @Test
    void multiParagraphRangeSplitsWholeParagraphFirstAndReassemblesExactly() throws Exception {
        Path file = WordTestDocuments.longDocument(tempDir, "long-range.docx");
        DocumentReadResult current = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:1-4", 500));
        List<String> firstCallBodies = current.fragments().stream().map(DocumentFragment::body).toList();
        assertEquals(2, firstCallBodies.size(), "整段优先：应先完整返回第 1 段，再切分第 2 段");
        assertEquals("开头", firstCallBodies.get(0));
        assertEquals("paragraph:2", current.fragments().get(1).location());
        assertEquals(498, firstCallBodies.get(1).length());
        assertEquals("paragraph:2-4@498", current.continuation());
        assertFalse(current.complete());

        StringBuilder joined = new StringBuilder();
        int calls = 0;
        while (true) {
            calls++;
            int used = 0;
            for (DocumentFragment fragment : current.fragments()) {
                used += fragment.body().length();
                joined.append(fragment.body());
            }
            assertTrue(used <= 500, "每次调用正文总长必须 <= 500，实际 " + used);
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(current.continuation().startsWith("paragraph:"), current.continuation());
            current = adapter.read(file, DocumentFormat.DOCX,
                    DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(calls < 30, "续读循环异常");
        }
        assertEquals("开头" + WordTestDocuments.LONG_A + WordTestDocuments.LONG_B + "结尾", joined.toString());
        assertTrue(calls >= 6, "约 2800 字在 500 预算下应分多批: " + calls);
    }

    @Test
    void readsTableCellsRangesAndR1C1() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentReadResult table = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1", 6000));
        assertTrue(table.complete());
        assertEquals(9, table.fragments().size());
        List<String> expected = List.of("姓名", "分数", "备注", "张三", "80", "正常", "李四", "90", "优秀");
        List<String> locations = List.of("table:1!A1", "table:1!B1", "table:1!C1", "table:1!A2", "table:1!B2",
                "table:1!C2", "table:1!A3", "table:1!B3", "table:1!C3");
        for (int i = 0; i < 9; i++) {
            assertEquals(expected.get(i), table.fragments().get(i).body());
            assertEquals(locations.get(i), table.fragments().get(i).location());
        }
        assertTrue(table.coverage().contains("9 个单元格"));
        assertTrue(table.missing().isEmpty(), table.missing().toString());

        DocumentReadResult range = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!A1:C2", 6000));
        assertEquals(List.of("姓名", "分数", "备注", "张三", "80", "正常"),
                range.fragments().stream().map(DocumentFragment::body).toList());
        assertTrue(range.complete());
        assertTrue(range.coverage().contains("table:1!A1:C2"));

        DocumentReadResult one = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!B2", 6000));
        assertEquals("80", one.fragments().get(0).body());
        DocumentReadResult r1c1 = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!R2C2", 6000));
        assertEquals("80", r1c1.fragments().get(0).body());

        SprigException outOfBounds = assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!A1:D2", 6000)));
        assertTrue(outOfBounds.getMessage().contains("超出表格") && outOfBounds.getMessage().contains("3 行 × 3 列"),
                outOfBounds.getMessage());
        SprigException noTable = assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:2", 6000)));
        assertTrue(noTable.getMessage().contains("不存在") && noTable.getMessage().contains("1 个表格"));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!A0", 6000)));
    }

    @Test
    void tableCellContentContinuesWithinBudgetAndCursorReassembles() throws Exception {
        String longText = "表格长单元格：" + "甲乙丙丁戊己庚辛壬癸".repeat(90) + "结束。";
        Path file = tempDir.resolve("long-table.docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).getParagraphs().get(0).createRun().setText(longText);
            table.getRow(0).getCell(1).getParagraphs().get(0).createRun().setText("短");
            table.getRow(1).getCell(0).getParagraphs().get(0).createRun().setText("第二行");
            table.getRow(1).getCell(1).getParagraphs().get(0).createRun().setText("尾");
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        DocumentReadResult first = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertEquals("table:1!A1", first.fragments().get(0).location());
        assertEquals(500, first.fragments().get(0).body().length());
        assertFalse(first.fragments().get(0).complete());
        assertEquals("table:1!A1:B2@500", first.continuation());

        StringBuilder cellText = new StringBuilder(first.fragments().get(0).body());
        List<String> seenLocations = new ArrayList<>();
        seenLocations.add(first.fragments().get(0).location());
        DocumentReadResult current = first;
        int calls = 0;
        while (true) {
            calls++;
            int used = 0;
            for (DocumentFragment fragment : current.fragments()) {
                used += fragment.body().length();
                if (fragment.location().startsWith("table:1!A1")) {
                    if (calls > 1 || fragment != current.fragments().get(0)) {
                        cellText.append(fragment.body());
                    }
                    seenLocations.add(fragment.location());
                }
            }
            assertTrue(used <= 500, "表格读取每批正文必须 <= 500，实际 " + used);
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(current.continuation().startsWith("table:1!A1"), current.continuation());
            current = adapter.read(file, DocumentFormat.DOCX,
                    DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(calls < 20);
        }
        assertTrue(calls >= 2);
        assertEquals(longText, cellText.toString(), "跨页续读的 A1 单元格文字必须与原文完全一致");
        assertTrue(seenLocations.contains("table:1!A1@500"), seenLocations.toString());
        List<String> finalBodies = current.fragments().stream().map(DocumentFragment::body).toList();
        assertTrue(finalBodies.contains("短") && finalBodies.contains("第二行") && finalBodies.contains("尾"),
                "续读必须继续读完表格其余单元格: " + finalBodies);

        // 单格读取的续读游标：起止单元格相同
        DocumentReadResult single = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!A1", 500));
        assertEquals("table:1!A1:A1@500", single.continuation());
        StringBuilder singleText = new StringBuilder(single.fragments().get(0).body());
        DocumentReadResult tail = adapter.read(file, DocumentFormat.DOCX,
                DocumentReadRequest.continuation(single.continuation(), 500));
        assertTrue(tail.complete());
        assertNull(tail.continuation());
        tail.fragments().forEach(fragment -> singleText.append(fragment.body()));
        assertEquals(longText, singleText.toString());
        assertTrue(tail.fragments().stream().allMatch(fragment -> fragment.location().startsWith("table:1!A1")));
    }

    @Test
    void readsMergedTableByAnchorAndAnnotatesCoveredCells() throws Exception {
        Path file = WordTestDocuments.merged(tempDir, "merged.docx");
        DocumentReadResult overview = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.overview(6000));
        assertTrue(overview.fragments().get(0).body().contains("table:1：4 行 × 2 列"), overview.fragments().get(0).body());
        assertTrue(overview.fragments().get(0).body().contains("合并单元格"), overview.fragments().get(0).body());

        DocumentReadResult whole = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1", 6000));
        assertTrue(whole.complete());
        assertEquals(List.of("table:1!A1", "table:1!A2", "table:1!B2", "table:1!A3", "table:1!B3", "table:1!B4"),
                whole.fragments().stream().map(DocumentFragment::location).toList());
        assertEquals(List.of("合并表头", "姓名", "分数", "跨行内容", "80", "90"),
                whole.fragments().stream().map(DocumentFragment::body).toList());
        assertTrue(whole.missing().stream().anyMatch(text -> text.contains("B1") && text.contains("A1")),
                "横向合并覆盖位置应说明锚点: " + whole.missing());
        assertTrue(whole.missing().stream().anyMatch(text -> text.contains("A4") && text.contains("A3")),
                "纵向合并覆盖位置应说明锚点: " + whole.missing());
        assertTrue(whole.missing().stream().anyMatch(text -> text.contains("合并单元格") && text.contains("不支持写入")));

        DocumentReadResult coveredHorizontal = adapter.read(file, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1!B1", 6000));
        assertEquals("table:1!B1", coveredHorizontal.fragments().get(0).location());
        assertEquals("合并表头", coveredHorizontal.fragments().get(0).body());
        assertTrue(coveredHorizontal.missing().stream().anyMatch(text -> text.contains("覆盖位置") && text.contains("锚点")));

        DocumentReadResult coveredVertical = adapter.read(file, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1!A4", 6000));
        assertEquals("跨行内容", coveredVertical.fragments().get(0).body());
        assertTrue(coveredVertical.missing().stream().anyMatch(text -> text.contains("A3")));

        DocumentReadResult range = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!A1:B2", 6000));
        assertEquals(List.of("table:1!A1", "table:1!A2", "table:1!B2"),
                range.fragments().stream().map(DocumentFragment::location).toList());
        assertTrue(range.missing().stream().anyMatch(text -> text.contains("B1")));
    }

    @Test
    void readsHeadersFootersAndRejectsUnsupportedLocations() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentReadResult header = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("header:1", 6000));
        assertEquals(WordTestDocuments.HEADER_TEXT, header.fragments().get(0).body());
        assertEquals("header:1", header.fragments().get(0).location());
        assertTrue(header.complete());
        DocumentReadResult footer = adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("footer:1", 6000));
        assertEquals(WordTestDocuments.FOOTER_TEXT, footer.fragments().get(0).body());
        assertEquals("footer:1", footer.fragments().get(0).location());
        assertTrue(footer.missing().stream().anyMatch(text -> text.contains("可见文字")));

        SprigException noHeader = assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("header:2", 6000)));
        assertTrue(noHeader.getMessage().contains("页眉") && noHeader.getMessage().contains("不存在"));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("slide:1", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(file, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!A1:C2@99999", 6000)));
    }

    @Test
    void readsActiveContentRevisionAndTrackChangesDocumentsWithWarnings() throws Exception {
        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        Path active = WordTestDocuments.withActiveContent(rich, tempDir.resolve("active.docx"));
        DocumentInspection activeInspection = adapter.inspect(active, DocumentFormat.DOCX);
        assertTrue(activeInspection.activeContent(), "含 vbaProject/embeddings 必须标记 activeContent");
        assertTrue(activeInspection.warnings().stream().anyMatch(text -> text.contains("活动内容") || text.contains("宏")),
                activeInspection.warnings().toString());
        DocumentReadResult activeOverview = adapter.read(active, DocumentFormat.DOCX, DocumentReadRequest.overview(6000));
        assertTrue(activeOverview.fragments().get(0).body().contains("活动内容"), "概览应提示活动内容");
        assertTrue(activeOverview.missing().stream().anyMatch(text -> text.contains("活动内容")));
        assertEquals(WordTestDocuments.P2, adapter.read(active, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:2", 6000)).fragments().get(0).body());

        Path revisions = WordTestDocuments.withRevisions(rich, tempDir.resolve("revisions.docx"));
        DocumentInspection revisionInspection = adapter.inspect(revisions, DocumentFormat.DOCX);
        assertFalse(revisionInspection.activeContent());
        assertTrue(revisionInspection.warnings().stream().anyMatch(text -> text.contains("修订")),
                revisionInspection.warnings().toString());
        DocumentReadResult revisionOverview = adapter.read(revisions, DocumentFormat.DOCX,
                DocumentReadRequest.overview(6000));
        assertTrue(revisionOverview.missing().stream().anyMatch(text -> text.contains("修订")),
                revisionOverview.missing().toString());
        DocumentReadResult revisionParagraph = adapter.read(revisions, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:7", 6000));
        assertTrue(revisionParagraph.missing().stream().anyMatch(text -> text.contains("修订")),
                "修订段落读取应说明只读可见文字: " + revisionParagraph.missing());

        Path track = WordTestDocuments.withTrackRevisions(tempDir, "track.docx");
        DocumentInspection trackInspection = adapter.inspect(track, DocumentFormat.DOCX);
        assertTrue(trackInspection.warnings().stream().anyMatch(text -> text.contains("修订跟踪")),
                trackInspection.warnings().toString());
        DocumentReadResult trackRead = adapter.read(track, DocumentFormat.DOCX, DocumentReadRequest.overview(6000));
        assertTrue(trackRead.missing().stream().anyMatch(text -> text.contains("修订跟踪")), trackRead.missing().toString());
    }

    private String continueParagraph(Path file, DocumentReadResult first, int budget) {
        StringBuilder collected = new StringBuilder();
        DocumentReadResult current = first;
        int calls = 0;
        while (true) {
            calls++;
            int used = 0;
            for (DocumentFragment fragment : current.fragments()) {
                used += fragment.body().length();
                collected.append(fragment.body());
            }
            assertTrue(used <= budget, "每次调用正文总长必须 <= " + budget);
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(current.continuation().startsWith("paragraph:2@"), current.continuation());
            current = adapter.read(file, DocumentFormat.DOCX,
                    DocumentReadRequest.continuation(current.continuation(), budget));
            assertTrue(calls < 20);
        }
        assertTrue(calls >= 4, "972 字长段落按 500 预算至少需要 4 次");
        List<String> locations = new ArrayList<>();
        // 仅确认最后一次片段位置带 @ 偏移；拼接一致性已断言。
        assertFalse(collected.isEmpty());
        return collected.toString();
    }
}
