package com.sprig.document.legacy.word;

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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

/**
 * 旧版 DOC 只读适配器测试：inspect（OLE/宏/损坏）、overview、段落清理与续读、基础表格、检索分批、只读拒绝。
 */
class LegacyWordReadWriteTest {

    @TempDir
    Path tempDir;

    private final LegacyWordAdapter adapter = new LegacyWordAdapter();

    @Test
    void inspectReportsLegacyBoundariesAndMacroReadOnly() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentInspection inspection = adapter.inspect(base, DocumentFormat.DOC);
        assertEquals(DocumentFormat.DOC, inspection.format());
        assertEquals("legacy.doc", inspection.fileName());
        assertTrue(inspection.sizeBytes() > 0);
        assertEquals(-1, inspection.pageCount(), "旧版 DOC 不编页码");
        assertFalse(inspection.activeContent());
        assertTrue(inspection.hasTextLayer());
        assertEquals("paragraph:1-20", inspection.defaultLocation());
        assertEquals(LegacyWordTestDocuments.TITLE, inspection.excerpt());
        assertTrue(inspection.missing().stream().anyMatch(text -> text.contains("旧版 DOC 表格结构/整页渲染有限；可读取段落文字")),
                inspection.missing().toString());
        assertTrue(inspection.missing().stream().anyMatch(text -> text.contains("表格")), inspection.missing().toString());
        assertTrue(inspection.warnings().stream().anyMatch(text -> text.contains("只读")), inspection.warnings().toString());

        Path macro = LegacyWordTestDocuments.writeMacroVariant(tempDir, "legacy-macro.doc");
        DocumentInspection macroInspection = adapter.inspect(macro, DocumentFormat.DOC);
        assertTrue(macroInspection.activeContent(), "OLE 根目录含 Macros 必须标记 activeContent");
        assertTrue(macroInspection.warnings().stream().anyMatch(text -> text.contains("宏") || text.contains("活动内容")),
                macroInspection.warnings().toString());
        DocumentReadResult overview = adapter.read(macro, DocumentFormat.DOC, DocumentReadRequest.overview(6000));
        assertTrue(overview.fragments().get(0).body().contains("宏或活动内容"), "概览应提示宏只读");
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("宏或活动内容")));
        DocumentReadResult first = adapter.read(macro, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:1", 6000));
        assertEquals(LegacyWordTestDocuments.TITLE, first.fragments().get(0).body(), "含宏 DOC 仍允许只读");
    }

    @Test
    void inspectRejectsNonOleCorruptZipAndWrongFormat() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        Path corrupt = tempDir.resolve("corrupt.doc");
        Files.write(corrupt, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1,
                0x1A, (byte) 0xE1, 1, 2, 3, 4, 5, 6, 7, 8});
        SprigException corruptError = assertThrows(SprigException.class, () -> adapter.inspect(corrupt, DocumentFormat.DOC));
        assertTrue(corruptError.getMessage().contains("旧版 DOC") && corruptError.getMessage().contains("损坏"),
                corruptError.getMessage());
        assertNotNull(corruptError.getCause());

        Path zipDisguised = tempDir.resolve("zip-disguised.doc");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipDisguised), StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write("<w:document/>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        SprigException zipError = assertThrows(SprigException.class, () -> adapter.inspect(zipDisguised, DocumentFormat.DOC));
        assertTrue(zipError.getMessage().contains("非有效 DOC") && zipError.getMessage().contains("ZIP"),
                zipError.getMessage());

        Path text = tempDir.resolve("plain.doc");
        Files.writeString(text, "这不是 OLE 复合文档", StandardCharsets.UTF_8);
        SprigException textError = assertThrows(SprigException.class, () -> adapter.inspect(text, DocumentFormat.DOC));
        assertTrue(textError.getMessage().contains("非有效 DOC") && textError.getMessage().contains("OLE"),
                textError.getMessage());

        assertThrows(SprigException.class, () -> adapter.inspect(tempDir.resolve("missing.doc"), DocumentFormat.DOC));
        assertThrows(SprigException.class, () -> adapter.inspect(base, DocumentFormat.DOCX));
    }

    @Test
    void inspectAndReadRejectEncryptedDocWithActionableMessage() throws Exception {
        Path encrypted = LegacyWordTestDocuments.writeEncrypted(tempDir, "legacy-encrypted.doc");
        SprigException inspect = assertThrows(SprigException.class, () -> adapter.inspect(encrypted, DocumentFormat.DOC));
        assertTrue(inspect.getMessage().contains("旧版 DOC") && inspect.getMessage().contains("已加密")
                && inspect.getMessage().contains("受密码保护"), inspect.getMessage());
        assertNotNull(inspect.getCause(), "应保留 POI 的加密异常作为 cause");
        assertTrue(inspect.getCause().getClass().getSimpleName().contains("Encrypted"), inspect.getCause().toString());

        SprigException read = assertThrows(SprigException.class,
                () -> adapter.read(encrypted, DocumentFormat.DOC, DocumentReadRequest.overview(6000)));
        assertTrue(read.getMessage().contains("已加密"), read.getMessage());
        SprigException search = assertThrows(SprigException.class,
                () -> search(encrypted, "Hello", "", 20, "", 6000));
        assertTrue(search.getMessage().contains("已加密"), search.getMessage());
        SprigException visual = assertThrows(SprigException.class,
                () -> adapter.renderVisual(encrypted, DocumentFormat.DOC, new DocumentVisualRequest("image:1", 4, 0, 0)));
        assertTrue(visual.getMessage().contains("已加密"), visual.getMessage());

        Path out = tempDir.resolve("encrypted-out.doc");
        Files.write(out, new byte[0]);
        SprigException mutate = assertThrows(SprigException.class, () -> adapter.mutate(encrypted, out,
                DocumentFormat.DOC, new DocumentMutationRequest("legacy-encrypted.doc", "replace_text", "",
                        "paragraph:1", "项目报告", "改", Map.of(), List.of(), List.of(), List.of(), "",
                        BackupMode.NONE, false), List.of()));
        assertEquals("旧版 DOC 首期只读，写入需后续实测", mutate.getMessage());
        assertEquals(0, Files.size(out));
    }

    @Test
    void overviewListsParagraphsTablesImagesAndDefaultEntry() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentReadResult overview = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.overview(6000));
        assertEquals(DocumentFormat.DOC, overview.format());
        assertEquals("", overview.version());
        assertEquals(LegacyWordTestDocuments.TITLE, overview.title());
        assertTrue(overview.complete());
        assertNull(overview.continuation());
        String body = overview.fragments().get(0).body();
        assertEquals("overview", overview.fragments().get(0).location());
        assertTrue(body.contains("旧版 DOC 概览：legacy.doc"), body);
        assertTrue(body.contains("正文段落：15 段（按 HWPF 段落顺序，含表格单元格内段落 9 段）"), body);
        assertTrue(body.contains("table:1：3 行 × 3 列；首行：姓名 | 分数 | 备注"), body);
        assertTrue(body.contains("image:1（png"), body);
        assertTrue(body.contains("默认读取入口：paragraph:1-20"), body);
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("旧版 DOC 表格结构/整页渲染有限；可读取段落文字")));
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("无稳定分页")));
        assertTrue(overview.missing().stream().anyMatch(text -> text.contains("页眉页脚") && text.contains("未纳入")));
        // 概览片段 location=overview 可回读（供读取缓存/来源定位复用）
        DocumentReadResult overviewAgain = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("overview", 6000));
        assertEquals(body, overviewAgain.fragments().get(0).body());
    }

    @Test
    void readsParagraphsCleansWordControlsAndClampsRange() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentReadResult firstSix = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:1-6", 6000));
        assertTrue(firstSix.complete());
        assertNull(firstSix.continuation());
        assertEquals(6, firstSix.fragments().size());
        List<String> expected = List.of(LegacyWordTestDocuments.TITLE, "第一段：价格是 80 元。Hello World",
                "第二段 Hello world again，多匹配测试 Hello。", "小节 A", "带图片的段落：", LegacyWordTestDocuments.longParagraph());
        assertEquals(expected, firstSix.fragments().stream().map(DocumentFragment::body).toList());
        for (int i = 0; i < 6; i++) {
            assertEquals("paragraph:" + (i + 1), firstSix.fragments().get(i).location());
        }
        assertTrue(firstSix.missing().stream().anyMatch(text -> text.contains("第 5 段") && text.contains("图片")),
                "图片段应说明占位符已清理: " + firstSix.missing());
        assertTrue(firstSix.fragments().get(4).body().chars().noneMatch(ch -> Character.isISOControl(ch)),
                "清理后不应残留 Word 控制符（如图片占位 \\u0001）");
        assertTrue(firstSix.missing().stream().noneMatch(text -> text.contains("旧版 DOC 表格结构")),
                "段落读取 missing 只说明本次读取的缺失项");

        DocumentReadResult single = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:15", 6000));
        assertEquals("优秀", single.fragments().get(0).body(), "表格单元格内段落可按段落序号读取");
        DocumentReadResult pair = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:2-3", 6000));
        assertEquals(List.of("第一段：价格是 80 元。Hello World", "第二段 Hello world again，多匹配测试 Hello。"),
                pair.fragments().stream().map(DocumentFragment::body).toList());
        DocumentReadResult longOnly = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:6", 6000));
        assertEquals(LegacyWordTestDocuments.longParagraph(), longOnly.fragments().get(0).body());
        assertEquals(972, LegacyWordTestDocuments.longParagraph().length());

        DocumentReadResult clamped = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:1-20", 6000));
        assertTrue(clamped.complete());
        assertEquals(15, clamped.fragments().size());
        assertTrue(clamped.missing().stream().anyMatch(text -> text.contains("已截断") && text.contains("15 段")),
                clamped.missing().toString());
        assertTrue(clamped.coverage().contains("已截断"));

        SprigException outOfRange = assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:16", 6000)));
        assertTrue(outOfRange.getMessage().contains("超出") && outOfRange.getMessage().contains("15 段"),
                outOfRange.getMessage());
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:0", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:5-2", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.continuation("", 6000)));

        SprigException page = assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("page:1", 6000)));
        assertTrue(page.getMessage().contains("排版") && page.getMessage().contains("整页"), page.getMessage());
        SprigException header = assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("header:1", 6000)));
        assertTrue(header.getMessage().contains("页眉"), header.getMessage());
        SprigException image = assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("image:1", 6000)));
        assertTrue(image.getMessage().contains("renderVisual"), image.getMessage());
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:6@99999", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("", 6000)));
    }

    @Test
    void continuesLongParagraphAndRangeWithinBudget() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentReadResult first = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:6", 500));
        assertFalse(first.complete());
        assertEquals(500, first.fragments().get(0).body().length());
        assertEquals("paragraph:6@500", first.continuation());
        assertFalse(first.fragments().get(0).complete());
        assertEquals(500, first.fragments().get(0).body().length());
        String collected = continueParagraph(base, first, 500);
        assertEquals(LegacyWordTestDocuments.longParagraph(), collected, "续读拼接必须与清理后的长段落原文一致");
        assertEquals(972, collected.length());

        // 范围续读：整段优先，且每批正文长度严格 <= maxChars
        DocumentReadResult range = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("paragraph:4-6", 500));
        assertEquals(3, range.fragments().size());
        assertEquals("小节 A", range.fragments().get(0).body());
        assertEquals("带图片的段落：", range.fragments().get(1).body());
        assertEquals("paragraph:6", range.fragments().get(2).location());
        assertEquals(489, range.fragments().get(2).body().length());
        assertEquals("paragraph:6@489", range.continuation());
        assertFalse(range.complete());
        StringBuilder joined = new StringBuilder();
        DocumentReadResult current = range;
        int calls = 0;
        while (true) {
            calls++;
            int used = 0;
            for (DocumentFragment fragment : current.fragments()) {
                used += fragment.body().length();
                joined.append(fragment.body());
            }
            assertTrue(used <= 500, "每批正文长度必须 <= 500，实际 " + used);
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            assertTrue(current.continuation().startsWith("paragraph:"), current.continuation());
            current = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.continuation(current.continuation(), 500));
            assertTrue(calls < 10);
        }
        assertEquals("小节 A带图片的段落：" + LegacyWordTestDocuments.longParagraph(), joined.toString());
    }

    @Test
    void readsBasicTablesAndRejectsInvalidLocations() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentReadResult table = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1", 6000));
        assertTrue(table.complete());
        assertEquals(List.of("table:1!A1", "table:1!B1", "table:1!C1", "table:1!A2", "table:1!B2", "table:1!C2",
                        "table:1!A3", "table:1!B3", "table:1!C3"),
                table.fragments().stream().map(DocumentFragment::location).toList());
        assertEquals(List.of("姓名", "分数", "备注", "张三", "80", "正常", "李四", "90", "优秀"),
                table.fragments().stream().map(DocumentFragment::body).toList());
        assertTrue(table.coverage().contains("9 个物理单元格"));

        DocumentReadResult range = adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1!A1:C2", 6000));
        assertEquals(6, range.fragments().size());
        assertEquals("80", adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1!B2", 6000))
                .fragments().get(0).body());
        assertEquals("80", adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1!R2C2", 6000))
                .fragments().get(0).body());

        SprigException outOfBounds = assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1!D2", 6000)));
        assertTrue(outOfBounds.getMessage().contains("超出表格") && outOfBounds.getMessage().contains("3 行 × 3 列"),
                outOfBounds.getMessage());
        SprigException noTable = assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:2", 6000)));
        assertTrue(noTable.getMessage().contains("不存在") && noTable.getMessage().contains("1 个表格"), noTable.getMessage());
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1!A0", 6000)));
        assertThrows(SprigException.class,
                () -> adapter.read(base, DocumentFormat.DOC, DocumentReadRequest.range("table:1!A1:C3@99999", 6000)));
    }

    @Test
    void searchesParagraphsAndTableCellsWithScopesAndContinuation() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentSearchResult hello = search(base, "hello", "", 20, "", 6000);
        assertTrue(hello.complete());
        assertNull(hello.continuation());
        assertEquals(3, hello.hits().size());
        assertEquals(List.of("paragraph:2", "paragraph:3", "paragraph:3"),
                hello.hits().stream().map(DocumentSearchHit::location).toList());
        assertTrue(hello.hits().stream().allMatch(hit -> hit.kind().equals("段落")));
        for (DocumentSearchHit hit : hello.hits()) {
            assertTrue(hit.excerpt().toLowerCase().contains("hello"), hit.excerpt());
            assertReadbackContains(base, hit.location(), "hello");
        }
        assertTrue(hello.searchedRange().contains("15 段") && hello.searchedRange().contains("共命中 3 条"),
                hello.searchedRange());
        assertTrue(hello.missing().stream().anyMatch(text -> text.contains("旧版 DOC 检索仅覆盖清理后的段落文字")),
                hello.missing().toString());

        DocumentSearchResult price = search(base, "80", "", 20, "", 6000);
        assertEquals(List.of("paragraph:2", "paragraph:11"),
                price.hits().stream().map(DocumentSearchHit::location).toList());
        assertEquals("段落", price.hits().get(0).kind());
        assertEquals("表格", price.hits().get(1).kind(), "表格单元格内段落命中应标为表格");
        assertReadbackContains(base, "paragraph:11", "80");

        DocumentSearchResult tableScoped = search(base, "李四", "table:1", 20, "", 6000);
        assertEquals(1, tableScoped.hits().size());
        assertEquals("paragraph:13", tableScoped.hits().get(0).location());
        assertEquals("表格", tableScoped.hits().get(0).kind());
        assertTrue(tableScoped.searchedRange().contains("table:1"));
        assertTrue(tableScoped.complete());

        DocumentSearchResult longHit = search(base, "长段落终点", "", 20, "", 6000);
        assertEquals(1, longHit.hits().size());
        assertEquals("paragraph:6", longHit.hits().get(0).location());
        assertTrue(longHit.hits().get(0).excerpt().contains("长段落终点"));

        DocumentSearchResult scoped = search(base, "Hello", "paragraph:2-3", 1, "", 6000);
        assertFalse(scoped.complete());
        assertNotNull(scoped.continuation());
        assertEquals(1, scoped.hits().size());
        SprigException mismatch = assertThrows(SprigException.class,
                () -> search(base, "Hello", "paragraph:4-6", 1, scoped.continuation(), 6000));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
        List<DocumentSearchHit> collected = new ArrayList<>(scoped.hits());
        DocumentSearchResult current = search(base, "Hello", "paragraph:2-3", 1, scoped.continuation(), 6000);
        int calls = 0;
        while (true) {
            calls++;
            collected.addAll(current.hits());
            assertTrue(current.searchedRange().contains("paragraph:2-3"));
            if (current.complete()) {
                assertNull(current.continuation());
                break;
            }
            assertNotNull(current.continuation());
            current = search(base, "Hello", "paragraph:2-3", 1, current.continuation(), 6000);
            assertTrue(calls < 10);
        }
        assertEquals(List.of("paragraph:2", "paragraph:3", "paragraph:3"),
                collected.stream().map(DocumentSearchHit::location).toList());
        assertEquals("paragraph:3", current.hits().isEmpty() ? "paragraph:3" : current.hits().get(0).location());

        DocumentSearchResult none = search(base, "完全不存在的关键词xyz", "", 20, "", 6000);
        assertTrue(none.hits().isEmpty());
        assertTrue(none.complete());
        assertNull(none.continuation());
        assertTrue(none.searchedRange().contains("共命中 0 条") && none.searchedRange().contains("未找到"),
                none.searchedRange());

        assertThrows(SprigException.class, () -> search(base, "Hello", "page:1", 20, "", 6000));
        SprigException header = assertThrows(SprigException.class, () -> search(base, "Hello", "header:1", 20, "", 6000));
        assertTrue(header.getMessage().contains("页眉"), header.getMessage());
        SprigException badTable = assertThrows(SprigException.class, () -> search(base, "Hello", "table:9", 20, "", 6000));
        assertTrue(badTable.getMessage().contains("不存在"), badTable.getMessage());
        assertThrows(SprigException.class, () -> search(base, "", "", 20, "", 6000));
        assertThrows(SprigException.class, () -> search(base, "Hello", "", 20, "not-a-cursor", 6000));

        Path macro = LegacyWordTestDocuments.writeMacroVariant(tempDir, "legacy-macro.doc");
        DocumentSearchResult macroResult = search(macro, "Hello", "", 20, "", 6000);
        assertTrue(macroResult.hits().size() >= 1);
        assertTrue(macroResult.missing().stream().anyMatch(text -> text.contains("宏或活动内容")),
                macroResult.missing().toString());
    }

    @Test
    void mutateIsAlwaysRejectedAsReadOnlyWithoutTouchingOutput() throws Exception {
        Path base = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        Path macro = LegacyWordTestDocuments.writeMacroVariant(tempDir, "legacy-macro.doc");
        Path out = tempDir.resolve("out.doc");
        Files.write(out, new byte[0]);
        String expectedMessage = "旧版 DOC 首期只读，写入需后续实测";

        for (String operation : List.of("create", "replace_text", "set_table_cell", "delete")) {
            DocumentMutationRequest request = new DocumentMutationRequest("legacy.doc", operation, "", "table:1!B2",
                    "80", "85", Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false);
            SprigException error = assertThrows(SprigException.class,
                    () -> adapter.mutate("create".equals(operation) ? null : base, out, DocumentFormat.DOC, request, List.of()),
                    "操作 " + operation + " 也必须只读拒绝");
            assertEquals(expectedMessage, error.getMessage());
            assertEquals(0, Files.size(out), "只读拒绝不得写入临时文件");
        }
        SprigException createExisting = assertThrows(SprigException.class, () -> adapter.mutate(base, out,
                DocumentFormat.DOC, new DocumentMutationRequest("legacy.doc", "create", "", "", null, "新内容",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false), List.of()));
        assertEquals(expectedMessage, createExisting.getMessage());
        assertThrows(SprigException.class, () -> adapter.mutate(macro, out, DocumentFormat.DOC,
                new DocumentMutationRequest("legacy-macro.doc", "replace_text", "", "paragraph:1", "项目报告", "x",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false), List.of()));
        // 输出参数为 null 时也必须先返回只读边界
        assertThrows(SprigException.class, () -> adapter.mutate(macro, null, DocumentFormat.DOC,
                new DocumentMutationRequest("legacy-macro.doc", "create", "", "", null, "x",
                        Map.of(), List.of(), List.of(), List.of(), "", BackupMode.NONE, false), List.of()));
        assertEquals(0, Files.size(out));
    }

    private DocumentSearchResult search(Path file, String keyword, String location, int maxHits, String cursor, int maxChars) {
        return adapter.search(file, DocumentFormat.DOC, new DocumentSearchRequest(keyword, location, maxHits, cursor, maxChars));
    }

    private void assertReadbackContains(Path file, String location, String keyword) {
        DocumentReadResult read = adapter.read(file, DocumentFormat.DOC, DocumentReadRequest.range(location, 6000));
        String body = read.fragments().stream().map(DocumentFragment::body).reduce("", String::concat);
        assertTrue(body.toLowerCase().contains(keyword.toLowerCase()),
                "命中位置 " + location + " 回读应包含关键词，实际: " + body);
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
            assertTrue(current.continuation().startsWith("paragraph:6@"), current.continuation());
            current = adapter.read(file, DocumentFormat.DOC, DocumentReadRequest.continuation(current.continuation(), budget));
            assertTrue(calls < 10);
        }
        assertTrue(calls >= 2, "972 字长段落按 500 预算至少需要 2 次");
        return collected.toString();
    }
}
