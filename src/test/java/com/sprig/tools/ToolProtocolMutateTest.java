package com.sprig.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentMutationRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolProtocolMutateTest {

    @TempDir
    Path tempDir;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern VERSION = Pattern.compile("version=([0-9a-f]{64})");
    private static final Pattern NEW_VERSION = Pattern.compile("→ ([0-9a-f]{64})");
    private static final Pattern BACKUP_PATH = Pattern.compile("备份路径: ([^\\n]+)");

    @Test
    void mutatesSpreadsheetCellAndReturnsOldNewVersionInvariants() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "mutate-cell");
        fixture.writeFile("files/sheet.xlsx", "A1=旧值\nB1=保留\n");
        String version = readVersion(fixture, "files/sheet.xlsx");

        Map<String, Object> args = args(
                "path", "files/sheet.xlsx",
                "operation", "set_cell",
                "location", "sheet:数据!A1",
                "expectedVersion", version,
                "expectedOldValue", "旧值",
                "newValue", "新值",
                "backupMode", "none");
        var result = fixture.execute("mutate_workspace_document", json(args));
        assertTrue(result.success(), result.text());
        String text = result.text();
        assertTrue(text.length() <= 6000);
        String newVersion = match(NEW_VERSION, text);
        assertNotNull(newVersion, text);
        assertFalse(newVersion.equals(version));
        assertEquals(64, newVersion.length());

        assertTrue(text.contains("已完成: sheet:数据!A1：已将「旧值」改为「新值」"), text);
        assertTrue(text.contains("操作: set_cell | 类型: 原地修改"), text);
        assertTrue(text.contains("文件: files/sheet.xlsx | 格式: Excel 工作簿 (XLSX)"), text);
        assertTrue(text.contains("版本: " + version.substring(0, 12) + " → " + newVersion), text);
        assertTrue(text.contains("后续修改请使用新 expectedVersion=" + newVersion), text);
        assertTrue(text.contains("备份路径: 未创建备份"), text);
        assertTrue(text.contains("不变量核对:\n- 重新打开临时文件校验通过\n- 非目标内容保持不变（模拟核对）"), text);
        assertTrue(text.contains("warnings:\n- （无）"), text);
        assertTrue(text.contains("其余未涉及内容请以不变量核对为准；复杂排版仍需人工复核"), text);
        assertFalse(text.contains("未创建备份\n- 重新打开"));
        assertTrue(fixture.readFile("files/sheet.xlsx").contains("A1=新值"));
        assertTrue(fixture.readFile("files/sheet.xlsx").contains("B1=保留"));

        assertEquals(1, fixture.engine.mutateRequests.size());
        DocumentMutationRequest request = fixture.engine.mutateRequests.getFirst();
        assertEquals("files/sheet.xlsx", request.path());
        assertEquals("set_cell", request.operation());
        assertEquals(version, request.expectedVersion());
        assertEquals("sheet:数据!A1", request.location());
        assertEquals("旧值", request.expectedOldValue());
        assertEquals("新值", request.newValue());
        assertEquals(BackupMode.NONE, request.backupMode());
        assertFalse(request.overwrite());
        assertTrue(request.values().isEmpty());
        assertTrue(request.pages().isEmpty());
        assertTrue(request.rowValues().isEmpty());
        assertTrue(request.sourcePaths().isEmpty());
        assertEquals("", request.targetPath());
        assertFalse(request.create());

        // 读取结果中的完整 version 可直接回传；新版本生效
        assertEquals(newVersion, readVersion(fixture, "files/sheet.xlsx"));
        Map<String, Object> second = args(
                "path", "files/sheet.xlsx",
                "operation", "set_cell",
                "location", "sheet:数据!A1",
                "expectedVersion", newVersion,
                "expectedOldValue", "新值",
                "newValue", "第三值",
                "backupMode", "none");
        var secondResult = fixture.execute("mutate_workspace_document", json(second));
        assertTrue(secondResult.success(), secondResult.text());
        assertTrue(fixture.readFile("files/sheet.xlsx").contains("A1=第三值"));
    }

    @Test
    void autoBackupForPdfRecordsBackupPathAndWarnings() throws Exception {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "mutate-backup");
        String original = "封面\n\f正文 旧文本 尾\n\f结束";
        fixture.writeFile("files/report.pdf", original);
        String version = readVersion(fixture, "files/report.pdf");
        fixture.engine.mutateWarnings = List.of("页眉字体可能变化，请复核", "公式引用需人工确认");

        Map<String, Object> args = args(
                "path", "files/report.pdf",
                "operation", "replace_text",
                "location", "page:2",
                "expectedVersion", version,
                "expectedOldValue", "旧文本",
                "newValue", "新文本");
        var result = fixture.execute("mutate_workspace_document", json(args));
        assertTrue(result.success(), result.text());
        String text = result.text();
        String backupPath = match(BACKUP_PATH, text);
        assertNotNull(backupPath, text);
        assertTrue(backupPath.startsWith("files/report (备份 "), backupPath);
        assertTrue(backupPath.endsWith(".pdf"), backupPath);
        assertFalse(text.contains("未创建备份"), text);
        assertTrue(text.contains("warnings:\n- 页眉字体可能变化，请复核\n- 公式引用需人工确认"), text);
        assertTrue(text.contains("不变量核对:"), text);
        assertTrue(text.contains("其余未涉及内容请以不变量核对为准；复杂排版仍需人工复核"), text);
        assertTrue(fixture.exists(backupPath), "备份文件应实际存在: " + backupPath);
        assertEquals(original, fixture.readFile(backupPath), "备份内容应为修改前原文");
        assertTrue(fixture.readFile("files/report.pdf").contains("新文本"));
        assertFalse(fixture.readFile("files/report.pdf").contains("旧文本"));

        assertEquals(1, fixture.engine.mutateRequests.size());
        DocumentMutationRequest request = fixture.engine.mutateRequests.getFirst();
        assertEquals(BackupMode.AUTO, request.backupMode());
        assertFalse(request.overwrite());
        assertEquals("replace_text", request.operation());
        assertEquals("page:2", request.location());
    }

    @Test
    void createAndSaveAsKeepRequestFieldsAndSemantics() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "mutate-create");

        // create：path 即新文件路径，不需要 expectedVersion，未创建备份
        Map<String, Object> createArgs = args(
                "path", "files/新文档.xlsx",
                "operation", "create",
                "newValue", "新建内容",
                "values", Map.of("title", "新表"));
        var created = fixture.execute("mutate_workspace_document", json(createArgs));
        assertTrue(created.success(), created.text());
        String createdText = created.text();
        String createdVersion = match(NEW_VERSION, createdText);
        assertNotNull(createdVersion, createdText);
        assertTrue(createdText.contains("已完成: 新建 Excel 工作簿 (XLSX)：新建内容"), createdText);
        assertTrue(createdText.contains("操作: create | 类型: 新建（新文件）"), createdText);
        assertTrue(createdText.contains("文件: files/新文档.xlsx | 格式: Excel 工作簿 (XLSX)"), createdText);
        assertTrue(createdText.contains("版本: 无 → " + createdVersion), createdText);
        assertTrue(createdText.contains("后续修改请使用新 expectedVersion=" + createdVersion), createdText);
        assertTrue(createdText.contains("备份路径: 未创建备份"), createdText);
        assertEquals("新建内容\n", fixture.readFile("files/新文档.xlsx"));
        DocumentMutationRequest createRequest = fixture.engine.mutateRequests.getFirst();
        assertEquals("files/新文档.xlsx", createRequest.path());
        assertEquals("", createRequest.targetPath());
        assertEquals("create", createRequest.operation());
        assertEquals("", createRequest.expectedVersion());
        assertEquals("新建内容", createRequest.newValue());
        assertNull(createRequest.expectedOldValue());
        assertEquals("新表", createRequest.values().get("title"));
        assertEquals(BackupMode.AUTO, createRequest.backupMode());
        assertFalse(createRequest.overwrite());

        // create 同时给 path 与 targetPath：原样传给 request，以 targetPath 落盘
        Map<String, Object> createTarget = args(
                "path", "files/ignored.xlsx",
                "operation", "create",
                "targetPath", "files/目标.xlsx",
                "newValue", "目标内容");
        var createdTarget = fixture.execute("mutate_workspace_document", json(createTarget));
        assertTrue(createdTarget.success(), createdTarget.text());
        assertTrue(createdTarget.text().contains("文件: files/目标.xlsx"), createdTarget.text());
        assertTrue(createdTarget.text().contains("类型: 新建（新文件）"), createdTarget.text());
        assertTrue(fixture.exists("files/目标.xlsx"));
        assertFalse(fixture.exists("files/ignored.xlsx"));
        DocumentMutationRequest targetRequest = fixture.engine.mutateRequests.getLast();
        assertEquals("files/ignored.xlsx", targetRequest.path());
        assertEquals("files/目标.xlsx", targetRequest.targetPath());

        // create 已存在目标：失败
        int beforeExisting = fixture.engine.mutateRequests.size();
        var existing = fixture.execute("mutate_workspace_document",
                json(args("path", "files/新文档.xlsx", "operation", "create")));
        assertFalse(existing.success());
        assertTrue(existing.text().contains("新建文档的目标已存在"), existing.text());
        assertEquals(beforeExisting, fixture.engine.mutateRequests.size());

        // 另存：原文件保留，目标写入；不备份
        String sourceVersion = readVersion(fixture, "files/新文档.xlsx");
        Map<String, Object> saveAs = args(
                "path", "files/新文档.xlsx",
                "operation", "replace_text",
                "location", "paragraph:1",
                "expectedVersion", sourceVersion,
                "expectedOldValue", "新建内容",
                "newValue", "另存内容",
                "targetPath", "files/新文档-副本.xlsx");
        var savedAs = fixture.execute("mutate_workspace_document", json(saveAs));
        assertTrue(savedAs.success(), savedAs.text());
        assertTrue(savedAs.text().contains("操作: replace_text | 类型: 另存（原文件保留: files/新文档.xlsx）"),
                savedAs.text());
        assertTrue(savedAs.text().contains("文件: files/新文档-副本.xlsx | 格式: Excel 工作簿 (XLSX)"), savedAs.text());
        assertTrue(savedAs.text().contains("备份路径: 未创建备份"), savedAs.text());
        assertEquals("新建内容\n", fixture.readFile("files/新文档.xlsx"), "另存不得改动原文件");
        assertEquals("另存内容\n", fixture.readFile("files/新文档-副本.xlsx"));
        DocumentMutationRequest saveAsRequest = fixture.engine.mutateRequests.getLast();
        assertEquals("files/新文档-副本.xlsx", saveAsRequest.targetPath());
        assertTrue(saveAsRequest.saveAs());
        assertFalse(saveAsRequest.overwrite());

        // 另存到已存在目标：overwrite 默认 false 拒绝；true 才允许覆盖
        fixture.writeFile("files/已有.xlsx", "已有内容\n");
        int beforeOverwrite = fixture.engine.mutateRequests.size();
        Map<String, Object> overwriteFalse = args(
                "path", "files/新文档.xlsx",
                "operation", "replace_text",
                "location", "paragraph:1",
                "expectedVersion", sourceVersion,
                "expectedOldValue", "新建内容",
                "newValue", "覆盖内容",
                "targetPath", "files/已有.xlsx");
        var rejected = fixture.execute("mutate_workspace_document", json(overwriteFalse));
        assertFalse(rejected.success());
        assertTrue(rejected.text().contains("目标文件已存在，不能覆盖"), rejected.text());
        assertEquals(beforeOverwrite, fixture.engine.mutateRequests.size());
        assertEquals("已有内容\n", fixture.readFile("files/已有.xlsx"));

        Map<String, Object> overwriteTrue = args(
                "path", "files/新文档.xlsx",
                "operation", "replace_text",
                "location", "paragraph:1",
                "expectedVersion", sourceVersion,
                "expectedOldValue", "新建内容",
                "newValue", "覆盖内容",
                "targetPath", "files/已有.xlsx",
                "overwrite", true);
        var overwritten = fixture.execute("mutate_workspace_document", json(overwriteTrue));
        assertTrue(overwritten.success(), overwritten.text());
        assertTrue(overwritten.text().contains("overwrite=true"), overwritten.text());
        assertTrue(overwritten.text().contains("类型: 另存"), overwritten.text());
        assertEquals("覆盖内容\n", fixture.readFile("files/已有.xlsx"));
        assertTrue(fixture.engine.mutateRequests.getLast().overwrite());
        assertEquals("新建内容\n", fixture.readFile("files/新文档.xlsx"));
    }

    @Test
    void mapsValuesScalarsJsonStringsArraysAndBackupModesIntoRequest() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "mutate-map");
        fixture.writeFile("files/sheet.xlsx", "A1=旧值\n");
        fixture.writeFile("files/report.pdf", "封面\f正文\f结束");
        fixture.writeFile("files/extra.pdf", "补充页");

        // append_row：rowValues、values 标量/对象/数组/布尔/null、required 备份
        String sheetVersion = readVersion(fixture, "files/sheet.xlsx");
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("width", 100);
        values.put("height", 50.5);
        values.put("rotate", 90);
        values.put("valueType", "text");
        values.put("sheets", List.of("数据", "汇总"));
        Map<String, Object> crop = new LinkedHashMap<>();
        crop.put("x", 1);
        crop.put("y", 2);
        values.put("crop", crop);
        values.put("flag", true);
        values.put("none", null);
        Map<String, Object> appendArgs = args(
                "path", "files/sheet.xlsx",
                "operation", "append_row",
                "expectedVersion", sheetVersion,
                "rowValues", List.of("甲", "乙", "丙"),
                "values", values,
                "backupMode", "required");
        var appended = fixture.execute("mutate_workspace_document", json(appendArgs));
        assertTrue(appended.success(), appended.text());
        assertFalse(appended.text().contains("未创建备份"), appended.text());
        assertTrue(appended.text().contains("备份路径: files/sheet (备份 "), appended.text());
        assertTrue(fixture.readFile("files/sheet.xlsx").endsWith("甲\t乙\t丙\n"), fixture.readFile("files/sheet.xlsx"));
        DocumentMutationRequest appendRequest = fixture.engine.mutateRequests.getLast();
        assertEquals("append_row", appendRequest.operation());
        assertEquals(List.of("甲", "乙", "丙"), appendRequest.rowValues());
        assertEquals(BackupMode.REQUIRED, appendRequest.backupMode());
        assertEquals("100", appendRequest.values().get("width"));
        assertEquals("50.5", appendRequest.values().get("height"));
        assertEquals("90", appendRequest.values().get("rotate"));
        assertEquals("text", appendRequest.values().get("valueType"));
        assertEquals("[\"数据\",\"汇总\"]", appendRequest.values().get("sheets"));
        assertEquals("{\"x\":1,\"y\":2}", appendRequest.values().get("crop"));
        assertEquals("true", appendRequest.values().get("flag"));
        assertEquals("", appendRequest.values().get("none"));
        assertTrue(appendRequest.pages().isEmpty());
        assertTrue(appendRequest.sourcePaths().isEmpty());
        assertEquals("", appendRequest.targetPath());
        assertFalse(appendRequest.overwrite());
        assertNull(appendRequest.expectedOldValue());
        assertNull(appendRequest.newValue());
        assertEquals("", appendRequest.location());

        // reorder_pages：pages 数组透传 + targetPath 另存
        String reportVersion = readVersion(fixture, "files/report.pdf");
        String originalReport = fixture.readFile("files/report.pdf");
        Map<String, Object> reorderArgs = args(
                "path", "files/report.pdf",
                "operation", "reorder_pages",
                "expectedVersion", reportVersion,
                "pages", List.of("page:3", "page:1", "page:2"),
                "targetPath", "files/reordered.pdf");
        var reordered = fixture.execute("mutate_workspace_document", json(reorderArgs));
        assertTrue(reordered.success(), reordered.text());
        assertTrue(reordered.text().contains("类型: 另存"), reordered.text());
        assertEquals(List.of("page:3", "page:1", "page:2"), fixture.engine.mutateRequests.getLast().pages());
        assertEquals("files/reordered.pdf", fixture.engine.mutateRequests.getLast().targetPath());
        assertEquals("结束\f封面\f正文", fixture.readFile("files/reordered.pdf"));
        assertEquals(originalReport, fixture.readFile("files/report.pdf"));

        // merge_pages：sourcePaths 数组透传，合并源实际生效
        Map<String, Object> mergeArgs = args(
                "path", "files/report.pdf",
                "operation", "merge_pages",
                "expectedVersion", reportVersion,
                "pages", List.of("page:1", "page:2"),
                "sourcePaths", List.of("files/extra.pdf"),
                "targetPath", "files/merged.pdf");
        var merged = fixture.execute("mutate_workspace_document", json(mergeArgs));
        assertTrue(merged.success(), merged.text());
        DocumentMutationRequest mergeRequest = fixture.engine.mutateRequests.getLast();
        assertEquals("merge_pages", mergeRequest.operation());
        assertEquals(List.of("page:1", "page:2"), mergeRequest.pages());
        assertEquals(List.of("files/extra.pdf"), mergeRequest.sourcePaths());
        assertEquals("files/merged.pdf", mergeRequest.targetPath());
        assertTrue(fixture.readFile("files/merged.pdf").contains("补充页"));
        assertEquals(originalReport, fixture.readFile("files/report.pdf"));

        // fill_form：values 原样映射为字符串；PDF 自动备份
        Map<String, Object> formValues = new LinkedHashMap<>();
        formValues.put("姓名", "张三");
        formValues.put("age", 30);
        formValues.put("agree", true);
        Map<String, Object> fillArgs = args(
                "path", "files/report.pdf",
                "operation", "fill_form",
                "expectedVersion", reportVersion,
                "values", formValues);
        var filled = fixture.execute("mutate_workspace_document", json(fillArgs));
        assertTrue(filled.success(), filled.text());
        assertFalse(filled.text().contains("未创建备份"), filled.text());
        DocumentMutationRequest fillRequest = fixture.engine.mutateRequests.getLast();
        assertEquals("fill_form", fillRequest.operation());
        assertEquals("张三", fillRequest.values().get("姓名"));
        assertEquals("30", fillRequest.values().get("age"));
        assertEquals("true", fillRequest.values().get("agree"));
        assertEquals(BackupMode.AUTO, fillRequest.backupMode());
        String filledContent = fixture.readFile("files/report.pdf");
        assertTrue(filledContent.contains("姓名=张三"), filledContent);
        assertTrue(filledContent.contains("age=30"), filledContent);
        assertTrue(filledContent.contains("agree=true"), filledContent);
    }

    @Test
    void rejectsInvalidArgumentsAndPreservesDocumentServiceErrors() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "mutate-errors");
        fixture.writeFile("files/sheet.xlsx", "A1=旧值\n");
        fixture.writeFile("files/legacy.doc", "旧版内容");
        fixture.writeFile("files/note.md", "普通文本");
        String version = readVersion(fixture, "files/sheet.xlsx");
        String legacyVersion = readVersion(fixture, "files/legacy.doc");

        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "hack", "expectedVersion", version))),
                "不支持的文档变更操作");
        assertFailure(fixture.execute("mutate_workspace_document", json(args("operation", "create"))),
                "缺少必填参数: path");
        assertFailure(fixture.execute("mutate_workspace_document", json(args("path", "  ", "operation", "create"))),
                "缺少必填参数: path");
        assertFailure(fixture.execute("mutate_workspace_document", json(args("path", "files/sheet.xlsx"))),
                "缺少必填参数: operation");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "fill_form", "values", List.of("a")))),
                "values 必须是 JSON 对象");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "fill_form", "values", "x"))),
                "values 必须是 JSON 对象");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "reorder_pages", "pages", "page:1"))),
                "pages 必须是字符串数组");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "reorder_pages", "pages", List.of(1)))),
                "pages[0] 必须是字符串");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "append_row", "rowValues", List.of(1)))),
                "rowValues[0] 必须是字符串");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/report.pdf", "operation", "merge_pages", "sourcePaths", "x"))),
                "sourcePaths 必须是字符串数组");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "backupMode", "bogus"))),
                "不支持的备份策略");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "overwrite", "yes"))),
                "overwrite 必须是布尔值");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "newValue", 42))),
                "newValue 必须是字符串");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "expectedOldValue", 42))),
                "expectedOldValue 必须是字符串");
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "foo", 1))),
                "未知参数: foo");
        assertTrue(fixture.engine.mutateRequests.isEmpty(), "参数校验失败时不得调用适配器");

        // 缺 expectedVersion：由 DocumentService 抛出并保留原文
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "location", "sheet:数据!A1",
                        "expectedOldValue", "旧值", "newValue", "新值"))),
                "修改已有文件必须提供 expectedVersion");
        // 并发冲突/版本不符：由 DocumentService 抛出并保留原文
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "location", "sheet:数据!A1",
                        "expectedVersion", "0".repeat(64), "expectedOldValue", "旧值", "newValue", "新值"))),
                "文件版本已变化");
        assertTrue(fixture.engine.mutateRequests.isEmpty(), "版本校验失败时不得调用适配器");
        assertEquals("A1=旧值\n", fixture.readFile("files/sheet.xlsx"));

        // 旧值不符：适配器抛出，DocumentService 包装后保留原文
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "location", "sheet:数据!A1",
                        "expectedVersion", version, "expectedOldValue", "不存在的旧值", "newValue", "新值"))),
                "旧值不匹配");
        assertEquals("A1=旧值\n", fixture.readFile("files/sheet.xlsx"), "失败时不得改动原文件");

        // 缺少 expectedOldValue：适配器拒绝，保留原文
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "location", "sheet:数据!A1",
                        "expectedVersion", version, "newValue", "新值"))),
                "缺少 expectedOldValue");

        // 只读旧版 Office：不调用适配器，保留 DocumentService 原文
        int beforeReadonly = fixture.engine.mutateRequests.size();
        var readonly = fixture.execute("mutate_workspace_document",
                json(args("path", "files/legacy.doc", "operation", "replace_text", "location", "paragraph:1",
                        "expectedVersion", legacyVersion, "expectedOldValue", "旧版", "newValue", "新")));
        assertFalse(readonly.success());
        assertTrue(readonly.text().contains("首期只读，写入需后续实测"), readonly.text());
        assertTrue(readonly.text().contains("旧版 Word 文档 (DOC)"), readonly.text());
        assertEquals(beforeReadonly, fixture.engine.mutateRequests.size(), "只读文档不得进入适配器写入");
        assertEquals("旧版内容", fixture.readFile("files/legacy.doc"));

        // 文本文件不能借 mutate 绕过边界
        assertFailure(fixture.execute("mutate_workspace_document",
                json(args("path", "files/note.md", "operation", "replace_text", "location", "paragraph:1",
                        "expectedVersion", "x", "expectedOldValue", "普通", "newValue", "改"))),
                "不是受支持的常用文件格式");
        assertEquals("普通文本", fixture.readFile("files/note.md"));
    }

    @Test
    void boundsLargeMutationResultWithin6000WhileKeepingVersionAndFooter() {
        ToolTestFixture fixture = ToolTestFixture.create(tempDir, "mutate-large");
        fixture.writeFile("files/sheet.xlsx", "A1=旧值\n");
        String version = readVersion(fixture, "files/sheet.xlsx");
        List<String> invariants = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            invariants.add("不变量 " + String.format("%02d", i) + " " + "核".repeat(180));
        }
        List<String> warnings = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            warnings.add("警告 " + String.format("%02d", i) + " " + "警".repeat(180));
        }
        fixture.engine.mutateInvariants = invariants;
        fixture.engine.mutateWarnings = warnings;

        var result = fixture.execute("mutate_workspace_document",
                json(args("path", "files/sheet.xlsx", "operation", "set_cell", "location", "sheet:数据!A1",
                        "expectedVersion", version, "expectedOldValue", "旧值", "newValue", "新值",
                        "backupMode", "none")));
        assertTrue(result.success(), result.text());
        String text = result.text();
        assertTrue(text.length() <= 6000, "len=" + text.length());
        assertTrue(text.contains("已完成: "), text);
        String newVersion = match(NEW_VERSION, text);
        assertNotNull(newVersion, "完整新版本号不得被截掉");
        assertTrue(text.contains("版本: " + version.substring(0, 12) + " → " + newVersion), text);
        assertTrue(text.contains("后续修改请使用新 expectedVersion=" + newVersion), text);
        assertTrue(text.contains("备份路径: 未创建备份"), text);
        assertTrue(text.contains("不变量核对:\n- 不变量 00"), text);
        assertTrue(text.contains("warnings:\n- 警告 00"), text);
        assertTrue(text.contains("因 6000 字符预算未逐项展示"), text);
        assertTrue(text.endsWith("其余未涉及内容请以不变量核对为准；复杂排版仍需人工复核\n"),
                "结尾复核提示必须完整保留: " + text.substring(Math.max(0, text.length() - 120)));
        assertFalse(text.contains("[已截断"), "结构化结果不得走盲目的通用截断");
        assertTrue(text.contains("核"), text);
    }

    private static String readVersion(ToolTestFixture fixture, String path) {
        var read = fixture.execute("read_workspace_file", json(args("path", path)));
        assertTrue(read.success(), read.text());
        String version = match(VERSION, read.text());
        assertNotNull(version, "读取文档必须返回完整 version: " + read.text());
        assertEquals(64, version.length());
        return version;
    }

    private static Map<String, Object> args(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    private static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String match(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static void assertFailure(ToolTestFixture.ToolExecutorPortResult result, String expectedFragment) {
        assertFalse(result.success(), "应失败但成功: " + result.text());
        assertTrue(result.text().contains(expectedFragment),
                "期望包含「" + expectedFragment + "」，实际: " + result.text());
        assertTrue(result.text().length() <= 6000, "失败信息也必须在 6000 字符内");
    }
}
