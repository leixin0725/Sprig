package com.sprig.application;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestInspection;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 基础 Chat 用例协调器：先落库后调用模型，按 (workspaceId, nodeId, requestId) 隔离并发与回写终态。
 */
public final class ChatService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final MessageRepository messageRepository;
    private final WorkspaceRepository workspaceRepository;
    private final ModelClient modelClient;
    private final ToolExecutorPort toolExecutor;
    private final ContextAssemblyService contextAssemblyService;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, ActiveRequest> activeByNode = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, RequestInspection> lastInspectionByNode = new ConcurrentHashMap<>();

    public ChatService(
            MessageRepository messageRepository,
            WorkspaceRepository workspaceRepository,
            ModelClient modelClient) {
        this(messageRepository, workspaceRepository, modelClient, null, null);
    }

    public ChatService(
            MessageRepository messageRepository,
            WorkspaceRepository workspaceRepository,
            ModelClient modelClient,
            ToolExecutorPort toolExecutor) {
        this(messageRepository, workspaceRepository, modelClient, toolExecutor, null);
    }

    public ChatService(
            MessageRepository messageRepository,
            WorkspaceRepository workspaceRepository,
            ModelClient modelClient,
            ToolExecutorPort toolExecutor,
            ContextAssemblyService contextAssemblyService) {
        this.messageRepository = Objects.requireNonNull(messageRepository, "messageRepository must not be null");
        this.workspaceRepository = Objects.requireNonNull(workspaceRepository, "workspaceRepository must not be null");
        this.modelClient = Objects.requireNonNull(modelClient, "modelClient must not be null");
        this.toolExecutor = toolExecutor;
        this.contextAssemblyService = contextAssemblyService;
        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "sprig-chat-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public List<ChatMessage> loadMessages(String nodeId) {
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        return messageRepository.findByNodeId(nodeId);
    }

    public boolean isNodeBusy(String nodeId) {
        return activeByNode.containsKey(nodeId);
    }

    public RequestInspection getLastInspection(String nodeId) {
        return nodeId == null ? null : lastInspectionByNode.get(nodeId);
    }

    public String sendMessage(String workspaceId, String nodeId, String rawContent, ChatStreamListener listener) {
        return sendMessage(workspaceId, nodeId, rawContent, List.of(), listener);
    }

    public String sendMessage(
            String workspaceId,
            String nodeId,
            String rawContent,
            List<ContextReference> temporaryReferences,
            ChatStreamListener listener) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(listener, "listener must not be null");
        if (rawContent == null || rawContent.isBlank()) {
            throw new SprigException("发送内容不能为空");
        }
        if (activeByNode.containsKey(nodeId)) {
            throw new SprigException("当前话题正在等待模型回复，请先完成或取消当前请求");
        }

        String requestId = "req-" + UUID.randomUUID();
        String userMsgId = "msg-" + UUID.randomUUID();
        String assistantMsgId = "msg-" + UUID.randomUUID();
        Instant now = Instant.now();

        ChatMessage userMsg = new ChatMessage(
                userMsgId, nodeId, requestId, MessageRole.USER, rawContent, RequestStatus.COMPLETED, null, now);
        ChatMessage assistantPlaceholder = new ChatMessage(
                assistantMsgId, nodeId, requestId, MessageRole.ASSISTANT, "", RequestStatus.PENDING, null, now.plusMillis(1));
        ChatRequestRecord requestRecord = new ChatRequestRecord(
                requestId, workspaceId, nodeId, userMsgId, assistantMsgId, RequestStatus.PENDING, null, now, now);

        messageRepository.createPendingTurn(userMsg, assistantPlaceholder, requestRecord);
        workspaceRepository.touchUpdatedAt(workspaceId);

        List<ChatMessage> history = messageRepository.findByNodeId(nodeId).stream()
                .filter(m -> !m.id().equals(assistantMsgId))
                .toList();

        launchModelExecution(workspaceId, nodeId, requestId, assistantMsgId, history, temporaryReferences, listener);
        return requestId;
    }

    public String retryRequest(String workspaceId, String nodeId, String requestId, ChatStreamListener listener) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(listener, "listener must not be null");

        if (activeByNode.containsKey(nodeId)) {
            throw new SprigException("当前话题正在等待模型回复，无法同时重试");
        }
        ChatRequestRecord record = messageRepository.findRequestById(requestId)
                .orElseThrow(() -> new SprigException("找不到待重试的请求记录: " + requestId));
        if (!record.nodeId().equals(nodeId)) {
            throw new SprigException("请求不属于当前话题节点");
        }
        if (!record.status().isRetryable()) {
            throw new SprigException("当前状态不支持重试: " + record.status());
        }

        messageRepository.prepareRetryTurn(requestId, record.assistantMessageId(), RequestStatus.PENDING);

        List<ChatMessage> all = messageRepository.findByNodeId(nodeId);
        int userIdx = -1;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).id().equals(record.userMessageId())) {
                userIdx = i;
                break;
            }
        }
        if (userIdx < 0) {
            throw new SprigException("找不到原用户输入消息，无法重试");
        }
        List<ChatMessage> history = all.subList(0, userIdx + 1);
        launchModelExecution(workspaceId, nodeId, requestId, record.assistantMessageId(), history, List.of(), listener);
        return requestId;
    }

    public void cancelRequest(String nodeId) {
        ActiveRequest active = activeByNode.get(nodeId);
        if (active == null) {
            return;
        }
        if (active.cancelled.compareAndSet(false, true)) {
            ModelClient.ModelExecution execution = active.executionRef.get();
            if (execution != null) {
                execution.cancel();
            }
            activeByNode.remove(nodeId, active);
            String partial = active.currentText();
            try {
                messageRepository.updateRequestAndAssistant(
                        active.requestId,
                        active.assistantMessageId,
                        partial,
                        RequestStatus.CANCELLED,
                        "用户已取消");
                active.listener.onTerminal(
                        active.workspaceId,
                        active.nodeId,
                        active.requestId,
                        RequestStatus.CANCELLED,
                        partial,
                        "用户已取消");
            } catch (RuntimeException ex) {
                log.error("取消请求后更新数据库失败 requestId={}", active.requestId, ex);
                active.listener.onPersistenceFailure(active.workspaceId, active.nodeId, active.requestId, ex);
            }
        }
    }

    private void launchModelExecution(
            String workspaceId,
            String nodeId,
            String requestId,
            String assistantMessageId,
            List<ChatMessage> history,
            List<ContextReference> temporaryReferences,
            ChatStreamListener listener) {
        ContextAssemblyService.AssembledContext assembled = contextAssemblyService != null
                ? contextAssemblyService.assemble(workspaceId, nodeId, history, temporaryReferences)
                : null;
        String systemPrompt = assembled != null ? assembled.systemPrompt() : null;
        List<ChatMessage> effectiveHistory = assembled != null ? assembled.recentHistory() : history;

        ActiveRequest active = new ActiveRequest(
                workspaceId, nodeId, requestId, assistantMessageId, assembled, listener);
        if (activeByNode.putIfAbsent(nodeId, active) != null) {
            throw new SprigException("当前话题已有在途请求");
        }

        executor.submit(() -> {
            try {
                ModelClient.ChatTurnRequest turnRequest = new ModelClient.ChatTurnRequest(
                        workspaceId, nodeId, systemPrompt, effectiveHistory, toolExecutor);
                ModelClient.ModelExecution execution = modelClient.streamChat(
                        turnRequest,
                        delta -> handleDelta(active, delta),
                        summary -> handleToolCall(active, summary),
                        terminal -> handleTerminal(active, terminal));
                active.executionRef.set(execution);
                if (active.cancelled.get() && execution != null) {
                    execution.cancel();
                }
            } catch (RuntimeException ex) {
                handleTerminal(active, new ModelClient.ModelTerminal(
                        RequestStatus.FAILED,
                        active.currentText(),
                        ex.getMessage()));
            }
        });
    }

    private void handleToolCall(ActiveRequest active, ToolCallSummary summary) {
        if (active.cancelled.get() || active.finished.get() || summary == null) {
            return;
        }
        active.listener.onToolCall(active.workspaceId, active.nodeId, active.requestId, summary);
    }

    private void handleDelta(ActiveRequest active, String delta) {
        if (active.cancelled.get() || active.finished.get() || delta == null || delta.isEmpty()) {
            return;
        }
        active.append(delta);
        active.listener.onDelta(active.workspaceId, active.nodeId, active.requestId, delta);
    }

    private void handleTerminal(ActiveRequest active, ModelClient.ModelTerminal terminal) {
        if (active.cancelled.get() || !active.finished.compareAndSet(false, true)) {
            return;
        }
        activeByNode.remove(active.nodeId, active);
        String finalText = terminal.finalText() != null && !terminal.finalText().isEmpty()
                ? terminal.finalText()
                : active.currentText();
        try {
            messageRepository.updateRequestAndAssistant(
                    active.requestId,
                    active.assistantMessageId,
                    finalText,
                    terminal.status(),
                    terminal.errorMessage());
            recordInspection(active, terminal);
            active.listener.onTerminalDetails(
                    active.workspaceId,
                    active.nodeId,
                    active.requestId,
                    terminal.status(),
                    finalText,
                    terminal.errorMessage(),
                    terminal.toolCalls(),
                    terminal.branchSuggestions(),
                    terminal.metrics());
        } catch (RuntimeException ex) {
            log.error("回写模型终态到数据库失败 requestId={}, nodeId={}", active.requestId, active.nodeId, ex);
            active.listener.onPersistenceFailure(active.workspaceId, active.nodeId, active.requestId, ex);
        }
    }

    private void recordInspection(ActiveRequest active, ModelClient.ModelTerminal terminal) {
        var assembled = active.assembled;
        var metrics = terminal.metrics() != null ? terminal.metrics() : ModelClient.ModelCallMetrics.EMPTY;
        lastInspectionByNode.put(active.nodeId, new RequestInspection(
                active.requestId,
                active.nodeId,
                assembled != null ? assembled.totalChars() : 0,
                assembled != null ? assembled.budgetChars() : ContextAssemblyService.TOTAL_CONTEXT_CHAR_BUDGET,
                assembled != null ? assembled.sources() : List.of(),
                terminal.toolCalls() != null ? terminal.toolCalls() : List.of(),
                metrics.modelCalls(),
                metrics.inputTokens(),
                metrics.outputTokens(),
                metrics.latencyMs()));
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    private static final class ActiveRequest {
        final String workspaceId;
        final String nodeId;
        final String requestId;
        final String assistantMessageId;
        final ContextAssemblyService.AssembledContext assembled;
        final ChatStreamListener listener;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicReference<ModelClient.ModelExecution> executionRef = new AtomicReference<>();
        private final StringBuilder buffer = new StringBuilder();

        ActiveRequest(
                String workspaceId,
                String nodeId,
                String requestId,
                String assistantMessageId,
                ContextAssemblyService.AssembledContext assembled,
                ChatStreamListener listener) {
            this.workspaceId = workspaceId;
            this.nodeId = nodeId;
            this.requestId = requestId;
            this.assistantMessageId = assistantMessageId;
            this.assembled = assembled;
            this.listener = listener;
        }

        synchronized void append(String delta) {
            buffer.append(delta);
        }

        synchronized String currentText() {
            return buffer.toString();
        }
    }
}
