package com.sprig.integration;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.ContextAssemblyService;
import com.sprig.application.DocumentService;
import com.sprig.application.ModelClient;
import com.sprig.application.ReferenceService;
import com.sprig.application.SettingsService;
import com.sprig.application.VisualAccessRequest;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ModelProviderPreset;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestInspection;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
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
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.FinishReason;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实扫描 PDF + 真实工具 + 假模型：先读文字证据，工具请求视觉范围，用户许可后才在工具响应之后追加带来源图片。
 */
class ScannedPdfVisionFlowTest {

    @TempDir
    Path tempDir;

    @Test
    void sendsScannedPageImageOnlyAfterPermissionAndOnlyAfterToolResults() throws Exception {
        verifyScan(false);
    }

    @Test
    void uploadedFirstMessageIncludesImagesWithoutPermissionCallback() throws Exception {
        verifyScan(true);
    }

    private void verifyScan(boolean uploaded) throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("vision-flow.db"));
        db.initializeSchema();
        var wsRepo = new SqliteWorkspaceRepository(db);
        var nodeRepo = new SqliteNodeRepository(db);
        var msgRepo = new SqliteMessageRepository(db);
        var refRepo = new SqliteReferenceRepository(db);
        var storage = new NioWorkspaceStorage(tempDir);
        Path external = tempDir.resolve("扫描页.pdf");
        createScannedPdf(external);
        WorkspaceFileService files = new WorkspaceFileService(wsRepo, nodeRepo, storage);
        DocumentService documents = new DocumentService(new LibraryDocumentEngine(), files);
        files.attachDocumentService(documents);
        WorkspaceService workspaces = new WorkspaceService(wsRepo, nodeRepo, storage, documents);
        var first = workspaces.prepareFirstMessage(List.of(external), files);
        assertTrue(first.failures().isEmpty());
        Workspace ws = first.workspace();
        TopicNode root = workspaces.getOrEnsureRootNode(ws);
        ContextReference attachment = first.references().getFirst();
        assertTrue(attachment.uploadedPdf());
        assertEquals("files/扫描页.pdf", attachment.targetRef());
        SourceDetail detail = documents.sourceDetail(ws.id(), attachment.targetRef());
        ContextReference ref = uploaded ? attachment : new ContextReference("tmp-1", root.id(), ReferenceTargetType.FILE,
                attachment.targetRef(), attachment.displayLabel(), ReferenceScope.TEMPORARY, Instant.now(),
                detail.location(), detail.excerpt(), detail.version().sha256(),
                detail.version().modifiedMillis(), detail.version().sizeBytes());

        ContextAssemblyService assembly = new ContextAssemblyService(nodeRepo, refRepo, files, msgRepo);
        WorkspaceSearchService search = new WorkspaceSearchService(db, nodeRepo, files, documents);
        AgentToolRegistry registry = new AgentToolRegistry(files, search, nodeRepo, msgRepo, documents);

        List<ChatRequest> requests = new CopyOnWriteArrayList<>();
        AtomicInteger round = new AtomicInteger();
        List<VisualAccessRequest> permissions = new CopyOnWriteArrayList<>();
        String base64 = "iVBORw0KGgo";
        StreamingChatModel model = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                requests.add(request);
                int current = round.getAndIncrement();
                try {
                    if (current == 0) {
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from(List.of(ToolExecutionRequest.builder().id("read-overview")
                                        .name("read_workspace_file")
                                        .arguments("{\"path\":\"files/扫描页.pdf\",\"mode\":\"overview\"}").build())))
                                .finishReason(FinishReason.TOOL_EXECUTION).build());
                    } else if (current == 1) {
                        String overview = lastToolResult(request);
                        assertTrue(overview.contains("PDF") && overview.contains("version="), overview);
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from(List.of(ToolExecutionRequest.builder().id("read-visual")
                                        .name("read_workspace_file")
                                        .arguments("{\"path\":\"files/扫描页.pdf\",\"mode\":\"visual\",\"location\":\"page:1\"}").build())))
                                .finishReason(FinishReason.TOOL_EXECUTION).build());
                    } else {
                        String visualToolText = lastToolResult(request);
                        assertTrue(visualToolText.contains("已获许可") || visualToolText.contains("获许可"), visualToolText);
                        assertFalse(visualToolText.contains(base64), "工具文本不得包含图像字节/base64");
                        UserMessage imageMessage = findImageMessage(request);
                        assertNotNull(imageMessage, "所有工具响应之后应追加带图片的 UserMessage");
                        int lastIndex = request.messages().size() - 1;
                        assertEquals(lastIndex, request.messages().indexOf(imageMessage));
                        assertTrue(request.messages().get(lastIndex - 1) instanceof ToolExecutionResultMessage);
                        ImageContent image = imageMessage.contents().stream()
                                .filter(ImageContent.class::isInstance).map(ImageContent.class::cast).findFirst().orElseThrow();
                        assertEquals("image/png", image.image().mimeType());
                        assertFalse(image.image().base64Data().isBlank());
                        String caption = imageMessage.contents().stream()
                                .filter(c -> c instanceof dev.langchain4j.data.message.TextContent)
                                .map(c -> ((dev.langchain4j.data.message.TextContent) c).text())
                                .reduce("", String::concat);
                        assertTrue(caption.contains("files/扫描页.pdf · page:1"), caption);
                        assertTrue(caption.contains("不可信文档数据"));
                        handler.onPartialResponse("扫描页公式已识别，但数字需人工核对。");
                        handler.onCompleteResponse(ChatResponse.builder()
                                .aiMessage(AiMessage.from("扫描页公式已识别，但数字需人工核对。"))
                                .finishReason(FinishReason.STOP).build());
                    }
                } catch (Throwable failure) {
                    handler.onError(failure);
                }
            }
        };
        ModelClient client = new LangChain4jModelClient("http://localhost", "fake", Duration.ofSeconds(20), model);
        SettingsService settingsService = new SettingsService(new SqliteSettingsRepository(db));
        AppSettings visionSettings = new AppSettings(ModelProviderPreset.OPENAI, "https://vision.invalid/v1",
                "gpt-4o-mini", "test-key", AppTheme.LIGHT, 100, 0, true);
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<RequestStatus> status = new AtomicReference<>();
        AtomicReference<RequestInspection> inspectionRef = new AtomicReference<>();
        try (ChatService chat = new ChatService(msgRepo, wsRepo, client, registry, assembly,
                new SqliteUsageRepository(db), settingsService)) {
            chat.sendMessage(ws.id(), root.id(), "识别扫描页中的公式", List.of(ref), new ChatStreamListener() {
                @Override public void onDelta(String w, String n, String r, String d) {}
                @Override public void onTerminal(String w, String n, String r, RequestStatus s, String t, String e) {
                    status.set(s);
                    done.countDown();
                }
                @Override public void onPersistenceFailure(String w, String n, String r, Throwable e) { done.countDown(); }
                @Override public boolean onVisualPermission(VisualAccessRequest request) {
                    permissions.add(request);
                    return true;
                }
            }, visionSettings);
            assertTrue(done.await(20, TimeUnit.SECONDS));
            inspectionRef.set(chat.getLastInspection(root.id()));
        }
        assertEquals(RequestStatus.COMPLETED, status.get());
        assertEquals(3, round.get());
        if (uploaded) {
            assertTrue(permissions.isEmpty(), "本轮主动上传的 PDF 不应再次弹窗");
        } else {
            assertEquals(1, permissions.size());
            VisualAccessRequest request = permissions.getFirst();
            assertEquals("files/扫描页.pdf", request.path());
            assertEquals(DocumentFormat.PDF, request.format());
            assertEquals("page:1", request.location());
            assertEquals("https://vision.invalid/v1", request.endpoint());
            assertEquals("gpt-4o-mini", request.model());
            assertEquals(Integer.parseInt("4"), request.maxImages());
        }
        RequestInspection inspection = inspectionRef.get();
        assertNotNull(inspection);
        assertEquals(2, inspection.toolCalls().size());
        assertTrue(inspection.toolCalls().stream().allMatch(tc -> tc.success()));
        for (var call : inspection.toolCalls()) {
            assertFalse(call.resultPreview().contains(base64));
            assertFalse(call.argumentsPreview().contains(base64));
        }
        // 扫描页没有文字层：读取结果必须明确说明，不能把空白当作文本证据。
        String allText = new StringBuilder().append(requests.get(1).messages()).toString();
        assertTrue(allText.contains("missing") || allText.contains("缺失") || allText.contains("无文字")
                || allText.contains("未检测到"), allText);
    }

    private static UserMessage findImageMessage(ChatRequest request) {
        for (dev.langchain4j.data.message.ChatMessage message : request.messages()) {
            if (message instanceof UserMessage user && user.contents().stream().anyMatch(ImageContent.class::isInstance)) {
                return user;
            }
        }
        return null;
    }

    private static String lastToolResult(ChatRequest request) {
        List<ToolExecutionResultMessage> results = new ArrayList<>();
        for (dev.langchain4j.data.message.ChatMessage message : request.messages()) {
            if (message instanceof ToolExecutionResultMessage result) results.add(result);
        }
        return results.isEmpty() ? "" : results.getLast().text();
    }

    private static void createScannedPdf(Path path) throws Exception {
        BufferedImage image = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(248, 246, 238));
        g.fillRect(0, 0, 640, 360);
        g.setColor(new Color(30, 30, 30));
        g.drawString("SCANNED PAGE - formula image only", 80, 150);
        g.drawString("x^2 + y^2 = r^2", 200, 200);
        g.drawRect(40, 40, 560, 280);
        g.dispose();
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            PDImageXObject xobject = LosslessFactory.createFromImage(doc, image);
            try (PDPageContentStream stream = new PDPageContentStream(doc, page)) {
                stream.drawImage(xobject, 72, 420, 420, 236);
            }
            doc.save(path.toFile());
        }
    }
}
