package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.BackupMode;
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
import com.sprig.domain.document.DocumentVisualResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ODP 适配器：新建、概览/整页与局部读取/续读、检索可回读、文本框替换与溢出/几何/媒体不变量、整页渲染拒绝。 */
class OdfSlideAdapterTest {

    private static final OdfSlideAdapter ADAPTER = new OdfSlideAdapter();

    private static DocumentMutationRequest request(String operation, String path, String location,
                                                    String expectedOld, String newValue) {
        return new DocumentMutationRequest(path, operation, "", location, expectedOld, newValue, Map.of(),
                List.of(), List.of(), List.of(), "", BackupMode.AUTO, false);
    }

    private static String error(org.junit.jupiter.api.function.Executable executable) {
        SprigException exception = assertThrows(SprigException.class, executable);
        assertNotNull(exception.getMessage());
        return exception.getMessage();
    }

    private static String body(DocumentReadResult result) {
        return result.fragments().stream().map(DocumentFragment::body).reduce("", (a, b) -> a + b);
    }

    private static Path createDeck(Path dir) throws Exception {
        Path file = dir.resolve("deck.odp");
        String json = "{\"slides\":[{\"title\":\"标题一\",\"bullets\":[\"要点甲\",\"要点乙\"],\"notes\":\"备注一\"},"
                + "{\"title\":\"标题二\",\"bullets\":[\"要点丙\"]}]}";
        ADAPTER.mutate(null, file, DocumentFormat.ODP, request("create", "deck.odp", "", null, json), List.of());
        return file;
    }

    @Test
    void createInspectOverviewAndReadZones(@TempDir Path dir) throws Exception {
        Path deck = createDeck(dir);
        DocumentInspection inspection = ADAPTER.inspect(deck, DocumentFormat.ODP);
        assertEquals(DocumentFormat.ODP, inspection.format());
        assertEquals(2, inspection.pageCount());
        assertEquals("slide:1", inspection.defaultLocation());
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertEquals("幻灯片 2 页 · 形状 4 · 表格 0 · 图片 0 · 备注 1 页 ｜ 标题一 · 第 1 页", inspection.excerpt());
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("无整页视觉渲染")), inspection.missing().toString());
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("图表")), inspection.missing().toString());

        DocumentReadResult overview = ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.overview(3000));
        assertTrue(overview.complete());
        String overviewText = overview.fragments().get(0).body();
        assertTrue(overviewText.contains("幻灯片：2 页；顶层形状/文本框：4 个；表格：0 个；图片：0 张；含备注页：1 页"), overviewText);
        assertTrue(overviewText.contains("- slide:1 · 标题：标题一 ｜ 形状 2（文本框 2、表格 0、图片 0）｜ 备注：有"), overviewText);
        assertTrue(overviewText.contains("- slide:2 · 标题：标题二 ｜ 形状 2（文本框 2、表格 0、图片 0）｜ 备注：无"), overviewText);

        DocumentReadResult slide1 = ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:1", 4000));
        assertTrue(slide1.complete());
        String text = slide1.fragments().get(0).body();
        assertTrue(text.contains("第 1 页（slide:1） · 标题：标题一"), text);
        assertTrue(text.contains("[slide:1!title · 标题]\n标题一"), text);
        assertTrue(text.contains("[slide:1!body · 正文]\n要点甲\n要点乙"), text);
        assertTrue(text.contains("[slide:1!notes · 备注]\n备注一"), text);
        DocumentReadResult both = ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slides:1-2", 4000));
        assertTrue(both.complete());
        assertEquals(2, both.fragments().size());
        assertTrue(body(both).contains("标题二"));
        assertFalse(body(both).contains("[slide:2!notes · 备注]"), "第 2 页无备注不应输出备注区块");

        assertEquals("[slide:1!title · 标题]\n标题一\n",
                ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!title", 2000)).fragments().get(0).body());
        assertTrue(ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!body", 2000)).fragments().get(0).body()
                .contains("要点甲\n要点乙"));
        assertTrue(ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!notes", 2000)).fragments().get(0).body()
                .contains("备注一"));
        assertEquals("[slide:1!body · 正文]\n要点甲\n要点乙\n",
                ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!frame:2", 2000)).fragments().get(0).body());
        assertTrue(ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:2!notes", 2000)).fragments().get(0).body()
                .contains("没有备注"));

        assertTrue(error(() -> ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:9", 2000))).contains("超出范围"));
        assertTrue(error(() -> ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!frame:9", 2000))).contains("没有 frame:9"));
        assertTrue(error(() -> ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slides:2-1", 2000))).contains("颠倒"));
        assertTrue(error(() -> ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("page:1", 2000))).contains("不支持"));
    }

    @Test
    void longSlideContentContinuationWithinBudget(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("long.odp");
        String longBullet = "字".repeat(1200);
        String json = "{\"slides\":[{\"title\":\"长页\",\"bullets\":[\"开头\",\"" + longBullet + "\"],\"notes\":\"备注\"}]}";
        ADAPTER.mutate(null, file, DocumentFormat.ODP, request("create", "long.odp", "", null, json), List.of());
        DocumentReadResult full = ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.range("slide:1", 6000));
        assertTrue(full.complete());
        String expected = full.fragments().get(0).body();
        assertTrue(expected.length() > 1200);

        DocumentReadResult first = ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.range("slide:1", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertTrue(first.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
        StringBuilder collected = new StringBuilder();
        String cursor = first.continuation();
        int pages = 0;
        while (true) {
            DocumentReadResult page = pages == 0 ? first
                    : ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.continuation(cursor, 500));
            int total = page.fragments().stream().mapToInt(f -> f.body().length()).sum();
            assertTrue(total <= 500, "每页正文不超过预算: " + total);
            page.fragments().forEach(f -> collected.append(f.body()));
            pages++;
            if (page.complete()) {
                assertNull(page.continuation());
                break;
            }
            cursor = page.continuation();
            assertNotNull(cursor);
            assertTrue(pages < 20);
        }
        assertEquals(expected, collected.toString());
        assertTrue(pages >= 3);

        // 局部文本框同样支持续读。
        DocumentReadResult bodyFirst = ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!body", 500));
        assertFalse(bodyFirst.complete());
        String bodyFull = ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!body", 4000)).fragments().get(0).body();
        StringBuilder bodyCollected = new StringBuilder();
        cursor = bodyFirst.continuation();
        DocumentReadResult current = bodyFirst;
        while (true) {
            current.fragments().forEach(f -> bodyCollected.append(f.body()));
            if (current.complete()) {
                break;
            }
            current = ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.continuation(current.continuation(), 500));
        }
        assertEquals(bodyFull, bodyCollected.toString());
        assertTrue(error(() -> ADAPTER.read(file, DocumentFormat.ODP, DocumentReadRequest.continuation("odp1.broken", 500))).contains("游标"));
    }

    @Test
    void richFixtureReadsTablesImagesChartsNotesAndSearchHits(@TempDir Path dir) throws Exception {
        byte[] png = OdfFixtures.png(40, 20, true);
        Path rich = OdfFixtures.writeOdpRich(dir, png, false);
        DocumentInspection inspection = ADAPTER.inspect(rich, DocumentFormat.ODP);
        assertEquals(1, inspection.pageCount());
        assertEquals("幻灯片 1 页 · 形状 5 · 表格 1 · 图片 1 · 备注 1 页 ｜ 总览 · 第 1 页", inspection.excerpt());
        assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("图表") && w.contains("missing")), inspection.warnings().toString());
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("图表")), inspection.missing().toString());

        DocumentReadResult slide = ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range("slide:1", 6000));
        assertTrue(slide.complete());
        String text = slide.fragments().get(0).body();
        assertTrue(text.contains("[slide:1!title · 标题]\n总览"), text);
        assertTrue(text.contains("[slide:1!body · 正文]\n正文说明"), text);
        assertTrue(text.contains("表格「状态表」2 行 × 2 列"), text);
        assertTrue(text.contains("A1=项目 | B1=状态"), text);
        assertTrue(text.contains("A2=表格项 | B2=完成"), text);
        assertTrue(text.contains("[slide:1!frame:3 · 图片]\n图片 image:1 40×20（Pictures/sample.png）"), text);
        assertTrue(text.contains("[slide:1!frame:4 · 形状]\n独立文本框"), text);
        assertTrue(text.contains("[slide:1!frame:5 · 图表]\n图表对象：数据未能提取"), text);
        assertTrue(text.contains("[slide:1!notes · 备注]\n演讲者备注"), text);
        assertTrue(slide.missing().stream().anyMatch(m -> m.contains("部分图表对象的数据未能提取")), slide.missing().toString());
        assertTrue(text.contains("对象：顶层形状/文本框 5 个，表格 1 个，图片 1 张，备注：有"), text);

        assertTrue(ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!frame:2", 2000)).fragments().get(0).body()
                .contains("表格项"));
        assertEquals("[slide:1!frame:4 · 形状]\n独立文本框\n",
                ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!frame:4", 2000)).fragments().get(0).body());
        assertTrue(ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!frame:5", 2000)).fragments().get(0).body()
                .contains("数据未能提取"));
        assertTrue(ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!notes", 2000)).fragments().get(0).body()
                .contains("演讲者备注"));

        // 检索：形状文本、表格单元格、标题、备注；location 命中可回读。
        DocumentSearchResult tableHit = ADAPTER.search(rich, DocumentFormat.ODP,
                new DocumentSearchRequest("表格项", "", 8, "", 2000));
        assertEquals(1, tableHit.hits().size());
        DocumentSearchHit hit = tableHit.hits().get(0);
        assertEquals("slide:1!body", hit.location());
        assertEquals("表格", hit.kind());
        assertTrue(ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range(hit.location(), 2000)).fragments().get(0).body()
                .contains("表格项"));
        DocumentSearchResult freeHit = ADAPTER.search(rich, DocumentFormat.ODP,
                new DocumentSearchRequest("独立", "", 8, "", 2000));
        assertEquals("slide:1!frame:4", freeHit.hits().get(0).location());
        assertEquals("形状文本", freeHit.hits().get(0).kind());
        assertTrue(ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range(freeHit.hits().get(0).location(), 2000))
                .fragments().get(0).body().contains("独立文本框"));
        DocumentSearchResult titleHit = ADAPTER.search(rich, DocumentFormat.ODP,
                new DocumentSearchRequest("总览", "", 8, "", 2000));
        assertEquals("slide:1!title", titleHit.hits().get(0).location());
        assertEquals("标题", titleHit.hits().get(0).kind());
        DocumentSearchResult notesHit = ADAPTER.search(rich, DocumentFormat.ODP,
                new DocumentSearchRequest("演讲者", "", 8, "", 2000));
        assertEquals("slide:1!notes", notesHit.hits().get(0).location());
        assertEquals("备注", notesHit.hits().get(0).kind());
        assertTrue(ADAPTER.read(rich, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!notes", 2000))
                .fragments().get(0).body().contains("演讲者备注"));
        DocumentSearchResult scopedNotes = ADAPTER.search(rich, DocumentFormat.ODP,
                new DocumentSearchRequest("表格", "slide:1!notes", 8, "", 2000));
        assertTrue(scopedNotes.hits().isEmpty(), "notes 作用域不应命中表格单元格");
        DocumentSearchResult scopedBody = ADAPTER.search(rich, DocumentFormat.ODP,
                new DocumentSearchRequest("表格", "slide:1!body", 8, "", 2000));
        assertFalse(scopedBody.hits().isEmpty());
        assertTrue(scopedBody.hits().stream().allMatch(h -> h.location().equals("slide:1!body")));

        // 视觉：只提取嵌入图片；整页/形状定位拒绝。
        DocumentVisualResult visual = ADAPTER.renderVisual(rich, DocumentFormat.ODP, DocumentVisualRequest.parse("image:1"));
        assertEquals("", visual.version());
        assertEquals(1, visual.images().size());
        assertEquals("image:1", visual.images().get(0).location());
        assertEquals(40, visual.images().get(0).width());
        assertEquals(20, visual.images().get(0).height());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(visual.images().get(0).data()));
        assertEquals(20, decoded.getHeight());
        assertTrue(error(() -> ADAPTER.renderVisual(rich, DocumentFormat.ODP, DocumentVisualRequest.parse("slide:1")))
                .contains("不提供整页视觉渲染"));
        assertTrue(error(() -> ADAPTER.renderVisual(rich, DocumentFormat.ODP, DocumentVisualRequest.parse("frame:1")))
                .contains("仅支持 image:N"));
        assertTrue(error(() -> ADAPTER.renderVisual(rich, DocumentFormat.ODP, DocumentVisualRequest.parse("image:2")))
                .contains("超出范围"));

        // 动画标记进入 warnings/missing。
        Path animated = OdfFixtures.writeOdpRich(dir, png, true);
        DocumentInspection animInspection = ADAPTER.inspect(animated, DocumentFormat.ODP);
        assertTrue(animInspection.warnings().stream().anyMatch(w -> w.contains("动画")), animInspection.warnings().toString());
        assertTrue(animInspection.missing().stream().anyMatch(m -> m.contains("动画")), animInspection.missing().toString());
        DocumentReadResult animRead = ADAPTER.read(animated, DocumentFormat.ODP, DocumentReadRequest.overview(2000));
        assertTrue(animRead.fragments().get(0).body().contains("含动画"));
    }

    @Test
    void setFrameTextChecksOldValueGeometryOtherFramesNotesAndMedia(@TempDir Path dir) throws Exception {
        Path deck = createDeck(dir);
        String originalSlide2 = ADAPTER.read(deck, DocumentFormat.ODP, DocumentReadRequest.range("slide:2", 3000)).fragments().get(0).body();

        Path titleOut = dir.resolve("title.odp");
        DocumentMutationDraft titleDraft = ADAPTER.mutate(deck, titleOut, DocumentFormat.ODP,
                request("set_frame_text", "deck.odp", "slide:1!title", "标题一", "新标题一"), List.of());
        assertTrue(titleDraft.summary().contains("title（frame:1）") && titleDraft.summary().contains("新标题一"), titleDraft.summary());
        assertTrue(titleDraft.invariants().stream().anyMatch(i -> i.contains("几何与样式属性未变化")), titleDraft.invariants().toString());
        assertTrue(titleDraft.invariants().stream().anyMatch(i -> i.contains("页数仍为 2")), titleDraft.invariants().toString());
        String titleRead = ADAPTER.read(titleOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!title", 2000)).fragments().get(0).body();
        assertTrue(titleRead.contains("新标题一"), titleRead);
        assertTrue(ADAPTER.read(titleOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!body", 2000)).fragments().get(0).body()
                .contains("要点甲\n要点乙"), "其它框不变");
        assertTrue(ADAPTER.read(titleOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!notes", 2000)).fragments().get(0).body()
                .contains("备注一"), "备注不变");
        assertEquals(originalSlide2, ADAPTER.read(titleOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:2", 3000)).fragments().get(0).body());

        // 正文框：列表项 2 → 3，保留列表与几何，提示多段整体替换。
        Path bodyOut = dir.resolve("body.odp");
        DocumentMutationDraft bodyDraft = ADAPTER.mutate(titleOut, bodyOut, DocumentFormat.ODP,
                request("set_frame_text", "title.odp", "slide:1!body", "要点甲\n要点乙", "要点甲改\n要点乙\n要点丙"), List.of());
        assertTrue(bodyDraft.warnings().stream().anyMatch(w -> w.contains("整体替换为纯文本")), bodyDraft.warnings().toString());
        DocumentReadResult bodyRead = ADAPTER.read(bodyOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!body", 2000));
        assertEquals("[slide:1!body · 正文]\n要点甲改\n要点乙\n要点丙\n", bodyRead.fragments().get(0).body());

        // frame:M 定位：第 2 页 frame:2 是正文框。
        Path frameOut = dir.resolve("frame.odp");
        ADAPTER.mutate(bodyOut, frameOut, DocumentFormat.ODP,
                request("set_frame_text", "body.odp", "slide:2!frame:2", "要点丙", "新要点丙"), List.of());
        assertTrue(ADAPTER.read(frameOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:2!body", 2000)).fragments().get(0).body()
                .contains("新要点丙"));
        assertTrue(ADAPTER.read(frameOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1", 3000)).coverage()
                .startsWith("slide:1"));

        // 溢出提示与异常拒绝路径。
        Path longOut = dir.resolve("long.odp");
        DocumentMutationDraft overflow = ADAPTER.mutate(frameOut, longOut, DocumentFormat.ODP,
                request("set_frame_text", "frame.odp", "slide:2!title", "标题二", "长标题".repeat(40)), List.of());
        assertTrue(overflow.warnings().stream().anyMatch(w -> w.contains("明显变长") && w.contains("溢出")), overflow.warnings().toString());
        assertTrue(error(() -> ADAPTER.mutate(frameOut, dir.resolve("x.odp"), DocumentFormat.ODP,
                request("set_frame_text", "frame.odp", "slide:1!title", "错误旧值", "新"), List.of())).contains("不一致"));
        assertTrue(error(() -> ADAPTER.mutate(frameOut, dir.resolve("x.odp"), DocumentFormat.ODP,
                request("set_frame_text", "frame.odp", "slide:1!title", null, "新"), List.of())).contains("expectedOldValue"));
        assertTrue(error(() -> ADAPTER.mutate(frameOut, dir.resolve("x.odp"), DocumentFormat.ODP,
                request("set_frame_text", "frame.odp", "slide:1!notes", "备注一", "新备注"), List.of())).contains("不支持修改备注"));
        assertTrue(error(() -> ADAPTER.mutate(frameOut, dir.resolve("x.odp"), DocumentFormat.ODP,
                request("set_frame_text", "frame.odp", "slide:2!frame:9", "x", "y"), List.of())).contains("没有 frame:9"));
        Path noTitle = dir.resolve("no-title.odp");
        ADAPTER.mutate(null, noTitle, DocumentFormat.ODP,
                request("create", "no-title.odp", "", null, "{\"slides\":[{\"bullets\":[\"只有要点\"]}]}"), List.of());
        assertTrue(error(() -> ADAPTER.mutate(noTitle, dir.resolve("x.odp"), DocumentFormat.ODP,
                request("set_frame_text", "no-title.odp", "slide:1!title", "x", "y"), List.of())).contains("没有标题框"));
        Path noTitleOut = dir.resolve("no-title-edited.odp");
        ADAPTER.mutate(noTitle, noTitleOut, DocumentFormat.ODP,
                request("set_frame_text", "no-title.odp", "slide:1!body", "只有要点", "改"), List.of());
        assertTrue(ADAPTER.read(noTitleOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1!body", 2000))
                .fragments().get(0).body().contains("改"));

        // 富样本：正文框内含表格；替换文字不动表格/图片，且其余不变量通过。
        byte[] png = OdfFixtures.png(40, 20, false);
        Path rich = OdfFixtures.writeOdpRich(dir, png, false);
        Path richOut = dir.resolve("rich-edited.odp");
        DocumentMutationDraft richDraft = ADAPTER.mutate(rich, richOut, DocumentFormat.ODP,
                request("set_frame_text", "rich.odp", "slide:1!body", "正文说明", "新的正文说明"), List.of());
        assertTrue(richDraft.invariants().stream().anyMatch(i -> i.contains("ZIP 媒体与嵌入对象条目未变化")), richDraft.invariants().toString());
        String richText = ADAPTER.read(richOut, DocumentFormat.ODP, DocumentReadRequest.range("slide:1", 6000)).fragments().get(0).body();
        assertTrue(richText.contains("新的正文说明"), richText);
        assertTrue(richText.contains("A2=表格项 | B2=完成"), "正文框内表格应保持不变");
        assertTrue(richText.contains("图片 image:1 40×20"), "图片应保持不变");
        assertTrue(richText.contains("[slide:1!notes · 备注]\n演讲者备注"), richText);
    }

    @Test
    void createValidationAndSecurityRejections(@TempDir Path dir) throws Exception {
        Path bad = dir.resolve("bad.odp");
        List<String> invalid = List.of(
                "{\"slides\":[]}",
                "{\"slides\":[{\"title\":1}]}",
                "{\"slides\":[{\"title\":\"a\\nb\"}]}",
                "{\"slides\":[{\"bullets\":[\"a\\nb\"]}]}",
                "{\"slides\":[{\"bullets\":[\"\"]}]}",
                "{\"slides\":[{\"extra\":\"x\"}]}",
                "{\"slides\":[{\"title\":\"x\"}],\"extra\":1}",
                "{\"slides\":[{\"notes\":5}]}");
        for (String json : invalid) {
            error(() -> ADAPTER.mutate(null, bad, DocumentFormat.ODP,
                    request("create", "bad.odp", "", null, json), List.of()));
        }
        assertFalse(Files.exists(bad));
        assertTrue(error(() -> ADAPTER.mutate(null, bad, DocumentFormat.ODP,
                request("create", "bad.odp", "", null, ""), List.of())).contains("newValue"));

        Path source = createDeck(dir);
        Path wrongMime = OdfFixtures.badMimetype(source, dir.resolve("wrong.odp"),
                "application/vnd.oasis.opendocument.spreadsheet");
        assertTrue(error(() -> ADAPTER.inspect(wrongMime, DocumentFormat.ODP)).contains("mimetype"));
        Path encrypted = OdfFixtures.encryptManifest(source, dir.resolve("encrypted.odp"));
        assertTrue(error(() -> ADAPTER.inspect(encrypted, DocumentFormat.ODP)).contains("已加密"));
        Path active = OdfFixtures.addActiveContent(source, dir.resolve("active.odp"));
        assertTrue(ADAPTER.inspect(active, DocumentFormat.ODP).activeContent());
        assertTrue(error(() -> ADAPTER.mutate(active, dir.resolve("x.odp"), DocumentFormat.ODP,
                request("set_frame_text", "active.odp", "slide:1!title", "标题一", "改"), List.of())).contains("活动内容"));
        Path corrupt = OdfFixtures.badContentXml(source, dir.resolve("corrupt.odp"));
        assertThrows(SprigException.class, () -> ADAPTER.inspect(corrupt, DocumentFormat.ODP));
        Path fake = dir.resolve("fake.odp");
        Files.writeString(fake, "not a presentation");
        assertTrue(error(() -> ADAPTER.inspect(fake, DocumentFormat.ODP)).contains("不是有效"));
    }
}
