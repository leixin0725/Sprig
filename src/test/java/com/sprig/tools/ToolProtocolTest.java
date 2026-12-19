package com.sprig.tools;

import com.sprig.domain.TopicNode;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonBooleanSchema;
import dev.langchain4j.model.chat.request.json.JsonEnumSchema;
import dev.langchain4j.model.chat.request.json.JsonIntegerSchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolProtocolTest {

    @TempDir
    Path tempDir;

    private static Map<String, ToolSpecification> specsByName(ToolTestFixture fixture) {
        Map<String, ToolSpecification> map = new LinkedHashMap<>();
        for (ToolSpecification spec : fixture.registry.toolSpecifications()) {
            map.put(spec.name(), spec);
        }
        return map;
    }

    @Test
    void declaresEightToolsWithSynchronizedSchemasAndRequiredParameters() {
        assertEquals(6000, AgentToolRegistry.MAX_TOOL_RESULT_CHARS);
        assertTrue(AgentToolRegistry.MAX_TOOL_RESULT_CHARS <= 6000);
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "schema");
        List<ToolSpecification> specs = fixture.registry.toolSpecifications();
        assertEquals(8, specs.size());
        Map<String, ToolSpecification> byName = specsByName(fixture);
        assertEquals(List.of("list_workspace_files", "read_workspace_file", "write_workspace_file",
                        "delete_workspace_file", "search_workspace", "read_node_messages", "propose_branch",
                        "mutate_workspace_document"),
                List.copyOf(byName.keySet()));

        ToolSpecification read = byName.get("read_workspace_file");
        assertEquals(List.of("path"), read.parameters().required());
        assertEquals(List.of("path", "mode", "location", "cursor"), List.copyOf(read.parameters().properties().keySet()));
        assertTrue(read.parameters().properties().get("mode") instanceof JsonEnumSchema);
        JsonEnumSchema readMode = (JsonEnumSchema) read.parameters().properties().get("mode");
        assertEquals(List.of("text", "overview", "range", "continue", "visual"), readMode.enumValues());
        assertTrue(read.description().contains("不可信"));
        assertTrue(read.description().contains("宏"));
        assertTrue(read.description().contains("脚本"));

        ToolSpecification list = byName.get("list_workspace_files");
        assertEquals(List.of(), list.parameters().required());
        assertEquals(List.of("dir"), List.copyOf(list.parameters().properties().keySet()));
        assertTrue(list.description().contains("常用文件"));

        assertEquals(List.of("path", "content"), byName.get("write_workspace_file").parameters().required());
        assertEquals(List.of("path"), byName.get("delete_workspace_file").parameters().required());
        assertEquals(List.of("path", "content"),
                List.copyOf(byName.get("write_workspace_file").parameters().properties().keySet()));
        assertEquals(List.of("path"), List.copyOf(byName.get("delete_workspace_file").parameters().properties().keySet()));

        ToolSpecification search = byName.get("search_workspace");
        assertEquals(List.of("keyword"), search.parameters().required());
        assertEquals(List.of("keyword", "maxHits", "path", "location", "cursor"),
                List.copyOf(search.parameters().properties().keySet()));
        assertTrue(search.parameters().properties().get("maxHits") instanceof JsonIntegerSchema);
        assertTrue(search.description().contains("覆盖范围"));
        assertTrue(search.description().contains("完整性"));
        assertTrue(search.description().contains("尚未查完"));
        assertTrue(search.description().contains("不可信"));

        ToolSpecification messages = byName.get("read_node_messages");
        assertEquals(List.of("nodeId"), messages.parameters().required());
        assertEquals(List.of("nodeId", "limit"), List.copyOf(messages.parameters().properties().keySet()));

        ToolSpecification propose = byName.get("propose_branch");
        assertEquals(List.of("title", "reason"), propose.parameters().required());
        assertEquals(List.of("title", "intent", "reason"), List.copyOf(propose.parameters().properties().keySet()));

        ToolSpecification mutate = byName.get("mutate_workspace_document");
        assertEquals(List.of("path", "operation"), mutate.parameters().required());
        assertEquals(List.of("path", "operation", "expectedVersion", "location", "expectedOldValue", "newValue",
                        "values", "pages", "rowValues", "sourcePaths", "targetPath", "backupMode", "overwrite"),
                List.copyOf(mutate.parameters().properties().keySet()));
        assertTrue(mutate.parameters().properties().get("operation") instanceof JsonEnumSchema);
        JsonEnumSchema operation = (JsonEnumSchema) mutate.parameters().properties().get("operation");
        assertEquals(List.of("create", "set_cell", "append_row", "replace_text", "set_table_cell", "set_shape_text",
                        "replace_paragraph", "set_frame_text", "extract_pages", "merge_pages", "reorder_pages",
                        "fill_form", "transform", "crop", "resize", "rotate", "convert"),
                operation.enumValues());
        assertTrue(mutate.parameters().properties().get("values") instanceof JsonObjectSchema);
        assertEquals(Boolean.TRUE, ((JsonObjectSchema) mutate.parameters().properties().get("values")).additionalProperties());
        for (String arrayField : List.of("pages", "rowValues", "sourcePaths")) {
            assertTrue(mutate.parameters().properties().get(arrayField) instanceof JsonArraySchema, arrayField);
            assertTrue(((JsonArraySchema) mutate.parameters().properties().get(arrayField)).items() instanceof JsonStringSchema,
                    arrayField);
        }
        assertTrue(mutate.parameters().properties().get("overwrite") instanceof JsonBooleanSchema);
        JsonEnumSchema backupMode = (JsonEnumSchema) mutate.parameters().properties().get("backupMode");
        assertEquals(List.of("auto", "required", "none"), backupMode.enumValues());
        assertTrue(mutate.description().contains("expectedVersion"));
        assertTrue(mutate.description().contains("expectedOldValue"));
        assertTrue(mutate.description().contains("sheet:数据!C8"));
        assertTrue(mutate.description().contains("slide:3!shape:2"));
        assertTrue(mutate.description().contains("不可信"));
        assertTrue(mutate.description().contains("不执行"));
    }

    @Test
    void fourArgRegistryInheritsDocumentServiceFromSearchServiceWhileLegacyWiringFailsClearly() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "wiring");
        fixture.writeFile("files/report.pdf", "装配测试正文");

        // 装配约定：WorkspaceSearchService 4 参注入 DocumentService；AgentToolRegistry 旧 4 参自动取用。
        var searchWithDocs = new com.sprig.application.WorkspaceSearchService(
                fixture.db, fixture.nodeRepo, fixture.fileService, fixture.documents);
        var registryWithDocs = new AgentToolRegistry(fixture.fileService, searchWithDocs,
                fixture.nodeRepo, fixture.msgRepo);
        var read = registryWithDocs.execute(fixture.workspaceId(), fixture.root.id(),
                "read_workspace_file", "{\"path\":\"files/report.pdf\"}", null);
        assertTrue(read.success(), read.resultText());
        assertTrue(read.resultText().contains("路径: files/report.pdf"), read.resultText());
        assertTrue(read.resultText().contains("version="), read.resultText());

        // 旧 3 参/4 参装配（无文档服务）仍可构造并服务文本工具；文档工具明确提示未装配。
        var legacySearch = new com.sprig.application.WorkspaceSearchService(
                fixture.db, fixture.nodeRepo, fixture.fileService);
        var legacyRegistry = new AgentToolRegistry(fixture.fileService, legacySearch,
                fixture.nodeRepo, fixture.msgRepo);
        fixture.writeFile("files/note.md", "文本仍可用");
        var text = legacyRegistry.execute(fixture.workspaceId(), fixture.root.id(),
                "read_workspace_file", "{\"path\":\"files/note.md\"}", null);
        assertTrue(text.success(), text.resultText());
        assertEquals("文本仍可用", text.resultText());
        var doc = legacyRegistry.execute(fixture.workspaceId(), fixture.root.id(),
                "read_workspace_file", "{\"path\":\"files/report.pdf\"}", null);
        assertFalse(doc.success());
        assertTrue(doc.resultText().contains("文档服务尚未装配"), doc.resultText());
        var search = legacyRegistry.execute(fixture.workspaceId(), fixture.root.id(),
                "search_workspace", "{\"keyword\":\"装配\"}", null);
        assertTrue(search.success(), search.resultText());
        assertTrue(search.resultText().contains("未解析文档"), search.resultText());
    }

    @Test
    void rejectsMissingRequiredWrongTypeAndUnknownParameters() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "args");
        fixture.writeFile("files/note.md", "内容");

        assertFailure(fixture.execute("read_workspace_file", "{}"), "缺少必填参数: path");
        assertFailure(fixture.execute("read_workspace_file", "{\"path\":123}"), "必须是字符串");
        assertFailure(fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"bogus\":1}"), "未知参数: bogus");
        assertFailure(fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"mode\":\"raw\"}"), "不支持的读取模式");
        assertFailure(fixture.execute("write_workspace_file", "{\"path\":\"files/a.md\"}"), "缺少必填参数: content");
        assertFailure(fixture.execute("write_workspace_file", "{\"path\":\"files/a.md\",\"content\":\"x\",\"extra\":true}"),
                "未知参数: extra");
        assertFailure(fixture.execute("delete_workspace_file", "{}"), "缺少必填参数: path");
        assertFailure(fixture.execute("search_workspace", "{}"), "缺少必填参数: keyword");
        assertFailure(fixture.execute("search_workspace", "{\"keyword\":\"x\",\"maxHits\":21}"), "1..20");
        assertFailure(fixture.execute("search_workspace", "{\"keyword\":\"x\",\"maxHits\":0}"), "1..20");
        assertFailure(fixture.execute("search_workspace", "{\"keyword\":\"x\",\"maxHits\":\"3\"}"), "必须是整数");
        assertFailure(fixture.execute("search_workspace", "{\"keyword\":\"x\",\"location\":\"page:1\"}"), "仅用于指定 path");
        assertFailure(fixture.execute("read_node_messages", "{}"), "缺少必填参数: nodeId");
        assertFailure(fixture.execute("read_node_messages", "{\"nodeId\":\"n\"}"), "节点不存在");
        assertFailure(fixture.execute("propose_branch", "{\"title\":\"只有标题\"}"), "缺少必填参数: reason");
        assertFailure(fixture.execute("mutate_workspace_document", "{\"operation\":\"create\"}"), "缺少必填参数: path");
        assertFailure(fixture.execute("mutate_workspace_document", "{\"path\":\"files/a.xlsx\"}"), "缺少必填参数: operation");
        assertFailure(fixture.execute("mutate_workspace_document",
                "{\"path\":\"files/a.xlsx\",\"operation\":\"create\",\"zzz\":1}"), "未知参数: zzz");
        assertFailure(fixture.execute("read_workspace_file", "not-json"), "不是合法 JSON");
        assertFailure(fixture.execute("read_workspace_file", "[]"), "必须是 JSON 对象");
        assertFailure(fixture.execute("unknown_tool", "{}"), "未知工具");
        assertFailure(fixture.execute("list_workspace_files", "{\"dir\":123}"), "必须是字符串");
        // 无参工具/空 JSON 仍可执行
        assertTrue(fixture.execute("list_workspace_files", "{}").success());
        assertTrue(fixture.execute("list_workspace_files", null).success());
    }

    @Test
    void listsTextAndCommonFilesWithBoundariesAndTruncatesWithinBudget() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "list");
        fixture.writeFile("files/notes.md", "# 笔记\n内容");
        fixture.writeFile("files/report.pdf", "PDF 文本");
        fixture.writeFile("files/legacy.doc", "旧版 Word");
        fixture.writeFile("files/anim.gif", "GIF");
        fixture.writeFile("files/pic.png", "PNG");
        fixture.writeFile("files/raw.webp", "WEBP");

        var result = fixture.execute("list_workspace_files", "{\"dir\":\"files\"}");
        assertTrue(result.success(), result.text());
        assertTrue(result.text().length() <= 6000);
        String notesLine = lineOf(result.text(), "files/notes.md");
        String pdfLine = lineOf(result.text(), "files/report.pdf");
        String docLine = lineOf(result.text(), "files/legacy.doc");
        String gifLine = lineOf(result.text(), "files/anim.gif");
        String webpLine = lineOf(result.text(), "files/raw.webp");
        String pngLine = lineOf(result.text(), "files/pic.png");

        assertTrue(notesLine.contains("格式=文本（UTF-8）"), notesLine);
        assertTrue(notesLine.contains("大小="), notesLine);
        assertTrue(notesLine.contains("可读=是"), notesLine);
        assertTrue(notesLine.contains("可写=是"), notesLine);
        assertTrue(notesLine.contains("边界="), notesLine);

        assertTrue(pdfLine.contains("格式=PDF 文档"), pdfLine);
        assertTrue(pdfLine.contains("可写=是"), pdfLine);
        assertTrue(pdfLine.contains("边界=支持受校验的局部修改与生成"), pdfLine);
        assertTrue(pdfLine.contains("视觉识别=支持"), pdfLine);

        assertTrue(docLine.contains("格式=旧版 Word 文档 (DOC)"), docLine);
        assertTrue(docLine.contains("可写=否（只读）"), docLine);
        assertTrue(docLine.contains("首期只读，写入需后续实测"), docLine);

        assertTrue(gifLine.contains("可写=受限（不承诺同格式写回）"), gifLine);
        assertTrue(gifLine.contains("可转换为 PNG/JPEG"), gifLine);
        assertTrue(webpLine.contains("不承诺同格式写回"), webpLine);
        assertTrue(pngLine.contains("可写=是"), pngLine);
        assertTrue(pngLine.contains("支持静态图裁剪、缩放、旋转并输出 PNG/JPEG"), pngLine);

        // 节点认知文件也可列出并带标记
        var all = fixture.execute("list_workspace_files", "{}");
        assertTrue(all.success(), all.text());
        assertTrue(all.text().contains("认知文件"), all.text());

        // 空目录提示改为文本或常用文件
        var empty = fixture.execute("list_workspace_files", "{\"dir\":\"files/empty-dir\"}");
        assertTrue(empty.success(), empty.text());
        assertTrue(empty.text().contains("暂无文本文件或常用文件"), empty.text());

        // 大量文件时在 6000 字符内显式省略，而不是超长结果
        for (int i = 0; i < 120; i++) {
            fixture.writeFile("files/many-file-with-a-long-name-" + String.format("%03d", i) + ".md", "x");
        }
        var many = fixture.execute("list_workspace_files", "{\"dir\":\"files\"}");
        assertTrue(many.success(), many.text());
        assertTrue(many.text().length() <= 6000, "len=" + many.text().length());
        assertTrue(many.text().contains("因 6000 字符预算未列出"), many.text());
        assertTrue(many.text().contains("可用 dir 缩小范围"), many.text());
    }

    @Test
    void writeAndDeleteEnforceTextOnlyBoundaries() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "boundaries");
        fixture.writeFile("files/report.pdf", "原始PDF内容");
        fixture.writeFile("files/pic.png", "原始PNG内容");
        fixture.writeFile("files/legacy.doc", "旧版内容");

        var ok = fixture.execute("write_workspace_file", "{\"path\":\"files/plan.md\",\"content\":\"# 计划\\n完成\"}");
        assertTrue(ok.success(), ok.text());
        assertTrue(ok.text().contains("已写入文件: files/plan.md"), ok.text());
        assertEquals("# 计划\n完成", fixture.readFile("files/plan.md"));

        var writePdf = fixture.execute("write_workspace_file",
                "{\"path\":\"files/report.pdf\",\"content\":\"覆盖\"}");
        assertFalse(writePdf.success());
        assertTrue(writePdf.text().contains("mutate_workspace_document"), writePdf.text());
        assertTrue(writePdf.text().contains("仅允许文本文件"), writePdf.text());
        assertEquals("原始PDF内容", fixture.readFile("files/report.pdf"), "文档不能被通用文本写入覆盖");

        var writeExe = fixture.execute("write_workspace_file", "{\"path\":\"files/evil.exe\",\"content\":\"x\"}");
        assertFalse(writeExe.success());
        assertFalse(fixture.exists("files/evil.exe"));

        var writeDoc = fixture.execute("write_workspace_file", "{\"path\":\"files/legacy.doc\",\"content\":\"x\"}");
        assertFalse(writeDoc.success());
        assertEquals("旧版内容", fixture.readFile("files/legacy.doc"));

        for (String protectedPath : List.of("files/report.pdf", "files/pic.png")) {
            var deleted = fixture.execute("delete_workspace_file", "{\"path\":\"" + protectedPath + "\"}");
            assertFalse(deleted.success(), protectedPath);
            assertTrue(deleted.text().contains("二进制/常用文件不能通过通用文本删除工具绕过保护"), deleted.text());
            assertTrue(fixture.exists(protectedPath), "保护文件必须仍存在: " + protectedPath);
        }

        // cognition.md 仍不可删除
        String cognition = fixture.root.dirRelativePath() + "/cognition.md";
        var delCognition = fixture.execute("delete_workspace_file", "{\"path\":\"" + cognition + "\"}");
        assertFalse(delCognition.success());
        assertTrue(fixture.exists(cognition));

        var delText = fixture.execute("delete_workspace_file", "{\"path\":\"files/plan.md\"}");
        assertTrue(delText.success(), delText.text());
        assertFalse(fixture.exists("files/plan.md"));
    }

    @Test
    void readsTextLegacyAndSupportsExplicitChunksWithin6000() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "text-read");
        String shortText = "第一行\n第二行 中文内容";
        fixture.writeFile("files/note.md", shortText);

        // 旧调用兼容：无 mode / mode=text 返回完整 UTF-8 原文
        var legacy = fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\"}");
        assertTrue(legacy.success(), legacy.text());
        assertEquals(shortText, legacy.text());
        var explicitText = fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"mode\":\"text\"}");
        assertTrue(explicitText.success());
        assertEquals(shortText, explicitText.text());

        // 超长文本：旧式截断但最终不超过 6000
        String longText = "甲乙丙丁".repeat(2500);
        assertEquals(10000, longText.length());
        fixture.writeFile("files/long.md", longText);
        var truncated = fixture.execute("read_workspace_file", "{\"path\":\"files/long.md\"}");
        assertTrue(truncated.success(), truncated.text());
        assertEquals(6000, truncated.text().length());
        assertTrue(truncated.text().startsWith("甲乙丙丁"));
        assertTrue(truncated.text().contains("...[已截断，原文共 10000 字符]"), truncated.text());

        // 显式 range/continue 分段读完，每段 <= 6000 且给出续读语义
        StringBuilder rebuilt = new StringBuilder();
        String cursor = null;
        int calls = 0;
        while (calls < 8) {
            calls++;
            String args = cursor == null
                    ? "{\"path\":\"files/long.md\",\"mode\":\"range\",\"location\":\"offset:0\"}"
                    : "{\"path\":\"files/long.md\",\"mode\":\"continue\",\"cursor\":\"" + cursor + "\"}";
            var chunk = fixture.execute("read_workspace_file", args);
            assertTrue(chunk.success(), chunk.text());
            assertTrue(chunk.text().length() <= 6000, "len=" + chunk.text().length());
            assertTrue(chunk.text().contains("路径: files/long.md"));
            assertTrue(chunk.text().contains("格式: 文本文件（UTF-8）"));
            int marker = chunk.text().indexOf("\n---\n");
            assertTrue(marker > 0);
            rebuilt.append(chunk.text().substring(marker + "\n---\n".length()));
            if (chunk.text().contains("本次范围已读完")) {
                assertTrue(chunk.text().contains("完整性: 完整"), chunk.text());
                assertFalse(chunk.text().contains("尚未查完"), chunk.text());
                break;
            }
            assertTrue(chunk.text().contains("尚未查完"), chunk.text());
            assertTrue(chunk.text().contains("mode=continue, cursor=offset:"), chunk.text());
            cursor = extractOffsetCursor(chunk.text());
            assertNotNull(cursor, chunk.text());
        }
        assertEquals(2, calls, "10000 字符按 5000 预算应分两段读完");
        assertEquals(longText, rebuilt.toString(), "分段落盘正文必须与原文完全一致");

        // 缺 location / cursor 明确失败；不支持的模式明确说明
        var missingLocation = fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"mode\":\"range\"}");
        assertFalse(missingLocation.success());
        assertTrue(missingLocation.text().contains("location"), missingLocation.text());
        var missingCursor = fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"mode\":\"continue\"}");
        assertFalse(missingCursor.success());
        assertTrue(missingCursor.text().contains("cursor"), missingCursor.text());
        var badLocation = fixture.execute("read_workspace_file",
                "{\"path\":\"files/note.md\",\"mode\":\"range\",\"location\":\"page:2\"}");
        assertFalse(badLocation.success());
        assertTrue(badLocation.text().contains("offset:N"), badLocation.text());
        var overview = fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"mode\":\"overview\"}");
        assertFalse(overview.success());
        assertTrue(overview.text().contains("不支持 mode=overview"), overview.text());
        var visual = fixture.execute("read_workspace_file", "{\"path\":\"files/note.md\",\"mode\":\"visual\"}");
        assertFalse(visual.success());
        assertTrue(visual.text().contains("仅适用于支持视觉识别"), visual.text());
        var tooFar = fixture.execute("read_workspace_file",
                "{\"path\":\"files/note.md\",\"mode\":\"range\",\"location\":\"offset:999\"}");
        assertFalse(tooFar.success());
        assertTrue(tooFar.text().contains("超出文本长度"), tooFar.text());
    }

    @Test
    void readsNodeMessagesAndProposesBranch() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "messages");
        TopicNode child = fixture.createChild("分支节点");
        fixture.sendUserMessage(child.id(), "这是一条用于检索的测试消息");

        var ok = fixture.execute("read_node_messages", "{\"nodeId\":\"" + child.id() + "\",\"limit\":5}");
        assertTrue(ok.success(), ok.text());
        assertTrue(ok.text().contains("近期对话"), ok.text());
        assertTrue(ok.text().contains("这是一条用于检索的测试消息"), ok.text());
        assertTrue(ok.text().length() <= 6000);

        var badLimit = fixture.execute("read_node_messages", "{\"nodeId\":\"" + child.id() + "\",\"limit\":31}");
        assertFalse(badLimit.success());
        assertTrue(badLimit.text().contains("1..30"), badLimit.text());
        assertFailure(fixture.execute("read_node_messages", "{\"nodeId\":\"missing-node\"}"), "节点不存在");

        var proposal = fixture.execute("propose_branch",
                "{\"title\":\"新分支\",\"intent\":\"探索边界\",\"reason\":\"内容相对独立\"}");
        assertTrue(proposal.success(), proposal.text());
        assertEquals(1, proposal.suggestions().size());
        assertEquals("新分支", proposal.suggestions().getFirst().title());
        assertEquals("内容相对独立", proposal.suggestions().getFirst().reason());
        assertTrue(proposal.text().contains("等待用户确认"), proposal.text());

        fixture.archive(child);
        var archived = fixture.execute("read_node_messages", "{\"nodeId\":\"" + child.id() + "\"}");
        assertFalse(archived.success());
        assertTrue(archived.text().contains("不可访问或已归档"), archived.text());
    }

    private static String lineOf(String text, String needle) {
        for (String line : text.split("\n")) {
            if (line.contains(needle)) {
                return line;
            }
        }
        throw new AssertionError("未找到包含 " + needle + " 的行:\n" + text);
    }

    private static String extractOffsetCursor(String text) {
        var matcher = java.util.regex.Pattern.compile("cursor=(offset:\\d+)").matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static void assertFailure(ToolTestFixture.ToolExecutorPortResult result, String expectedFragment) {
        assertFalse(result.success(), "应失败但成功: " + result.text());
        assertTrue(result.text().contains(expectedFragment),
                "期望包含「" + expectedFragment + "」，实际: " + result.text());
        assertTrue(result.text().length() <= 6000, "失败信息也必须在 6000 字符内");
    }
}
