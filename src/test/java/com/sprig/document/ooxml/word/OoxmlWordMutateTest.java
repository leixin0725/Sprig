package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentSearchRequest;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DOCX 写操作测试：create、replace_text、set_table_cell 的成功路径（样式与不变量核对）与拒绝路径（旧值/多匹配/跨 run/修订/复杂结构/合并单元格）。
 */
class OoxmlWordMutateTest {

    @TempDir
    Path tempDir;

    private final OoxmlWordAdapter adapter = new OoxmlWordAdapter();

    // ---------- create ----------

    @Test
    void createsDocumentFromPlainTextWithTitleAndLineRules() throws Exception {
        Path out = freshOutput("created.docx");
        Map<String, String> values = new LinkedHashMap<>();
        values.put("title", "  新标题  ");
        values.put("theme", "dark");
        DocumentMutationRequest request = createRequest("第一行正文\n\n第二行 Hello\n   \n第三行带空格  ", values);
        DocumentMutationDraft draft = adapter.mutate(null, out, DocumentFormat.DOCX, request, List.of());

        assertEquals("已新建 DOCX 文档：标题『新标题』1 段、正文 3 段（共 4 段）", draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("非空行") && text.contains("空行仅作分隔")),
                draft.warnings().toString());
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("theme")), "应提示忽略未知 values 键: " + draft.warnings());
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("逐段文本与输入一致")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("Heading 1") && text.contains("outlineLvl")));

        List<String> expected = List.of("新标题", "第一行正文", "第二行 Hello", "第三行带空格  ");
        try (InputStream in = Files.newInputStream(out); XWPFDocument reopened = new XWPFDocument(in)) {
            List<XWPFParagraph> paragraphs = reopened.getParagraphs();
            assertEquals(4, paragraphs.size());
            for (int i = 0; i < expected.size(); i++) {
                assertEquals(expected.get(i), paragraphs.get(i).getText(), "第 " + (i + 1) + " 段文本");
            }
            assertEquals("Heading1", paragraphs.get(0).getStyleID());
            assertNotNull(paragraphs.get(0).getCTP().getPPr().getOutlineLvl());
            assertEquals(0, paragraphs.get(0).getCTP().getPPr().getOutlineLvl().getVal().intValue());
            assertTrue(paragraphs.get(3).getText().endsWith("  "), "行尾空白应保留");
        }
        var read = adapter.read(out, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:1-4", 6000));
        assertEquals(expected, read.fragments().stream().map(DocumentFragment::body).toList());
        var overview = adapter.read(out, DocumentFormat.DOCX, DocumentReadRequest.overview(6000));
        assertTrue(overview.fragments().get(0).body().contains("[H1] 新标题"));
        assertTrue(overview.fragments().get(0).body().contains("正文段落：4 段"));
        assertFalse(adapter.inspect(out, DocumentFormat.DOCX).activeContent());
    }

    @Test
    void createWithEmptyTextProducesSingleEmptyParagraph() throws Exception {
        Path out = freshOutput("empty.docx");
        DocumentMutationDraft draft = adapter.mutate(null, out, DocumentFormat.DOCX,
                createRequest("", Map.of()), List.of());
        assertTrue(draft.summary().contains("空文档"));
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("空文档")));
        var read = adapter.read(out, DocumentFormat.DOCX, DocumentReadRequest.range("paragraph:1", 6000));
        assertEquals("", read.fragments().get(0).body());
        assertTrue(read.missing().stream().anyMatch(text -> text.contains("空段")), read.missing().toString());
        var overview = adapter.read(out, DocumentFormat.DOCX, DocumentReadRequest.overview(6000));
        assertTrue(overview.fragments().get(0).body().contains("正文段落：1 段"));
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("1 个空段")));
    }

    @Test
    void createRejectsMissingTextTitleNewlineAndWrongOperation() throws Exception {
        Path out = freshOutput("bad-create.docx");
        SprigException noText = assertThrows(SprigException.class, () -> adapter.mutate(null, out,
                DocumentFormat.DOCX, createRequest(null, Map.of()), List.of()));
        assertTrue(noText.getMessage().contains("newValue"));
        SprigException titleNewline = assertThrows(SprigException.class, () -> adapter.mutate(null, out,
                DocumentFormat.DOCX, createRequest("正文", Map.of("title", "标题\n第二行")), List.of()));
        assertTrue(titleNewline.getMessage().contains("title") && titleNewline.getMessage().contains("换行"),
                titleNewline.getMessage());
        assertThrows(SprigException.class, () -> adapter.mutate(null, out, DocumentFormat.DOCX,
                replaceRequest("paragraph:1", "旧", "新"), List.of()));
        assertEquals(0, Files.size(out), "create 失败时不应写入临时文件");

        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        SprigException createExisting = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, createRequest("正文", Map.of()), List.of()));
        assertTrue(createExisting.getMessage().contains("create 仅用于新建"));
        SprigException unknown = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, new DocumentMutationRequest("rich.docx", "append_row", "", "", null, null,
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false), List.of()));
        assertTrue(unknown.getMessage().contains("不支持的变更操作"));
    }

    // ---------- replace_text ----------

    @Test
    void replacesTextInSingleRunAndPreservesStylesTablesAndZipInvariants() throws Exception {
        Path source = WordTestDocuments.rich(tempDir, "rich.docx");
        Map<String, String> beforeZip = zipDigests(source);
        List<String> beforeParagraphs = adapter.read(source, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:1-6", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        List<String> beforeCells = adapter.read(source, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        Path out = freshOutput("replaced.docx");

        DocumentMutationDraft draft = adapter.mutate(source, out, DocumentFormat.DOCX,
                replaceRequest("paragraph:2", "80", "85"), List.of());
        assertEquals("第 2 段『80』改为『85』，其余段落与表格不变", draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("保留") && text.contains("样式")));
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("跨 run")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("第 2 段文本已更新") && text.contains("85")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("其余 5 个正文段落文本逐项未变")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("9 个物理单元格文本逐项未变")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("pPr") && text.contains("rPr")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("ZIP 条目数") && text.contains("word/media 1 个")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("未检测到修订")));

        try (InputStream in = Files.newInputStream(out); XWPFDocument reopened = new XWPFDocument(in)) {
            List<XWPFParagraph> paragraphs = reopened.getParagraphs();
            assertEquals("第一段：价格是 85 元。Hello World", paragraphs.get(1).getText());
            List<XWPFRun> runs = paragraphs.get(1).getRuns();
            assertEquals(3, runs.size());
            assertEquals("第一段：价格是 ", runs.get(0).text());
            assertEquals("85", runs.get(1).text());
            assertEquals(" 元。Hello World", runs.get(2).text());
            assertTrue(runs.get(1).isBold(), "目标 run 的加粗样式必须保留");
            assertEquals(14.0, runs.get(1).getFontSizeAsDouble());
            assertEquals("C00000", runs.get(1).getColor());
            assertEquals(ParagraphAlignment.CENTER, paragraphs.get(1).getAlignment(), "段落样式必须保留");
            assertEquals("Heading1", paragraphs.get(0).getStyleID());
            assertEquals("Heading 2", paragraphs.get(3).getStyleID());
            assertEquals(1, reopened.getTables().size());
            assertEquals("80", reopened.getTables().get(0).getRow(1).getCell(1).getText(), "表格单元格不得被误改");
        }
        List<String> afterParagraphs = adapter.read(out, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:1-6", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        for (int i = 0; i < beforeParagraphs.size(); i++) {
            if (i == 1) {
                assertEquals("第一段：价格是 85 元。Hello World", afterParagraphs.get(i));
            } else {
                assertEquals(beforeParagraphs.get(i), afterParagraphs.get(i), "非目标段落 " + (i + 1) + " 必须不变");
            }
        }
        List<String> afterCells = adapter.read(out, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        assertEquals(beforeCells, afterCells, "表格文本必须逐项不变");

        Map<String, String> afterZip = zipDigests(out);
        assertEquals(beforeZip.keySet(), afterZip.keySet(), "ZIP 条目集合不得变化");
        List<String> changed = new ArrayList<>();
        for (String name : beforeZip.keySet()) {
            if (!beforeZip.get(name).equals(afterZip.get(name))) {
                changed.add(name);
            }
        }
        assertEquals(List.of("word/document.xml"), changed, "只允许 word/document.xml 变化（媒体/关系/页眉页脚等逐字节不变）");
        assertTrue(beforeZip.keySet().stream().anyMatch(name -> name.startsWith("word/media/")), "样本应含内嵌媒体");
        assertTrue(beforeZip.keySet().stream().anyMatch(name -> name.contains("_rels/")), "样本应含关系条目");
        assertEquals(beforeZip.get("word/media/image1.png"), afterZip.get("word/media/image1.png"));
        assertEquals(beforeZip.get("word/_rels/document.xml.rels"), afterZip.get("word/_rels/document.xml.rels"));

        String documentXml = new String(WordTestDocuments.readEntry(out, "word/document.xml"), StandardCharsets.UTF_8);
        assertFalse(java.util.regex.Pattern.compile("<(?:[A-Za-z_][\\w.-]*:)?ins\\b").matcher(documentXml).find(),
                "写入后不得出现修订插入");
        assertFalse(java.util.regex.Pattern.compile("<(?:[A-Za-z_][\\w.-]*:)?del\\b").matcher(documentXml).find(),
                "写入后不得出现修订删除");
        var inspection = adapter.inspect(out, DocumentFormat.DOCX);
        assertFalse(inspection.activeContent());
        assertTrue(inspection.warnings().isEmpty(), inspection.warnings().toString());
        // 源文件未被改动
        assertEquals("第一段：价格是 80 元。Hello World", adapter.read(source, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:2", 6000)).fragments().get(0).body());
        assertFalse(Files.size(out) == 0);
    }

    @Test
    void replacesGlobalUniqueMatchAndHandlesWholeRunSpacesAndEmptyNewValue() throws Exception {
        Path source = WordTestDocuments.rich(tempDir, "rich.docx");
        Path out = freshOutput("global.docx");
        DocumentMutationDraft draft = adapter.mutate(source, out, DocumentFormat.DOCX,
                replaceRequest("", "价格是", "售价是"), List.of());
        assertEquals("第 2 段『价格是』改为『售价是』，其余段落与表格不变", draft.summary());
        try (InputStream in = Files.newInputStream(out); XWPFDocument reopened = new XWPFDocument(in)) {
            XWPFParagraph p2 = reopened.getParagraphs().get(1);
            assertEquals("第一段：售价是 80 元。Hello World", p2.getText());
            assertEquals("第一段：售价是 ", p2.getRuns().get(0).text());
            assertEquals("80", p2.getRuns().get(1).text());
            assertTrue(p2.getRuns().get(1).isBold());
            assertNull(p2.getRuns().get(0).getCTR().getRPr(), "原本无字符样式的 run 不应被添加样式");
        }

        Path wholeRun = freshOutput("whole-run.docx");
        DocumentMutationDraft wholeDraft = adapter.mutate(source, wholeRun, DocumentFormat.DOCX,
                replaceRequest("paragraph:2", " 元。Hello World", " 元。Hi World "), List.of());
        assertTrue(wholeDraft.summary().contains("第 2 段"));
        try (InputStream in = Files.newInputStream(wholeRun); XWPFDocument reopened = new XWPFDocument(in)) {
            XWPFParagraph p2 = reopened.getParagraphs().get(1);
            assertEquals("第一段：价格是 80 元。Hi World ", p2.getText());
            assertEquals(" 元。Hi World ", p2.getRuns().get(2).text(), "整 run 替换应完整保留新值（含尾部空格）");
        }

        Path deleted = freshOutput("deleted.docx");
        DocumentMutationDraft deleteDraft = adapter.mutate(source, deleted, DocumentFormat.DOCX,
                replaceRequest("paragraph:2", "80", ""), List.of());
        assertEquals("第 2 段『80』改为『（空）』，其余段落与表格不变", deleteDraft.summary());
        try (InputStream in = Files.newInputStream(deleted); XWPFDocument reopened = new XWPFDocument(in)) {
            XWPFParagraph p2 = reopened.getParagraphs().get(1);
            assertEquals("第一段：价格是  元。Hello World", p2.getText());
            assertEquals("", p2.getRuns().get(1).text());
            assertTrue(p2.getRuns().get(1).isBold(), "清空文本后保留 run 样式");
        }
    }

    @Test
    void rejectsOldValueMismatchMultipleMatchesCrossRunAndEmptyOld() throws Exception {
        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        Path out = freshOutput("rejected.docx");

        SprigException mismatch = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "77", "88"), List.of()));
        assertTrue(mismatch.getMessage().contains("旧值不一致") && mismatch.getMessage().contains("77"),
                mismatch.getMessage());
        assertEquals(0, Files.size(out), "失败时不应写入输出");

        SprigException multiple = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("", "Hello", "Hi"), List.of()));
        assertTrue(multiple.getMessage().contains("多处匹配"), multiple.getMessage());
        assertTrue(multiple.getMessage().contains("location=paragraph:N"), multiple.getMessage());
        assertTrue(multiple.getMessage().contains("paragraph:2") && multiple.getMessage().contains("paragraph:3"),
                multiple.getMessage());

        SprigException multipleInParagraph = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:3", "Hello", "Hi"), List.of()));
        assertTrue(multipleInParagraph.getMessage().contains("该段落内多处匹配")
                && multipleInParagraph.getMessage().contains("2 处"), multipleInParagraph.getMessage());

        SprigException crossRun = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "价格是 80 元", "价格是 90 元"), List.of()));
        assertTrue(crossRun.getMessage().contains("跨多个 run"), crossRun.getMessage());
        assertTrue(crossRun.getMessage().contains("未做任何修改"));

        SprigException emptyOld = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("", "", "X"), List.of()));
        assertTrue(emptyOld.getMessage().contains("空旧值"), emptyOld.getMessage());
        SprigException emptyOldScoped = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "", "X"), List.of()));
        assertTrue(emptyOldScoped.getMessage().contains("空旧值"), emptyOldScoped.getMessage());
        assertThrows(SprigException.class, () -> adapter.mutate(rich, out, DocumentFormat.DOCX,
                replaceRequest("paragraph:2", null, "X"), List.of()));
        SprigException nullNew = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "80", null), List.of()));
        assertTrue(nullNew.getMessage().contains("newValue"), nullNew.getMessage());
        SprigException controlNew = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "80", "85\n第二行"), List.of()));
        assertTrue(controlNew.getMessage().contains("控制字符") && controlNew.getMessage().contains("换行"),
                controlNew.getMessage());
        SprigException badLocation = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:2-3", "Hello", "Hi"), List.of()));
        assertTrue(badLocation.getMessage().contains("仅支持 location=paragraph:N"), badLocation.getMessage());
        SprigException outOfRange = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, replaceRequest("paragraph:99", "Hello", "Hi"), List.of()));
        assertTrue(outOfRange.getMessage().contains("超出文档范围"), outOfRange.getMessage());
        assertEquals(0, Files.size(out));

        // 用 location 消歧后同一旧值可唯一替换
        Path disambiguated = freshOutput("disambiguated.docx");
        DocumentMutationDraft draft = adapter.mutate(rich, disambiguated, DocumentFormat.DOCX,
                replaceRequest("paragraph:2", "Hello", "Hi"), List.of());
        assertEquals("第 2 段『Hello』改为『Hi』，其余段落与表格不变", draft.summary());
        try (InputStream in = Files.newInputStream(disambiguated); XWPFDocument reopened = new XWPFDocument(in)) {
            assertEquals("第一段：价格是 80 元。Hi World", reopened.getParagraphs().get(1).getText());
            assertEquals(WordTestDocuments.P3, reopened.getParagraphs().get(2).getText(), "未指定的段落不得被改动");
        }
    }

    @Test
    void rejectsComplexTargetsRevisionsTrackChangesAndActiveContent() throws Exception {
        Path complex = WordTestDocuments.complexTargets(tempDir, "complex.docx");
        Path out = freshOutput("complex-out.docx");
        for (String[] item : new String[][]{
                {"链接文字", "超链接"}, {"1", "域"}, {"批注目标", "批注"}, {"制表符", "制表符"}}) {
            SprigException error = assertThrows(SprigException.class, () -> adapter.mutate(complex, out,
                    DocumentFormat.DOCX, replaceRequest("", item[0], "新值"), List.of()), "旧值: " + item[0]);
            assertTrue(error.getMessage().contains("复杂结构") || error.getMessage().contains("无法安全替换"),
                    error.getMessage());
            assertTrue(error.getMessage().contains(item[1]), "应指出具体复杂结构 " + item[1] + ": " + error.getMessage());
            assertTrue(error.getMessage().contains("未做任何修改"), error.getMessage());
        }
        assertEquals(0, Files.size(out));
        // 同文档中的普通段落仍可唯一替换
        Path plainOut = freshOutput("complex-plain-out.docx");
        DocumentMutationDraft plain = adapter.mutate(complex, plainOut, DocumentFormat.DOCX,
                replaceRequest("paragraph:1", "占位段落", "已替换段落"), List.of());
        assertEquals("第 1 段『占位段落』改为『已替换段落』，其余段落与表格不变", plain.summary());
        assertEquals("已替换段落", adapter.read(plainOut, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:1", 6000)).fragments().get(0).body());

        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        Path revisions = WordTestDocuments.withRevisions(rich, tempDir.resolve("revisions.docx"));
        Path revisionOut = freshOutput("revision-out.docx");
        SprigException revisionError = assertThrows(SprigException.class, () -> adapter.mutate(revisions, revisionOut,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "80", "85"), List.of()));
        assertTrue(revisionError.getMessage().contains("修订") && revisionError.getMessage().contains("已拒绝写入"),
                revisionError.getMessage());
        assertEquals(0, Files.size(revisionOut));
        SprigException revisionCell = assertThrows(SprigException.class, () -> adapter.mutate(revisions, revisionOut,
                DocumentFormat.DOCX, cellRequest("table:1!B2", "80", "85"), List.of()));
        assertTrue(revisionCell.getMessage().contains("修订"));

        Path track = WordTestDocuments.withTrackRevisions(tempDir, "track.docx");
        SprigException trackError = assertThrows(SprigException.class, () -> adapter.mutate(track, revisionOut,
                DocumentFormat.DOCX, replaceRequest("paragraph:1", "修订跟踪文档", "改"), List.of()));
        assertTrue(trackError.getMessage().contains("修订"), trackError.getMessage());

        Path active = WordTestDocuments.withActiveContent(rich, tempDir.resolve("active.docx"));
        SprigException activeError = assertThrows(SprigException.class, () -> adapter.mutate(active, revisionOut,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "80", "85"), List.of()));
        assertTrue(activeError.getMessage().contains("活动内容") || activeError.getMessage().contains("宏"),
                activeError.getMessage());
        assertTrue(activeError.getMessage().contains("禁止写入"), activeError.getMessage());
        SprigException activeCell = assertThrows(SprigException.class, () -> adapter.mutate(active, revisionOut,
                DocumentFormat.DOCX, cellRequest("table:1!B2", "80", "85"), List.of()));
        assertTrue(activeCell.getMessage().contains("活动内容") || activeCell.getMessage().contains("宏"),
                activeCell.getMessage());
        assertEquals(0, Files.size(revisionOut));
    }

    // ---------- set_table_cell ----------

    @Test
    void setsTableCellPreservingCellParagraphRunStylesAndInvariants() throws Exception {
        Path source = WordTestDocuments.rich(tempDir, "rich.docx");
        Map<String, String> beforeZip = zipDigests(source);
        List<String> beforeParagraphs = adapter.read(source, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:1-6", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        List<String> beforeCells = adapter.read(source, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        Path out = freshOutput("cell.docx");

        DocumentMutationDraft draft = adapter.mutate(source, out, DocumentFormat.DOCX,
                cellRequest("table:1!B2", "80", "85"), List.of());
        assertEquals("表格 1!B2 从『80』改为『85』，其余单元格与表格结构不变", draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("tcPr") && text.contains("rPr")));
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("合并单元格") && text.contains("不支持写入")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("表格 1!B2") && text.contains("85")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("其余 8 个单元格文本逐项未变")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("表格数 1") && text.contains("合并标记")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("tcPr") && text.contains("rPr")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("ZIP 条目数") && text.contains("word/media 1 个")));
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("未检测到修订")));

        try (InputStream in = Files.newInputStream(out); XWPFDocument reopened = new XWPFDocument(in)) {
            assertEquals(1, reopened.getTables().size());
            XWPFTable table = reopened.getTables().get(0);
            assertEquals(3, table.getNumberOfRows());
            XWPFParagraph cellParagraph = table.getRow(1).getCell(1).getParagraphs().get(0);
            assertEquals("85", cellParagraph.getText());
            XWPFRun run = cellParagraph.getRuns().get(0);
            assertEquals("85", run.text());
            assertTrue(run.isBold(), "单元格 run 的加粗样式必须保留");
            assertEquals(14.0, run.getFontSizeAsDouble());
            assertEquals(ParagraphAlignment.CENTER, cellParagraph.getAlignment(), "单元格段落样式必须保留");
            assertEquals(1, table.getRow(1).getCell(1).getParagraphs().size());
            assertEquals(List.of("姓名", "分数", "备注", "张三", "85", "正常", "李四", "90", "优秀"), physicalCellTexts(table));
            assertEquals(6, reopened.getParagraphs().size());
        }
        List<String> afterParagraphs = adapter.read(out, DocumentFormat.DOCX,
                DocumentReadRequest.range("paragraph:1-6", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        assertEquals(beforeParagraphs, afterParagraphs, "正文段落不得变化");
        List<String> expectedCells = new ArrayList<>(beforeCells);
        expectedCells.set(4, "85");
        List<String> afterCells = adapter.read(out, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1", 6000)).fragments().stream().map(DocumentFragment::body).toList();
        assertEquals(expectedCells, afterCells);
        assertOnlyDocumentEntryChanged(beforeZip, out, "set_table_cell");
    }

    @Test
    void setTableCellSupportsR1C1EmptyCellAndClearing() throws Exception {
        Path source = WordTestDocuments.rich(tempDir, "rich.docx");
        Path r1c1Out = freshOutput("cell-r1c1.docx");
        DocumentMutationDraft r1c1 = adapter.mutate(source, r1c1Out, DocumentFormat.DOCX,
                cellRequest("table:1!R3C2", "90", "95"), List.of());
        assertEquals("表格 1!B3 从『90』改为『95』，其余单元格与表格结构不变", r1c1.summary());
        assertEquals("95", adapter.read(r1c1Out, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1!B3", 6000)).fragments().get(0).body());

        Path emptyDoc = tempDir.resolve("empty-cell.docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("空单元格表格");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).getParagraphs().get(0).createRun().setText("A");
            table.getRow(0).getCell(1).getParagraphs().get(0).createRun().setText("B");
            table.getRow(1).getCell(0).getParagraphs().get(0).createRun().setText("C");
            try (OutputStream out = Files.newOutputStream(emptyDoc)) {
                doc.write(out);
            }
        }
        Path emptyOut = freshOutput("empty-cell-out.docx");
        DocumentMutationDraft emptyDraft = adapter.mutate(emptyDoc, emptyOut, DocumentFormat.DOCX,
                cellRequest("table:1!B2", "", "新增内容"), List.of());
        assertEquals("表格 1!B2 从『（空）』改为『新增内容』，其余单元格与表格结构不变", emptyDraft.summary());
        try (InputStream in = Files.newInputStream(emptyOut); XWPFDocument reopened = new XWPFDocument(in)) {
            XWPFTableCell cell = reopened.getTables().get(0).getRow(1).getCell(1);
            assertEquals("新增内容", cell.getText());
            assertEquals(1, cell.getParagraphs().size());
            assertEquals(1, cell.getParagraphs().get(0).getRuns().size());
        }
        Path clearOut = freshOutput("clear-cell-out.docx");
        DocumentMutationDraft clearDraft = adapter.mutate(source, clearOut, DocumentFormat.DOCX,
                cellRequest("table:1!B2", "80", ""), List.of());
        assertEquals("表格 1!B2 从『80』改为『（空）』，其余单元格与表格结构不变", clearDraft.summary());
        try (InputStream in = Files.newInputStream(clearOut); XWPFDocument reopened = new XWPFDocument(in)) {
            XWPFTableCell cell = reopened.getTables().get(0).getRow(1).getCell(1);
            assertEquals("", cell.getText());
            assertTrue(cell.getParagraphs().get(0).getRuns().get(0).isBold(), "清空文本后保留原 run 样式");
        }
    }

    @Test
    void setTableCellRejectsMergedComplexMismatchAndInvalidLocations() throws Exception {
        Path merged = WordTestDocuments.merged(tempDir, "merged.docx");
        Path out = freshOutput("cell-rejected.docx");
        SprigException mergedAnchor = assertThrows(SprigException.class, () -> adapter.mutate(merged, out,
                DocumentFormat.DOCX, cellRequest("table:1!A1", "合并表头", "新表头"), List.of()));
        assertTrue(mergedAnchor.getMessage().contains("合并单元格") && mergedAnchor.getMessage().contains("不支持写入"),
                mergedAnchor.getMessage());
        SprigException coveredH = assertThrows(SprigException.class, () -> adapter.mutate(merged, out,
                DocumentFormat.DOCX, cellRequest("table:1!B1", "合并表头", "新表头"), List.of()));
        assertTrue(coveredH.getMessage().contains("合并单元格区域") && coveredH.getMessage().contains("A1"), coveredH.getMessage());
        SprigException mergedVertical = assertThrows(SprigException.class, () -> adapter.mutate(merged, out,
                DocumentFormat.DOCX, cellRequest("table:1!A3", "跨行内容", "新内容"), List.of()));
        assertTrue(mergedVertical.getMessage().contains("合并单元格"), mergedVertical.getMessage());
        SprigException coveredV = assertThrows(SprigException.class, () -> adapter.mutate(merged, out,
                DocumentFormat.DOCX, cellRequest("table:1!A4", "跨行内容", "新内容"), List.of()));
        assertTrue(coveredV.getMessage().contains("合并单元格区域"), coveredV.getMessage());
        assertEquals(0, Files.size(out));
        // 合并表格中的普通单元格仍允许写入
        Path mergedOut = freshOutput("merged-normal.docx");
        DocumentMutationDraft normal = adapter.mutate(merged, mergedOut, DocumentFormat.DOCX,
                cellRequest("table:1!B2", "分数", "得分"), List.of());
        assertEquals("表格 1!B2 从『分数』改为『得分』，其余单元格与表格结构不变", normal.summary());
        assertTrue(adapter.read(mergedOut, DocumentFormat.DOCX, DocumentReadRequest.range("table:1!B2", 6000))
                .fragments().get(0).body().equals("得分"));
        // 合并结构读回仍未变
        var mergedWhole = adapter.read(mergedOut, DocumentFormat.DOCX, DocumentReadRequest.range("table:1", 6000));
        assertEquals(List.of("合并表头", "姓名", "得分", "跨行内容", "80", "90"),
                mergedWhole.fragments().stream().map(DocumentFragment::body).toList());

        Path complexTable = WordTestDocuments.complexTable(tempDir, "complex-table.docx");
        SprigException multiRun = assertThrows(SprigException.class, () -> adapter.mutate(complexTable, out,
                DocumentFormat.DOCX, cellRequest("table:1!B1", "多run", "新值"), List.of()));
        assertTrue(multiRun.getMessage().contains("run") && multiRun.getMessage().contains("2 个"),
                multiRun.getMessage());
        SprigException multiParagraph = assertThrows(SprigException.class, () -> adapter.mutate(complexTable, out,
                DocumentFormat.DOCX, cellRequest("table:1!A2", "第一段\n第二段", "新值"), List.of()));
        assertTrue(multiParagraph.getMessage().contains("2 个段落"), multiParagraph.getMessage());
        SprigException fieldCell = assertThrows(SprigException.class, () -> adapter.mutate(complexTable, out,
                DocumentFormat.DOCX, cellRequest("table:1!B2", "1", "2"), List.of()));
        assertTrue(fieldCell.getMessage().contains("域"), fieldCell.getMessage());
        assertTrue(fieldCell.getMessage().contains("复杂结构"), fieldCell.getMessage());
        assertEquals(0, Files.size(out));
        // 同一复杂表格里的普通单元格仍可写
        Path plainCellOut = freshOutput("complex-table-normal.docx");
        DocumentMutationDraft plainCell = adapter.mutate(complexTable, plainCellOut, DocumentFormat.DOCX,
                cellRequest("table:1!A1", "普通", "已改"), List.of());
        assertEquals("表格 1!A1 从『普通』改为『已改』，其余单元格与表格结构不变", plainCell.summary());
        assertEquals("第一段\n第二段", adapter.read(complexTable, DocumentFormat.DOCX,
                DocumentReadRequest.range("table:1!A2", 6000)).fragments().get(0).body());

        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        SprigException mismatch = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!B2", "99", "85"), List.of()));
        assertTrue(mismatch.getMessage().contains("旧值不一致") && mismatch.getMessage().contains("80")
                && mismatch.getMessage().contains("99"), mismatch.getMessage());
        SprigException noTable = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:9!B2", "80", "85"), List.of()));
        assertTrue(noTable.getMessage().contains("不存在") && noTable.getMessage().contains("1 个表格"), noTable.getMessage());
        SprigException outOfBounds = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!D5", "x", "y"), List.of()));
        assertTrue(outOfBounds.getMessage().contains("超出表格") && outOfBounds.getMessage().contains("3 行 × 3 列"),
                outOfBounds.getMessage());
        SprigException region = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!A1:C2", "姓名", "x"), List.of()));
        assertTrue(region.getMessage().contains("单个单元格"), region.getMessage());
        SprigException noRef = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1", "x", "y"), List.of()));
        assertTrue(noRef.getMessage().contains("table:1!B2"), noRef.getMessage());
        SprigException badRow = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!R0C1", "x", "y"), List.of()));
        assertTrue(badRow.getMessage().contains("正整数") || badRow.getMessage().contains("解析"), badRow.getMessage());
        SprigException newline = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!B2", "80", "85\n第二行"), List.of()));
        assertTrue(newline.getMessage().contains("控制字符") && newline.getMessage().contains("换行"), newline.getMessage());
        SprigException nullOld = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!B2", null, "85"), List.of()));
        assertTrue(nullOld.getMessage().contains("expectedOldValue"), nullOld.getMessage());
        SprigException nullNew = assertThrows(SprigException.class, () -> adapter.mutate(rich, out,
                DocumentFormat.DOCX, cellRequest("table:1!B2", "80", null), List.of()));
        assertTrue(nullNew.getMessage().contains("newValue"), nullNew.getMessage());
        assertEquals(0, Files.size(out));
    }

    @Test
    void mutateValidatesOperationSourceAndFormat() throws Exception {
        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        Path out = freshOutput("validate.docx");
        SprigException samePath = assertThrows(SprigException.class, () -> adapter.mutate(rich, rich,
                DocumentFormat.DOCX, replaceRequest("paragraph:2", "80", "85"), List.of()));
        assertTrue(samePath.getMessage().contains("不能与源文件相同"), samePath.getMessage());
        SprigException missingSource = assertThrows(SprigException.class, () -> adapter.mutate(
                tempDir.resolve("no-such.docx"), out, DocumentFormat.DOCX,
                replaceRequest("paragraph:2", "80", "85"), List.of()));
        assertTrue(missingSource.getMessage().contains("不存在"), missingSource.getMessage());
        assertThrows(SprigException.class, () -> adapter.mutate(rich, out, DocumentFormat.DOC, 
                replaceRequest("paragraph:2", "80", "85"), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(null, out, DocumentFormat.DOC,
                createRequest("正文", Map.of()), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(null, out, DocumentFormat.DOCX,
                createRequest("正文", Map.of()), List.of(rich)));
    }

    // ---------- helpers ----------

    private Path freshOutput(String name) throws IOException {
        Path out = tempDir.resolve(name);
        Files.deleteIfExists(out);
        return Files.createFile(out);
    }

    private DocumentMutationRequest replaceRequest(String location, String oldValue, String newValue) {
        return new DocumentMutationRequest("rich.docx", "replace_text", "", location, oldValue, newValue,
                Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false);
    }

    private DocumentMutationRequest cellRequest(String location, String oldValue, String newValue) {
        return new DocumentMutationRequest("rich.docx", "set_table_cell", "", location, oldValue, newValue,
                Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false);
    }

    private DocumentMutationRequest createRequest(String newValue, Map<String, String> values) {
        return new DocumentMutationRequest("new.docx", "create", "", "", null, newValue, values,
                List.of(), List.of(), List.of(), "new.docx", BackupMode.NONE, false);
    }

    private List<String> physicalCellTexts(XWPFTable table) {
        List<String> texts = new ArrayList<>();
        for (int r = 0; r < table.getNumberOfRows(); r++) {
            for (var cell : table.getRow(r).getTableCells()) {
                texts.add(cell.getText());
            }
        }
        return texts;
    }

    private Map<String, String> zipDigests(Path file) throws IOException {
        Map<String, String> digests = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                if (entry.isDirectory()) {
                    continue;
                }
                MessageDigest sha = MessageDigest.getInstance("SHA-256");
                try (InputStream in = zip.getInputStream(entry)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        sha.update(buffer, 0, read);
                    }
                }
                digests.put(entry.getName(), HexFormat.of().formatHex(sha.digest()));
            }
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
        return digests;
    }

    private void assertOnlyDocumentEntryChanged(Map<String, String> before, Path outputFile, String context) throws IOException {
        Map<String, String> after = zipDigests(outputFile);
        assertEquals(before.keySet(), after.keySet(), context + ": ZIP 条目集合必须一致");
        List<String> changed = new ArrayList<>();
        for (String name : before.keySet()) {
            if (!before.get(name).equals(after.get(name))) {
                changed.add(name);
            }
        }
        assertEquals(List.of("word/document.xml"), changed, context + ": 仅 word/document.xml 可变");
        assertTrue(after.keySet().stream().anyMatch(name -> name.startsWith("word/media/")));
        assertTrue(after.keySet().stream().anyMatch(name -> name.contains("_rels/")));
    }
}
