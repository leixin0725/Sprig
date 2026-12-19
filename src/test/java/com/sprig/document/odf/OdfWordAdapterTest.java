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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ODT 适配器：新建、概览/范围/续读、检索、单段/单格修改、重复/合并、安全容器与视觉提取。 */
class OdfWordAdapterTest {

    private static final OdfWordAdapter ADAPTER = new OdfWordAdapter();

    private static DocumentMutationRequest request(String operation, String path, String location,
                                                    String expectedOld, String newValue,
                                                    Map<String, String> values) {
        return new DocumentMutationRequest(path, operation, "", location, expectedOld, newValue, values,
                List.of(), List.of(), List.of(), "", BackupMode.AUTO, false);
    }

    private static String expectSprigMessage(org.junit.jupiter.api.function.Executable executable) {
        SprigException exception = assertThrows(SprigException.class, executable);
        assertNotNull(exception.getMessage());
        return exception.getMessage();
    }

    @Test
    void createInspectOverviewAndReadParagraphs(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("新建.odt");
        Map<String, String> values = new LinkedHashMap<>();
        values.put("title", "测试标题");
        DocumentMutationDraft draft = ADAPTER.mutate(null, file, DocumentFormat.ODT,
                request("create", "新建.odt", "", null, "第一段正文\n\n第三段内容", values), List.of());
        assertTrue(draft.summary().contains("标题 1 段"), draft.summary());
        assertTrue(draft.summary().contains("正文 3 段"), draft.summary());
        assertFalse(draft.invariants().isEmpty());
        assertTrue(Files.size(file) > 0);

        DocumentInspection inspection = ADAPTER.inspect(file, DocumentFormat.ODT);
        assertEquals(DocumentFormat.ODT, inspection.format());
        assertEquals("paragraph:1-20", inspection.defaultLocation());
        assertEquals(0, inspection.pageCount(), "ODT 无稳定分页，不编造页数");
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertEquals("段落 4（标题 1）· 表格 0 · 图片 0 ｜ 测试标题", inspection.excerpt());
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("无稳定分页")), inspection.missing().toString());
        assertTrue(inspection.writable());

        DocumentReadResult overview = ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.overview(3000));
        assertTrue(overview.complete());
        assertNull(overview.continuation());
        String overviewText = overview.fragments().get(0).body();
        assertTrue(overviewText.contains("段落：4 段（其中标题 1 个）"), overviewText);
        assertTrue(overviewText.contains("paragraph:1 [H1] 测试标题"), overviewText);
        assertFalse(overviewText.contains("表格清单："), "无表格时不应列出表格清单");

        DocumentReadResult range = ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.range("paragraph:1-4", 3000));
        assertTrue(range.complete());
        assertEquals(4, range.fragments().size());
        assertEquals("测试标题", range.fragments().get(0).body());
        assertEquals("第一段正文", range.fragments().get(1).body());
        assertEquals("", range.fragments().get(2).body(), "空段落仍占一个段落序号");
        assertEquals("第三段内容", range.fragments().get(3).body());
        assertTrue(range.fragments().stream().allMatch(DocumentFragment::complete));

        DocumentReadResult clamped = ADAPTER.read(file, DocumentFormat.ODT,
                DocumentReadRequest.range("paragraph:1-20", 3000));
        assertTrue(clamped.complete());
        assertTrue(clamped.coverage().contains("已截断到 paragraph:4"), clamped.coverage());
        assertEquals(4, clamped.fragments().size());

        expectSprigMessage(() -> ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.range("paragraph:9", 3000)));
        expectSprigMessage(() -> ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.range("page:1", 3000)));
    }

    @Test
    void createRejectsEmptyOrInvalidInput(@TempDir Path dir) {
        Path file = dir.resolve("empty.odt");
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(null, file, DocumentFormat.ODT,
                request("create", "empty.odt", "", null, "", Map.of()), List.of())).contains("不能同时为空"));
        assertFalse(Files.exists(file));
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(null, file, DocumentFormat.ODT,
                request("create", "empty.odt", "", null, "正文", Map.of("title", "标".repeat(501))), List.of())).contains("标题过长"));
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(null, file, DocumentFormat.ODT,
                request("unknown_op", "empty.odt", "", null, "正文", Map.of()), List.of())).contains("不支持操作"));
    }

    @Test
    void longParagraphContinuationAndDirectOffset(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("long.odt");
        String longText = "甲乙丙丁戊己庚辛壬癸".repeat(80) + "END";
        ADAPTER.mutate(null, file, DocumentFormat.ODT,
                request("create", "long.odt", "", null, "开头\n" + longText + "\n结尾", Map.of()), List.of());
        DocumentReadResult first = ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.range("paragraph:2", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertEquals(1, first.fragments().size());
        assertEquals(500, first.fragments().get(0).body().length());
        assertFalse(first.fragments().get(0).complete());
        assertTrue(first.fragments().get(0).body().length() <= 500);

        StringBuilder collected = new StringBuilder(first.fragments().get(0).body());
        String cursor = first.continuation();
        int pages = 1;
        while (cursor != null) {
            DocumentReadResult next = ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.continuation(cursor, 500));
            assertTrue(next.fragments().stream().mapToInt(f -> f.body().length()).sum() <= 500);
            for (DocumentFragment fragment : next.fragments()) {
                collected.append(fragment.body());
            }
            cursor = next.continuation();
            pages++;
            assertTrue(pages < 20, "续读应在有限页内读完");
        }
        assertEquals(longText, collected.toString());
        assertEquals(2, pages, "803 字符按 500 预算应分 2 页（500 + 303）");

        DocumentReadResult direct = ADAPTER.read(file, DocumentFormat.ODT,
                DocumentReadRequest.range("paragraph:2@700", 2000));
        assertTrue(direct.complete());
        assertEquals(longText.substring(700), direct.fragments().get(0).body());
        assertEquals("paragraph:2@700", direct.fragments().get(0).location());
        assertTrue(expectSprigMessage(() -> ADAPTER.read(file, DocumentFormat.ODT,
                DocumentReadRequest.range("paragraph:2@9999", 2000))).contains("超出段落长度"));
        assertTrue(expectSprigMessage(() -> ADAPTER.read(file, DocumentFormat.ODT,
                DocumentReadRequest.range("paragraph:2-3@10", 2000))).contains("单个段落"));
    }

    @Test
    void tableExpansionMergePagingAndSetCell(@TempDir Path dir) throws Exception {
        Path tables = OdfFixtures.writeOdtTables(dir);
        DocumentInspection inspection = ADAPTER.inspect(tables, DocumentFormat.ODT);
        assertTrue(inspection.excerpt().startsWith("段落 2（标题 0）· 表格 2 · 图片 0 ｜ 表格文档开头"), inspection.excerpt());

        DocumentReadResult repeated = ADAPTER.read(tables, DocumentFormat.ODT, DocumentReadRequest.range("table:1", 4000));
        assertTrue(repeated.complete());
        assertEquals(3, repeated.fragments().size(), "重复行 2 次 + 第三行 = 3 行");
        assertEquals("A1=重复 | B1=重复 | C1=重复", repeated.fragments().get(0).body());
        assertEquals("A2=重复 | B2=重复 | C2=重复", repeated.fragments().get(1).body());
        assertEquals("A3=甲 | B3=乙 | C3=丙", repeated.fragments().get(2).body());

        DocumentReadResult merged = ADAPTER.read(tables, DocumentFormat.ODT,
                DocumentReadRequest.range("table:2!A1:C3", 4000));
        String mergedBody = merged.fragments().stream().map(DocumentFragment::body).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(mergedBody.contains("A1=合并标题"), mergedBody);
        assertTrue(mergedBody.contains("C1=右列"), mergedBody);
        assertTrue(mergedBody.contains("A2=纵向合并"), mergedBody);
        assertTrue(mergedBody.contains("B3=B3"), mergedBody);
        assertFalse(mergedBody.contains("B1="), "被跨列覆盖的 B1 不重复输出");
        assertFalse(mergedBody.contains("A3="), "被跨行覆盖的 A3 不重复输出");

        // 搜索命中的单元格 location 可直接回读。
        DocumentSearchResult search = ADAPTER.search(tables, DocumentFormat.ODT,
                new DocumentSearchRequest("乙", "table:1!A3:C3", 8, "", 2000));
        assertTrue(search.complete());
        assertEquals(1, search.hits().size());
        DocumentSearchHit hit = search.hits().get(0);
        assertEquals("table:1!B3", hit.location());
        assertEquals("表格单元格", hit.kind());
        DocumentReadResult hitRead = ADAPTER.read(tables, DocumentFormat.ODT, DocumentReadRequest.range(hit.location(), 2000));
        assertTrue(hitRead.fragments().get(0).body().contains("B3=乙"));

        // 重复单元格/重复行拒绝。
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(tables, dir.resolve("reject1.odt"), DocumentFormat.ODT,
                request("set_table_cell", "tables.odt", "table:1!A1", "重复", "改", Map.of()), List.of())).contains("重复行"));
        // 合并区域与覆盖位置拒绝。
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(tables, dir.resolve("reject2.odt"), DocumentFormat.ODT,
                request("set_table_cell", "tables.odt", "table:2!A1", "合并标题", "改", Map.of()), List.of())).contains("合并"));
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(tables, dir.resolve("reject3.odt"), DocumentFormat.ODT,
                request("set_table_cell", "tables.odt", "table:2!B1", "", "改", Map.of()), List.of())).contains("合并区域"));
        // 旧值不一致拒绝。
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(tables, dir.resolve("reject4.odt"), DocumentFormat.ODT,
                request("set_table_cell", "tables.odt", "table:2!C2", "错误旧值", "改", Map.of()), List.of())).contains("不一致"));
        // 简单非重复非合并单元格成功，并核对其它内容与媒体不变。
        Path out1 = dir.resolve("cell-1.odt");
        DocumentMutationDraft draft = ADAPTER.mutate(tables, out1, DocumentFormat.ODT,
                request("set_table_cell", "tables.odt", "table:1!A3", "甲", "甲改", Map.of()), List.of());
        assertTrue(draft.summary().contains("table:1!A3"), draft.summary());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("其它单元格")), draft.invariants().toString());
        DocumentReadResult after = ADAPTER.read(out1, DocumentFormat.ODT, DocumentReadRequest.range("table:1", 4000));
        assertEquals("A3=甲改 | B3=乙 | C3=丙", after.fragments().get(2).body());
        assertEquals("A1=重复 | B1=重复 | C1=重复", after.fragments().get(0).body());
        DocumentReadResult mergedAfter = ADAPTER.read(out1, DocumentFormat.ODT,
                DocumentReadRequest.range("table:2!A1:C3", 4000));
        assertEquals(mergedBody, mergedAfter.fragments().stream().map(DocumentFragment::body).reduce("", (a, b) -> a + "\n" + b));

        Path out2 = dir.resolve("cell-2.odt");
        ADAPTER.mutate(out1, out2, DocumentFormat.ODT,
                request("set_table_cell", "cell-1.odt", "table:2!C2", "C2", "C2 改\n第二行", Map.of()), List.of());
        DocumentMutationDraft newlineDraft = ADAPTER.mutate(out2, dir.resolve("cell-3.odt"), DocumentFormat.ODT,
                request("set_table_cell", "cell-2.odt", "table:2!C2", "C2 改\n第二行", "C2 最终", Map.of()), List.of());
        assertTrue(newlineDraft.invariants().stream().anyMatch(i -> i.contains("结构未变化")), newlineDraft.invariants().toString());
        DocumentReadResult cellAfter = ADAPTER.read(dir.resolve("cell-3.odt"), DocumentFormat.ODT,
                DocumentReadRequest.range("table:2!C2", 2000));
        assertTrue(cellAfter.fragments().get(0).body().contains("C2 最终"), cellAfter.fragments().get(0).body());
    }

    @Test
    void tablePagingAndLongCellOffset(@TempDir Path dir) throws Exception {
        Path longTable = OdfFixtures.writeOdtLongTable(dir, 40);
        DocumentReadResult first = ADAPTER.read(longTable, DocumentFormat.ODT, DocumentReadRequest.range("table:1", 500));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        List<String> bodies = new ArrayList<>();
        String cursor = first.continuation();
        int pages = 0;
        while (true) {
            DocumentReadResult page = pages == 0 ? first
                    : ADAPTER.read(longTable, DocumentFormat.ODT, DocumentReadRequest.continuation(cursor, 500));
            int total = page.fragments().stream().mapToInt(f -> f.body().length()).sum();
            assertTrue(total <= 500, "每页正文不超过 maxChars: " + total);
            for (DocumentFragment fragment : page.fragments()) {
                bodies.add(fragment.body());
                assertTrue(fragment.location().startsWith("table:1!"), fragment.location());
            }
            pages++;
            if (page.complete()) {
                assertNull(page.continuation());
                break;
            }
            cursor = page.continuation();
            assertNotNull(cursor);
            assertTrue(pages < 40);
        }
        java.util.Set<Integer> rowsSeen = new java.util.TreeSet<>();
        for (String body : bodies) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("^[A-Z]+(\\d+)=").matcher(body);
            assertTrue(matcher.find(), "片段应以单元格坐标开头: " + body);
            rowsSeen.add(Integer.parseInt(matcher.group(1)));
        }
        assertEquals(40, rowsSeen.size(), "40 行应全部出现；行内可跨页按单元格切分");
        String joined = String.join("\n", bodies);
        for (String expectedCell : List.of("A1=第1行甲列的内容", "B1=第1行乙列的内容", "C1=第1行丙列的内容",
                "A40=第40行甲列的内容", "B40=第40行乙列的内容", "C40=第40行丙列的内容")) {
            assertTrue(joined.contains(expectedCell), "缺少单元格内容: " + expectedCell);
        }
        assertTrue(pages >= 3, "40 行长表应分多页返回");

        Path longCell = OdfFixtures.writeOdtLongCell(dir, 1200);
        DocumentReadResult c1 = ADAPTER.read(longCell, DocumentFormat.ODT, DocumentReadRequest.range("table:1!A1", 500));
        assertFalse(c1.complete());
        assertEquals("table:1!A1", c1.fragments().get(0).location());
        StringBuilder collected = new StringBuilder(c1.fragments().get(0).body());
        cursor = c1.continuation();
        int cellPages = 1;
        while (cursor != null) {
            DocumentReadResult page = ADAPTER.read(longCell, DocumentFormat.ODT, DocumentReadRequest.continuation(cursor, 500));
            for (DocumentFragment fragment : page.fragments()) {
                assertTrue(fragment.body().length() <= 500);
                collected.append(fragment.body());
            }
            cursor = page.continuation();
            cellPages++;
            assertTrue(cellPages < 10);
        }
        assertEquals("A1=" + "字".repeat(1200), collected.toString());
        DocumentReadResult offset = ADAPTER.read(longCell, DocumentFormat.ODT,
                DocumentReadRequest.range("table:1!A1@600", 2000));
        assertTrue(offset.complete());
        assertEquals("字".repeat(600), offset.fragments().get(0).body(), "@offset 从单元格显示值内部切片，不重复标签");
        assertTrue(expectSprigMessage(() -> ADAPTER.read(longCell, DocumentFormat.ODT,
                DocumentReadRequest.range("table:1!A1@99999", 2000))).contains("超出"));
    }

    @Test
    void repeatedExpansionIsBounded(@TempDir Path dir) throws Exception {
        Path tooManyRows = OdfFixtures.writeOdtOversizeTable(dir, 100_001, 1);
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(tooManyRows, DocumentFormat.ODT)).contains("上限"));
        Path tooManyCols = OdfFixtures.writeOdtOversizeTable(dir, 1, 10_001);
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(tooManyCols, DocumentFormat.ODT)).contains("上限"));
    }

    @Test
    void replaceParagraphOldValueStyleAndComplexRejection(@TempDir Path dir) throws Exception {
        Path normal = dir.resolve("normal.odt");
        ADAPTER.mutate(null, normal, DocumentFormat.ODT,
                request("create", "normal.odt", "", null, "第一段\n第二段\n第三段", Map.of()), List.of());
        Path out = dir.resolve("normal-2.odt");
        DocumentMutationDraft draft = ADAPTER.mutate(normal, out, DocumentFormat.ODT,
                request("replace_paragraph", "normal.odt", "paragraph:2", "第二段", "第二段已替换\n含换行", Map.of()), List.of());
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("段内换行")), draft.warnings().toString());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("段落样式与标题级别保持不变")), draft.invariants().toString());
        DocumentReadResult read = ADAPTER.read(out, DocumentFormat.ODT, DocumentReadRequest.range("paragraph:1-3", 3000));
        assertEquals("第一段", read.fragments().get(0).body());
        assertEquals("第二段已替换\n含换行", read.fragments().get(1).body());
        assertEquals("第三段", read.fragments().get(2).body());
        assertTrue(read.fragments().get(1).body().contains("\n"), "换行写在段内，不新增段落");

        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(out, dir.resolve("x.odt"), DocumentFormat.ODT,
                request("replace_paragraph", "normal-2.odt", "paragraph:2", "第二段", "别的", Map.of()), List.of())).contains("不一致"));
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(out, dir.resolve("x.odt"), DocumentFormat.ODT,
                request("replace_paragraph", "normal-2.odt", "paragraph:1", null, "新", Map.of()), List.of())).contains("expectedOldValue"));

        Path span = OdfFixtures.writeOdtWithSpan(dir);
        DocumentReadResult spanRead = ADAPTER.read(span, DocumentFormat.ODT, DocumentReadRequest.range("paragraph:1-2", 2000));
        assertEquals("普通段落", spanRead.fragments().get(0).body());
        assertEquals("前强调后", spanRead.fragments().get(1).body());
        String complexError = expectSprigMessage(() -> ADAPTER.mutate(span, dir.resolve("span-out.odt"), DocumentFormat.ODT,
                request("replace_paragraph", "span.odt", "paragraph:2", "前强调后", "替换", Map.of()), List.of()));
        assertTrue(complexError.contains("复杂") || complexError.contains("内联"), complexError);
        Path simpleOut = dir.resolve("span-1.odt");
        ADAPTER.mutate(span, simpleOut, DocumentFormat.ODT,
                request("replace_paragraph", "span.odt", "paragraph:1", "普通段落", "普通段落已改", Map.of()), List.of());
        DocumentReadResult spanAfter = ADAPTER.read(simpleOut, DocumentFormat.ODT, DocumentReadRequest.range("paragraph:2", 2000));
        assertEquals("前强调后", spanAfter.fragments().get(0).body(), "复杂段落未被改动");
    }

    @Test
    void searchScopesPaginationAndReadableHits(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("search.odt");
        ADAPTER.mutate(null, file, DocumentFormat.ODT,
                request("create", "search.odt", "", null, "苹果一\n香蕉\n苹果二\n苹果三\n苹果四", Map.of("title", "水果")), List.of());
        DocumentSearchResult first = ADAPTER.search(file, DocumentFormat.ODT,
                new DocumentSearchRequest("苹果", "", 2, "", 800));
        assertFalse(first.complete());
        assertNotNull(first.continuation());
        assertEquals(2, first.hits().size());
        List<DocumentSearchHit> all = new ArrayList<>(first.hits());
        String cursor = first.continuation();
        int rounds = 1;
        while (cursor != null) {
            DocumentSearchResult next = ADAPTER.search(file, DocumentFormat.ODT,
                    new DocumentSearchRequest("苹果", "", 2, cursor, 800));
            all.addAll(next.hits());
            cursor = next.continuation();
            rounds++;
            assertTrue(rounds < 10);
        }
        assertEquals(4, all.size());
        List<String> locations = all.stream().map(DocumentSearchHit::location).toList();
        assertEquals(List.of("paragraph:2", "paragraph:4", "paragraph:5", "paragraph:6"), locations);
        for (DocumentSearchHit hit : all) {
            DocumentReadResult read = ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.range(hit.location(), 2000));
            assertTrue(read.fragments().get(0).body().contains("苹果"), hit.location());
        }

        DocumentSearchResult scoped = ADAPTER.search(file, DocumentFormat.ODT,
                new DocumentSearchRequest("苹果", "paragraph:2-4", 8, "", 2000));
        assertTrue(scoped.complete());
        assertEquals(List.of("paragraph:2", "paragraph:4"), scoped.hits().stream().map(DocumentSearchHit::location).toList());
        DocumentSearchResult none = ADAPTER.search(file, DocumentFormat.ODT,
                new DocumentSearchRequest("苹果", "paragraph:1", 8, "", 2000));
        assertTrue(none.hits().isEmpty());
        assertTrue(none.complete());
        assertTrue(none.searchedRange().contains("匹配 0 处"));
        assertTrue(expectSprigMessage(() -> ADAPTER.search(file, DocumentFormat.ODT,
                new DocumentSearchRequest("香蕉", "", 2, first.continuation(), 800))).contains("不匹配"));
        assertTrue(expectSprigMessage(() -> ADAPTER.search(file, DocumentFormat.ODT,
                new DocumentSearchRequest("苹果", "page:1", 8, "", 800))).contains("不支持"));
    }

    @Test
    void securityContainerRejections(@TempDir Path dir) throws Exception {
        Path source = dir.resolve("source.odt");
        ADAPTER.mutate(null, source, DocumentFormat.ODT,
                request("create", "source.odt", "", null, "正文内容\n第二段", Map.of()), List.of());

        // 伪装：文本文件 / 纯 ZIP / 错误 mimetype。
        Path text = dir.resolve("fake.odt");
        Files.writeString(text, "这不是 ODT", StandardCharsets.UTF_8);
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(text, DocumentFormat.ODT)).contains("不是有效"));
        Path plainZip = dir.resolve("plain.odt");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(plainZip))) {
            out.putNextEntry(new ZipEntry("hello.txt"));
            out.write("hi".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(plainZip, DocumentFormat.ODT)).contains("mimetype"));
        Path wrongMime = OdfFixtures.badMimetype(source, dir.resolve("wrong-mime.odt"),
                "application/vnd.oasis.opendocument.spreadsheet");
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(wrongMime, DocumentFormat.ODT)).contains("mimetype"));
        Path pngAsOdt = dir.resolve("png.odt");
        Files.write(pngAsOdt, OdfFixtures.png(10, 10, false));
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(pngAsOdt, DocumentFormat.ODT)).contains("不是有效"));

        // 加密 manifest、损坏 content.xml。
        Path encrypted = OdfFixtures.encryptManifest(source, dir.resolve("encrypted.odt"));
        assertTrue(expectSprigMessage(() -> ADAPTER.inspect(encrypted, DocumentFormat.ODT)).contains("已加密"));
        Path corrupt = OdfFixtures.badContentXml(source, dir.resolve("corrupt.odt"));
        String corruptMessage = expectSprigMessage(() -> ADAPTER.inspect(corrupt, DocumentFormat.ODT));
        assertTrue(corruptMessage.contains("无法") || corruptMessage.contains("解析") || corruptMessage.contains("正文"), corruptMessage);

        // 活动内容：标记 activeContent，禁止修改。
        Path active = OdfFixtures.addActiveContent(source, dir.resolve("active.odt"));
        DocumentInspection inspection = ADAPTER.inspect(active, DocumentFormat.ODT);
        assertTrue(inspection.activeContent());
        assertFalse(inspection.writable());
        assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("活动内容")), inspection.warnings().toString());
        assertTrue(expectSprigMessage(() -> ADAPTER.mutate(active, dir.resolve("active-out.odt"), DocumentFormat.ODT,
                request("replace_paragraph", "active.odt", "paragraph:1", "正文内容", "改", Map.of()), List.of())).contains("活动内容"));
    }

    @Test
    void renderVisualExtractsEmbeddedImageAndRejectsWholePage(@TempDir Path dir) throws Exception {
        byte[] png = OdfFixtures.png(40, 20, true);
        Path file = OdfFixtures.writeOdtWithImage(dir, png);
        DocumentInspection inspection = ADAPTER.inspect(file, DocumentFormat.ODT);
        assertTrue(inspection.excerpt().startsWith("段落 2（标题 0）· 表格 0 · 图片 1 ｜ 含图片的文档"), inspection.excerpt());
        DocumentReadResult overview = ADAPTER.read(file, DocumentFormat.ODT, DocumentReadRequest.overview(3000));
        assertTrue(overview.fragments().get(0).body().contains("图片：1 张"), overview.fragments().get(0).body());
        assertTrue(overview.fragments().get(0).body().contains("image:1 40×20"), overview.fragments().get(0).body());

        DocumentVisualResult visual = ADAPTER.renderVisual(file, DocumentFormat.ODT,
                DocumentVisualRequest.parse("image:1"));
        assertEquals("", visual.version(), "视觉结果 version 留空");
        assertEquals(1, visual.images().size());
        assertEquals("image:1", visual.images().get(0).location());
        assertEquals("image/png", visual.images().get(0).mediaType());
        assertEquals(40, visual.images().get(0).width());
        assertEquals(20, visual.images().get(0).height());
        assertTrue(visual.note().contains("仅用于本次模型输入"));
        assertTrue(visual.missing().stream().anyMatch(m -> m.contains("未渲染页面文字")));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(visual.images().get(0).data()));
        assertEquals(40, decoded.getWidth());
        assertEquals(20, decoded.getHeight());

        DocumentVisualRequest small = new DocumentVisualRequest("image:1", 4, 100, 12 * 1024 * 1024);
        DocumentVisualResult scaled = ADAPTER.renderVisual(file, DocumentFormat.ODT, small);
        assertTrue((long) scaled.images().get(0).width() * scaled.images().get(0).height() <= 100);
        assertTrue(scaled.images().get(0).data().length <= 12 * 1024 * 1024);

        String pageError = expectSprigMessage(() -> ADAPTER.renderVisual(file, DocumentFormat.ODT,
                DocumentVisualRequest.parse("page:1")));
        assertTrue(pageError.contains("不提供整页视觉渲染"), pageError);
        assertTrue(expectSprigMessage(() -> ADAPTER.renderVisual(file, DocumentFormat.ODT,
                DocumentVisualRequest.parse("image:2"))).contains("超出范围"));
    }
}
