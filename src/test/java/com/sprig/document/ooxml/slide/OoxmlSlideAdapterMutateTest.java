package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGraphicFrame;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static com.sprig.document.ooxml.slide.PptxFileAssertions.anchorOf;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.anchors;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.assertOnlyTextChanged;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.assertPackageInvariants;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.body;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.descriptions;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.hex;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.notesText;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.paragraphCount;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.rPrXml;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.shapeText;
import static com.sprig.document.ooxml.slide.PptxFileAssertions.text;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PPTX 新建与 set_shape_text：旧值校验、样式/几何保持、溢出提示、复杂对象拒绝与 ZIP 不变量。 */
class OoxmlSlideAdapterMutateTest {

    @TempDir
    Path dir;

    private final OoxmlSlideAdapter adapter = new OoxmlSlideAdapter();
    private static final DocumentFormat PPTX = DocumentFormat.PPTX;
    private Path rich;

    @BeforeEach
    void setUp() throws IOException {
        rich = dir.resolve("rich.pptx");
        PptxTestFixtures.createRichDeck(rich);
    }

    @Test
    void createFromJsonWritesVerifiedDeck() throws IOException {
        Path out = empty("created.pptx");
        String json = "{\"slides\":[{\"title\":\"新建标题一\",\"bullets\":[\"要点甲\",\"要点乙\"],"
                + "\"notes\":\"备注甲\\n备注第二行\"},{\"title\":\"仅标题页\"}]}";
        DocumentMutationDraft draft = adapter.mutate(null, out, PPTX, createRequest(json), List.of());
        assertTrue(draft.summary().contains("新建") && draft.summary().contains("2 张"), draft.summary());
        assertTrue(draft.warnings().isEmpty(), draft.warnings().toString());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("重开核对")));

        try (XMLSlideShow saved = new XMLSlideShow(Files.newInputStream(out))) {
            assertEquals(2, saved.getSlides().size());
            XSLFSlide first = saved.getSlides().get(0);
            assertEquals("新建标题一", text(first, Placeholder.TITLE));
            XSLFTextShape body = body(first);
            assertEquals(2, body.getTextParagraphs().size());
            for (int i = 0; i < 2; i++) {
                XSLFTextParagraph paragraph = body.getTextParagraphs().get(i);
                assertEquals(i == 0 ? "要点甲" : "要点乙", paragraph.getText());
                assertTrue(paragraph.isBullet());
            }
            assertEquals("备注甲\n备注第二行", notesText(out, 1));
            XSLFSlide second = saved.getSlides().get(1);
            assertEquals("仅标题页", text(second, Placeholder.TITLE));
            assertEquals(1, second.getShapes().size());
            assertFalse(second.getShapes().stream().anyMatch(s -> s instanceof XSLFTextShape t && t.getText().contains("Click to edit")));
        }
        assertFalse(adapter.inspect(out, PPTX).activeContent());
        DocumentReadResult read = adapter.read(out, PPTX, DocumentReadRequest.range("slides:1-2", 6000));
        assertTrue(read.fragments().get(0).body().contains("要点甲\n要点乙"));
        assertTrue(read.fragments().get(0).body().contains("备注甲\n备注第二行"));
        assertTrue(read.fragments().get(1).body().contains("[形状 1 | 标题] 仅标题页"));
        assertFalse(read.fragments().get(1).body().contains("Click to edit"));

        // 新建结果应可继续按备注定位修改。
        Path edited = empty("created-edited.pptx");
        DocumentMutationDraft noteEdit = adapter.mutate(out, edited, PPTX,
                editRequest("slide:1!notes", "备注甲\n备注第二行", "新备注内容"), List.of());
        assertTrue(noteEdit.summary().contains("备注"));
        assertEquals("新备注内容", notesText(edited, 1));
    }

    @Test
    void createFromPlainTextLines() throws IOException {
        Path out = empty("plain.pptx");
        DocumentMutationDraft draft = adapter.mutate(null, out, PPTX,
                createRequest("纯文本标题一\n\n  纯文本标题二  \n"), List.of());
        assertTrue(draft.summary().contains("2 张"));
        assertEquals(2, adapter.inspect(out, PPTX).pageCount());
        assertEquals("纯文本标题一", shapeText(out, 1, 1));
        assertEquals("纯文本标题二", shapeText(out, 2, 1));
        assertFalse(adapter.inspect(out, PPTX).activeContent());
    }

    @Test
    void createRejectsBlankInvalidAndOverlongValues() throws IOException {
        String longTitle = "标".repeat(201);
        String longBullet = "点".repeat(501);
        String longNotes = "注".repeat(5001);
        List<String> badValues = List.of(
                "   ",
                "{\"slides\":[]}",
                "{\"slides\":[{\"title\":\"   \"}]}",
                "{\"slides\":[{\"title\":\"" + longTitle + "\"}]}",
                "{\"slides\":[{\"title\":\"T\",\"bullets\":[\"   \"]}]}",
                "{\"slides\":[{\"title\":\"T\",\"bullets\":[\"" + longBullet + "\"]}]}",
                "{\"slides\":[{\"title\":\"T\",\"notes\":\"" + longNotes + "\"}]}",
                "{\"slides\":[}",
                "[{\"title\":\"T\"}]",
                "{\"slides\":[{\"title\":\"T\",\"unknown\":1}]}",
                "{\"slides\":[{\"title\":\"T\",\"bullets\":\"not-array\"}]}");
        int index = 0;
        for (String bad : badValues) {
            Path out = empty("bad-create-" + index++ + ".pptx");
            SprigException error = assertThrows(SprigException.class,
                    () -> adapter.mutate(null, out, PPTX, createRequest(bad), List.of()), bad);
            assertFalse(error.getMessage().isBlank());
            assertEquals(0, Files.size(out), "校验失败时不应写出文件: " + bad);
        }
        Path out = empty("bad-create-null.pptx");
        assertThrows(SprigException.class, () -> adapter.mutate(null, out, PPTX, createRequest(null), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX, createRequest("标题"), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(null, out, PPTX,
                new DocumentMutationRequest("", "set_shape_text", "", "slide:1!title", "a", "b", null, null, null, null, "", null, false),
                List.of()));
        assertEquals(0, Files.size(out));
    }

    @Test
    void setShapeTextSimpleReplacesRunAndPreservesStyleAndGeometry() throws IOException {
        Path out = empty("simple.pptx");
        byte[] sourceBytes = Files.readAllBytes(rich);
        String styleBefore = rPrXml(rich, 2, 3, 0);
        String anchorBefore = anchors(rich).get(1);
        assertEquals(PptxTestFixtures.SIMPLE_OLD, shapeText(rich, 2, 3));
        assertFalse(styleBefore.isBlank());

        DocumentMutationDraft draft = adapter.mutate(rich, out, PPTX,
                editRequest("slide:2!shape:3", PptxTestFixtures.SIMPLE_OLD, PptxTestFixtures.SIMPLE_NEW), List.of());
        assertEquals("第 2 张 · 形状 3 『可替换的原始文本』改为『更新后的文本』", draft.summary());
        assertTrue(draft.warnings().isEmpty(), draft.warnings().toString());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("其余形状文本与全部形状几何未变")));
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("内容摘要与 ZIP 条目集合未变")));

        assertEquals(PptxTestFixtures.SIMPLE_NEW, shapeText(out, 2, 3));
        assertEquals(styleBefore, rPrXml(out, 2, 3, 0), "单段单 run 替换应保留原 run 字符属性");
        assertEquals(anchorBefore, anchors(out).get(1), "目标形状锚点不得变化");
        assertOnlyTextChanged(descriptions(rich), descriptions(out), 2, 3, PptxTestFixtures.SIMPLE_NEW);
        assertEquals(anchors(rich), anchors(out));
        assertPackageInvariants(rich, out);
        assertEquals(hex(sourceBytes), hex(Files.readAllBytes(rich)), "源文件不得被直接修改");
    }

    @Test
    void setShapeTextRejectsOldValueMismatchWithoutWriting() throws IOException {
        Path out = empty("mismatch.pptx");
        byte[] before = Files.readAllBytes(rich);
        SprigException mismatch = assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX,
                editRequest("slide:2!shape:3", "错误的旧值", "新值"), List.of()));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
        assertTrue(mismatch.getMessage().contains("expectedOldValue"), mismatch.getMessage());
        assertEquals(0, Files.size(out), "旧值不一致时不得写出");
        assertEquals(hex(before), hex(Files.readAllBytes(rich)));

        assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX,
                editRequest("slide:2!shape:3", null, "新值"), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX,
                editRequest("slide:2!shape:3", PptxTestFixtures.SIMPLE_OLD, null), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX,
                editRequest("slide:2!shape:3", PptxTestFixtures.SIMPLE_OLD, "长".repeat(10_001)), List.of()));
        assertEquals(0, Files.size(out));
    }

    @Test
    void setShapeTextSupportsTitleBodyAndNotes() throws IOException {
        Path titleOut = empty("title.pptx");
        DocumentMutationDraft titleDraft = adapter.mutate(rich, titleOut, PPTX,
                editRequest("slide:2!title", "第二页 · 表格与文本", "新的第二页标题"), List.of());
        assertTrue(titleDraft.summary().contains("标题（形状 1）"), titleDraft.summary());
        assertEquals("新的第二页标题", shapeText(titleOut, 2, 1));
        assertTrue(shapeText(titleOut, 2, 2).startsWith("Alpha 关键字在正文中"));
        assertPackageInvariants(rich, titleOut);

        Path bodyOut = empty("body.pptx");
        DocumentMutationDraft bodyDraft = adapter.mutate(rich, bodyOut, PPTX,
                editRequest("slide:2!body", "Alpha 关键字在正文中\r\n多段文本示例", "新正文第一段\n新正文第二段"), List.of());
        assertTrue(bodyDraft.summary().contains("正文（形状 2）"), bodyDraft.summary());
        assertTrue(bodyDraft.warnings().stream().anyMatch(w -> w.contains("样式") && w.contains("简化")));
        assertEquals("新正文第一段\n新正文第二段", shapeText(bodyOut, 2, 2));
        assertEquals("第二页 · 表格与文本", shapeText(bodyOut, 2, 1));
        assertEquals(2, paragraphCount(bodyOut, 2, 2));
        assertFalse(anchorOf(bodyOut, 2, 2).isBlank());

        Path notesOut = empty("notes.pptx");
        String oldNotes = "第一页备注：Alpha 关键字出现在备注中\n第二行备注";
        DocumentMutationDraft notesDraft = adapter.mutate(rich, notesOut, PPTX,
                editRequest("slide:1!notes", oldNotes.replace("\n", "\r\n"), "修改后的备注\n第二行仍在"), List.of());
        assertTrue(notesDraft.summary().contains("备注"), notesDraft.summary());
        assertEquals("修改后的备注\n第二行仍在", notesText(notesOut, 1));
        assertOnlyTextChanged(descriptions(rich), descriptions(notesOut), 2, 3, PptxTestFixtures.SIMPLE_OLD);
        assertEquals(anchors(rich), anchors(notesOut));
        assertPackageInvariants(rich, notesOut);

        SprigException noNotes = assertThrows(SprigException.class, () -> adapter.mutate(rich, empty("no-notes.pptx"), PPTX,
                editRequest("slide:2!notes", "", "无备注可改"), List.of()));
        assertTrue(noNotes.getMessage().contains("没有备注"), noNotes.getMessage());
    }

    @Test
    void setShapeTextComplexMultiRunWarnsAndPreservesFirstRunStyle() throws IOException {
        Path out = empty("multi-run.pptx");
        String firstRunBefore = rPrXml(rich, 3, 3, 0);
        assertEquals(PptxTestFixtures.MULTI_RUN_OLD, shapeText(rich, 3, 3));
        DocumentMutationDraft draft = adapter.mutate(rich, out, PPTX,
                editRequest("slide:3!shape:3", PptxTestFixtures.MULTI_RUN_OLD, "新的多行文本\n第二行"), List.of());
        assertTrue(draft.summary().startsWith("第 3 张 · 形状 3 "), draft.summary());
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("样式") && w.contains("简化")), draft.warnings().toString());
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("文字可能溢出形状")), draft.warnings().toString());
        assertEquals("新的多行文本\n第二行", shapeText(out, 3, 3));
        assertEquals(2, paragraphCount(out, 3, 3));
        assertEquals(firstRunBefore, rPrXml(out, 3, 3, 0), "首段首个 run 的字符样式应保留");
        assertEquals(anchors(rich), anchors(out));
        assertOnlyTextChanged(descriptions(rich), descriptions(out), 3, 3, "新的多行文本\n第二行");
        assertPackageInvariants(rich, out);
    }

    @Test
    void setShapeTextMultiParagraphCollapsesWhenLineCountDecreases() throws IOException {
        Path out = empty("multi-para.pptx");
        String firstRunBefore = rPrXml(rich, 3, 4, 0);
        DocumentMutationDraft draft = adapter.mutate(rich, out, PPTX,
                editRequest("slide:3!shape:4", PptxTestFixtures.MULTI_PARA_OLD, "合并为一段"), List.of());
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("样式") && w.contains("简化")), draft.warnings().toString());
        assertEquals("合并为一段", shapeText(out, 3, 4));
        assertEquals(1, paragraphCount(out, 3, 4));
        assertEquals(firstRunBefore, rPrXml(out, 3, 4, 0));
        assertEquals(anchors(rich), anchors(out));
        assertOnlyTextChanged(descriptions(rich), descriptions(out), 3, 4, "合并为一段");
    }

    @Test
    void setShapeTextWarnsWhenNewTextMayOverflowShape() throws IOException {
        Path out = empty("overflow.pptx");
        String longText = "这是一段非常长的替换文字，用来验证形状容量估算与溢出提醒。".repeat(4);
        DocumentMutationDraft draft = adapter.mutate(rich, out, PPTX,
                editRequest("slide:3!shape:5", PptxTestFixtures.OVERFLOW_OLD, longText), List.of());
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("文字可能溢出形状")), draft.warnings().toString());
        assertTrue(draft.warnings().stream().noneMatch(w -> w.contains("样式") && w.contains("简化")), "单段单 run 不应误报样式简化");
        assertEquals(longText, shapeText(out, 3, 5));
        assertEquals(anchorOf(rich, 3, 5), anchorOf(out, 3, 5));
        assertPackageInvariants(rich, out);
    }

    @Test
    void setShapeTextRejectsComplexObjectsAndMalformedLocations() throws IOException {
        Map<String, String> rejections = Map.of(
                "slide:1!shape:3", "表格",
                "slide:1!shape:4", "图片",
                "slide:1!shape:5", "图表",
                "slide:3!shape:6", "组合");
        int i = 0;
        for (Map.Entry<String, String> entry : new TreeMap<>(rejections).entrySet()) {
            Path out = empty("reject-object-" + i++ + ".pptx");
            SprigException error = assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX,
                    editRequest(entry.getKey(), "任意旧值", "任意新值"), List.of()), entry.getKey());
            assertTrue(error.getMessage().contains(entry.getValue()), error.getMessage());
            assertTrue(error.getMessage().contains("不支持"), error.getMessage());
            assertEquals(0, Files.size(out));
        }
        for (String bad : List.of("slide:1!shape:99", "slide:1!table:1!A1", "slide:1!foo", "slide:1", "slide:0!title", "slides:1-2!title", "slide:1!shape:0")) {
            Path out = empty("reject-location-" + i++ + ".pptx");
            SprigException error = assertThrows(SprigException.class, () -> adapter.mutate(rich, out, PPTX,
                    editRequest(bad, "a", "b"), List.of()), bad);
            assertFalse(error.getMessage().isBlank());
            assertEquals(0, Files.size(out));
        }
        assertThrows(SprigException.class, () -> adapter.mutate(rich, empty("reject-title.pptx"), PPTX,
                editRequest("slide:1!shape:99", "a", "b"), List.of()));
    }

    @Test
    void mutateRejectsActiveContentEncryptedAndCorruptSources() throws IOException {
        Path macro = dir.resolve("macro.pptx");
        PptxTestFixtures.writeMacroCopy(rich, macro);
        Path out = empty("macro-out.pptx");
        SprigException macroError = assertThrows(SprigException.class,
                () -> adapter.mutate(macro, out, PPTX, editRequest("slide:2!shape:3", PptxTestFixtures.SIMPLE_OLD, "新值"), List.of()));
        assertTrue(macroError.getMessage().contains("活动内容") || macroError.getMessage().contains("宏"), macroError.getMessage());
        assertEquals(0, Files.size(out));

        Path activeX = dir.resolve("activex.pptx");
        PptxTestFixtures.writeActiveXCopy(rich, activeX);
        assertThrows(SprigException.class,
                () -> adapter.mutate(activeX, out, PPTX, editRequest("slide:2!shape:3", PptxTestFixtures.SIMPLE_OLD, "新值"), List.of()));

        Path encrypted = dir.resolve("encrypted.pptx");
        PptxTestFixtures.writeFakeEncryptedOle(encrypted);
        SprigException encryptedError = assertThrows(SprigException.class,
                () -> adapter.mutate(encrypted, out, PPTX, editRequest("slide:2!shape:3", "a", "b"), List.of()));
        assertTrue(encryptedError.getMessage().contains("已加密"), encryptedError.getMessage());

        Path garbage = dir.resolve("garbage.pptx");
        Files.writeString(garbage, "not a presentation");
        assertThrows(SprigException.class, () -> adapter.mutate(garbage, out, PPTX, editRequest("slide:2!shape:3", "a", "b"), List.of()));

        Path badOp = empty("bad-op.pptx");
        assertThrows(SprigException.class, () -> adapter.mutate(rich, badOp, PPTX,
                new DocumentMutationRequest("rich.pptx", "delete_slide", "", "slide:1", null, null, null, null, null, null, "", null, false), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(rich, badOp, DocumentFormat.DOCX,
                editRequest("slide:2!shape:3", "a", "b"), List.of()));
        assertThrows(SprigException.class, () -> adapter.mutate(null, badOp, PPTX, createRequest("{\"slides\":[{\"title\":\"T\"}]}"), List.of(rich)));
        assertEquals(0, Files.size(badOp));
    }

    private static DocumentMutationRequest createRequest(String newValue) {
        return new DocumentMutationRequest("", "create", "", "", null, newValue, null, null, null, null, "", null, false);
    }

    private static DocumentMutationRequest editRequest(String location, String oldValue, String newValue) {
        return new DocumentMutationRequest("rich.pptx", "set_shape_text", "", location, oldValue, newValue,
                null, null, null, null, "", null, false);
    }

    private Path empty(String name) throws IOException {
        return Files.createFile(dir.resolve(name));
    }
}
