package com.sprig.integration;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.ContextAssemblyService;
import com.sprig.application.DocumentEngine;
import com.sprig.application.DocumentService;
import com.sprig.application.ModelClient;
import com.sprig.application.NodeRepository;
import com.sprig.application.ReferenceRepository;
import com.sprig.application.ReferenceService;
import com.sprig.application.SettingsService;
import com.sprig.application.SourceReferenceService;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.AppSettings;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ContextSourceReport;
import com.sprig.domain.MessageFileSource;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestInspection;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.SourceStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.SourceDetail;
import com.sprig.document.LibraryDocumentEngine;
import com.sprig.model.LangChain4jModelClient;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.NioWorkspaceStorage;
import com.sprig.persistence.SqliteMessageRepository;
import com.sprig.persistence.SqliteNodeRepository;
import com.sprig.persistence.SqliteReferenceRepository;
import com.sprig.persistence.SqliteSettingsRepository;
import com.sprig.persistence.SqliteUsageRepository;
import com.sprig.persistence.SqliteWorkspaceRepository;
import com.sprig.tools.AgentToolRegistry;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实 XLSX 适配器 + 真实工具 + 假模型的多轮验收：读取证据、核对旧值、带版本写回、备份、公式保留与来源过期。
 */
class CommonFilesEndToEndTest {

    private static final Pattern VERSION = Pattern.compile("version=([0-9a-f]{64})");

    @TempDir
    Path tempDir;

    @Test
    void readsRealWorkbookVerifiesOldValueWritesCellWithBackupAndMarksSourceStale() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("e2e-files.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodeRepo = new SqliteNodeRepository(db);
        var msgRepo = new SqliteMessageRepository(db);
        var refRepo = new SqliteReferenceRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        WorkspaceService workspaces = new WorkspaceService(wsRepo, nodeRepo, storage);
        Workspace ws = workspaces.createWorkspace("实验数据核对");
        TopicNode root = workspaces.getOrEnsureRootNode(ws);

        Path external = tempDir.resolve("外部-实验数据.xlsx");
        createWorkbook(external);
        WorkspaceFileService files = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        DocumentEngine engine = new LibraryDocumentEngine();
        DocumentService documents = new DocumentService(engine, files);
        files.attachDocumentService(documents);
        var entry = files.importFile(ws.id(), "files", external);
        assertEquals("files/外部-实验数据.xlsx", entry.relativePath());
        assertEquals_FilesEqual(external, storage.resolveWorkspaceRoot(ws.rootRelativePath()).resolve(entry.relativePath()));

        SourceDetail detail = documents.sourceDetail(ws.id(), entry.relativePath());
        ContextReference ref = new ContextReference("tmp-1", root.id(), ReferenceTargetType.FILE,
                entry.relativePath(), entry.name(), ReferenceScope.TEMPORARY, Instant.now(),
                detail.location(), detail.excerpt(), detail.version().sha256(),
                detail.version().modifiedMillis(), detail.version().sizeBytes());
        ReferenceService references = new ReferenceService(refRepo, nodeRepo, msgRepo);
        ContextAssemblyService assembly = new ContextAssemblyService(nodeRepo, refRepo, files, msgRepo);
        WorkspaceSearchService search = new WorkspaceSearchService(db, nodeRepo, files, documents);
        AgentToolRegistry registry = new AgentToolRegistry(files, search, nodeRepo, msgRepo, documents);

        List<String> prompts = new CopyOnWriteArrayList<>();
        AtomicInteger round = new AtomicInteger();
        AtomicReference<String> readResult = new AtomicReference<>();
        AtomicReference<String> mutateResult = new AtomicReference<>();
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                int current = round.getAndIncrement();
                try {
                    if (current == 0) {
                        SystemMessage system = (SystemMessage) request.messages().getFirst();
                        prompts.add(system.text());
                        assertTrue(system.text().contains("files/外部-实验数据.xlsx"));
                        assertTrue(system.text().contains("Excel 工作簿 (XLSX)"));
                        assertTrue(system.text().contains("read_workspace_file"));
                        assertTrue(system.text().contains("未在组装时打开") || system.text().contains("未打开文档"));
                        ToolExecutionRequest read = ToolExecutionRequest.builder().id("call_read")
                                .name("read_workspace_file")
                                .arguments("{\"path\":\"files/外部-实验数据.xlsx\",\"mode\":\"range\",\"location\":\"sheet:数据!A1:D8\"}")
                                .build();
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from(List.of(read)))
                                .finishReason(FinishReason.TOOL_EXECUTION).build());
                    } else if (current == 1) {
                        readResult.set(lastToolResult(request));
                        assertTrue(readResult.get().contains("C8: 12"));
                        assertTrue(readResult.get().contains("D2:"));
                        assertTrue(readResult.get().contains("公式 =C2*2"));
                        Matcher matcher = VERSION.matcher(readResult.get());
                        assertTrue(matcher.find(), "读取结果必须携带完整 version: " + readResult.get());
                        String version = matcher.group(1);
                        ToolExecutionRequest mutate = ToolExecutionRequest.builder().id("call_mutate")
                                .name("mutate_workspace_document")
                                .arguments("{\"path\":\"files/外部-实验数据.xlsx\",\"operation\":\"set_cell\","
                                        + "\"expectedVersion\":\"" + version + "\",\"location\":\"sheet:数据!C8\","
                                        + "\"expectedOldValue\":\"12\",\"newValue\":\"21\",\"backupMode\":\"required\","
                                        + "\"values\":{\"valueType\":\"number\"}}")
                                .build();
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from(List.of(mutate)))
                                .finishReason(FinishReason.TOOL_EXECUTION).build());
                    } else {
                        mutateResult.set(lastToolResult(request));
                        assertTrue(mutateResult.get().contains("已完成: 数据!C8 从 12 改到 21"));
                        assertTrue(mutateResult.get().contains("备份路径: files/外部-实验数据 (备份 "));
                        assertTrue(mutateResult.get().contains("其余 41 个非目标单元格的显示值与公式均未变")
                                || mutateResult.get().contains("非目标单元格"));
                        handler.onPartialResponse("已将数据!C8 从 12 改为 21，并保留公式与备份。");
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from("已将数据!C8 从 12 改为 21，并保留公式与备份。"))
                                .finishReason(FinishReason.STOP).build());
                    }
                } catch (Throwable failure) {
                    handler.onError(failure);
                }
            }
        };
        ModelClient client = new LangChain4jModelClient("http://localhost", "fake", Duration.ofSeconds(15), model);
        SettingsService settingsService = new SettingsService(new SqliteSettingsRepository(db));
        AppSettings settings = settingsService.getSettings();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<RequestStatus> status = new AtomicReference<>();
        AtomicReference<String> finalText = new AtomicReference<>();
        AtomicReference<RequestInspection> inspectionRef = new AtomicReference<>();
        try (ChatService chat = new ChatService(msgRepo, wsRepo, client, registry, assembly,
                new SqliteUsageRepository(db), settingsService)) {
            chat.sendMessage(ws.id(), root.id(), "对照实验表，把 C8 的旧值 12 改成 21，保留公式并备份。",
                    List.of(ref), new ChatStreamListener() {
                        @Override public void onDelta(String w, String n, String r, String d) {}
                        @Override public void onTerminal(String w, String n, String r, RequestStatus s, String t, String e) {
                            status.set(s);
                            finalText.set(t);
                            done.countDown();
                        }
                        @Override public void onPersistenceFailure(String w, String n, String r, Throwable e) { done.countDown(); }
                    }, settings);
            assertTrue(done.await(20, TimeUnit.SECONDS), "模型工具循环未在超时内完成");
            inspectionRef.set(chat.getLastInspection(root.id()));
        }
        assertEquals(RequestStatus.COMPLETED, status.get());
        assertEquals("已将数据!C8 从 12 改为 21，并保留公式与备份。", finalText.get());
        assertEquals(3, round.get());
        assertTrue(prompts.getFirst().contains("sheet:数据!A1:"), prompts.getFirst());

        Path rootPath = storage.resolveWorkspaceRoot(ws.rootRelativePath());
        String changed = storage.resolveWorkspaceRoot(ws.rootRelativePath()).resolve(entry.relativePath()).toString();
        try (XSSFWorkbook wb = new XSSFWorkbook(Files.newInputStream(Path.of(changed)))) {
            Sheet data = wb.getSheet("数据");
            assertEquals(21.0, data.getRow(7).getCell(2).getNumericCellValue());
            assertEquals("C2*2", data.getRow(1).getCell(3).getCellFormula());
            assertEquals("SUM(C2:C7)", data.getRow(2).getCell(3).getCellFormula());
            assertEquals("IF(C4>20,C4,0)", data.getRow(3).getCell(3).getCellFormula());
        }
        var backups = files.listFiles(ws.id(), null, false).stream()
                .filter(item -> item.relativePath().contains("(备份 ")).toList();
        assertEquals(1, backups.size());
        try (XSSFWorkbook backup = new XSSFWorkbook(Files.newInputStream(rootPath.resolve(backups.getFirst().relativePath())))) {
            assertEquals(12.0, backup.getSheet("数据").getRow(7).getCell(2).getNumericCellValue());
            assertEquals("C2*2", backup.getSheet("数据").getRow(1).getCell(3).getCellFormula());
        }

        RequestInspection inspection = inspectionRef.get();
        assertNotNull(inspection);
        assertTrue(inspection.totalChars() <= inspection.budgetChars());
        assertEquals(2, inspection.toolCalls().size());
        assertEquals("read_workspace_file", inspection.toolCalls().getFirst().toolName());
        assertTrue(inspection.toolCalls().getFirst().success());
        assertEquals("mutate_workspace_document", inspection.toolCalls().getLast().toolName());
        assertTrue(inspection.toolCalls().getLast().success());
        ContextSourceReport documentSource = inspection.sources().stream()
                .filter(source -> source.sourceKey().equals("file:files/外部-实验数据.xlsx"))
                .findFirst().orElseThrow();
        assertEquals("DOCUMENT_REFERENCE", documentSource.loadMode());
        assertTrue(documentSource.note().contains("未打开文档"));
        assertTrue(documentSource.charsUsed() > 0);

        List<MessageFileSource> messageSources = msgRepo.fileSourceDetails(root.id());
        assertEquals(1, messageSources.size());
        assertEquals("files/外部-实验数据.xlsx", messageSources.getFirst().path());
        assertEquals(detail.version().sha256(), messageSources.getFirst().versionSha256());
        assertTrue(messageSources.getFirst().location().startsWith("sheet:数据!A1:"),
                messageSources.getFirst().location());
        SourceReferenceService sourceReferences = new SourceReferenceService(msgRepo, documents, files);
        var view = sourceReferences.nodeSources(ws.id(), root.id()).getFirst();
        assertEquals(SourceStatus.STALE, view.status(), "写回后旧来源应标为版本已变化");
        assertTrue(view.stale());
        assertTrue(view.formattedLabel().startsWith("外部-实验数据.xlsx · 数据!A1:"), view.formattedLabel());
    }

    private static String lastToolResult(ChatRequest request) {
        List<ToolExecutionResultMessage> results = new ArrayList<>();
        request.messages().forEach(message -> {
            if (message instanceof ToolExecutionResultMessage result) {
                results.add(result);
            }
        });
        return results.isEmpty() ? "" : results.getLast().text();
    }

    private static void assertEquals_FilesEqual(Path expected, Path actual) throws Exception {
        assertEquals(com.sprig.application.FileVersions.sha256(expected), com.sprig.application.FileVersions.sha256(actual));
    }

    private static void createWorkbook(Path path) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("数据");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("序号");
            header.createCell(1).setCellValue("实验名称");
            header.createCell(2).setCellValue("测量值");
            header.createCell(3).setCellValue("计算值");
            for (int i = 1; i <= 6; i++) {
                Row row = sheet.createRow(i);
                row.createCell(0).setCellValue(i);
                row.createCell(1).setCellValue("样品 " + i);
                row.createCell(2).setCellValue(10 + i * 2);
            }
            sheet.getRow(1).createCell(3).setCellFormula("C2*2");
            sheet.getRow(2).createCell(3).setCellFormula("SUM(C2:C7)");
            sheet.getRow(3).createCell(3).setCellFormula("IF(C4>20,C4,0)");
            Row target = sheet.createRow(7);
            target.createCell(0).setCellValue(7);
            target.createCell(1).setCellValue("待复核");
            target.createCell(2).setCellValue(12);
            target.createCell(3).setCellValue(0);
            Sheet score = wb.createSheet("评分");
            score.createRow(0).createCell(0).setCellValue("项目");
            score.createRow(1).createCell(0).setCellValue("计算正确性");
            score.getRow(1).createCell(1).setCellFormula("SUM(C2:C7)");
            try (OutputStream out = Files.newOutputStream(path)) {
                wb.write(out);
            }
        }
    }
}
