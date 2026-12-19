package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatEvent;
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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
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
    private final UsageRepository usageRepository;
    private final SettingsService settingsService;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, Set<Runnable>> subscriptions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> persistenceErrors = new ConcurrentHashMap<>();
    private final Set<String> starting = ConcurrentHashMap.newKeySet();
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
        this(messageRepository, workspaceRepository, modelClient, toolExecutor, contextAssemblyService, null);
    }

    public ChatService(MessageRepository messageRepository, WorkspaceRepository workspaceRepository,
                       ModelClient modelClient, ToolExecutorPort toolExecutor,
                       ContextAssemblyService contextAssemblyService, UsageRepository usageRepository) {
        this(messageRepository, workspaceRepository, modelClient, toolExecutor, contextAssemblyService, usageRepository, null);
    }

    public ChatService(MessageRepository messageRepository, WorkspaceRepository workspaceRepository,
                       ModelClient modelClient, ToolExecutorPort toolExecutor, ContextAssemblyService contextAssemblyService,
                       UsageRepository usageRepository, SettingsService settingsService) {
        this.settingsService = settingsService;
        this.usageRepository = usageRepository;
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

    public com.sprig.domain.UsageSnapshot usage(String workspace, String node) {
        return usageRepository == null ? null : usageRepository.load(workspace, node);
    }

    public Runnable subscribeUsage(String workspace, Runnable listener) {
        return subscribe("usage:" + workspace, listener);
    }

    public Runnable subscribe(String nodeId, Runnable listener) {
        subscriptions.compute(nodeId, (id, current) -> {
            Set<Runnable> callbacks = current == null ? new CopyOnWriteArraySet<>() : current;
            callbacks.add(listener);
            return callbacks;
        });
        return () -> subscriptions.computeIfPresent(nodeId, (id, current) -> {
            current.remove(listener);
            return current.isEmpty() ? null : current;
        });
    }

    private void changed(String nodeId) {
        for (Runnable callback : subscriptions.getOrDefault(nodeId, Set.of())) {
            try {
                callback.run();
            } catch (RuntimeException ex) {
                log.warn("话题视图更新失败 nodeId={}", nodeId, ex);
            }
        }
    }

    public String liveText(String nodeId) {
        ActiveRequest active = activeByNode.get(nodeId);
        return active == null ? "" : active.currentText();
    }

    public String persistenceError(String nodeId) {
        return persistenceErrors.get(nodeId);
    }

    public List<ChatEvent> events(String nodeId) {
        return messageRepository.events(nodeId);
    }

    public void rejectSuggestion(String id) {
        changed(messageRepository.rejectSuggestion(id));
    }

    public List<ChatMessage> loadMessages(String nodeId) {
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        return messageRepository.findByNodeId(nodeId);
    }

    public boolean isNodeBusy(String nodeId) {
        return activeByNode.containsKey(nodeId);
    }

    public List<String> fileSources(String nodeId) {
        return messageRepository.fileSources(nodeId);
    }

    public RequestInspection getLastInspection(String nodeId) {
        return nodeId == null ? null : lastInspectionByNode.get(nodeId);
    }

    public String sendMessage(String workspaceId, String nodeId, String rawContent, ChatStreamListener listener) {
        return sendMessage(workspaceId, nodeId, rawContent, List.of(), listener);
    }

    public String sendMessage(String workspaceId, String nodeId, String rawContent, List<ContextReference> references) {
        return sendMessage(workspaceId, nodeId, rawContent, references, ChatStreamListener.NONE);
    }

    public String sendMessage(String workspaceId, String nodeId, String rawContent,
                              List<ContextReference> references, ChatStreamListener listener) {
        return sendMessage(workspaceId, nodeId, rawContent, references, listener, snapshot(workspaceId));
    }

    public String sendMessage(String workspaceId, String nodeId, String rawContent,
                              List<ContextReference> references, ChatStreamListener listener, AppSettings settings) {
        reserveNode(nodeId);
        try {
            return createTurn(workspaceId, nodeId, rawContent, references, listener, settings);
        } finally {
            starting.remove(nodeId);
        }
    }

    private AppSettings snapshot(String workspaceId) {
        return settingsService == null ? null : settingsService.effective(workspaceId);
    }

    private void reserveNode(String nodeId) {
        if (!starting.add(nodeId)) {
            throw new SprigException("当前话题正在提交请求");
        }
    }

    private String createTurn(
            String workspaceId,
            String nodeId,
            String rawContent,
            List<ContextReference> temporaryReferences,
            ChatStreamListener listener, AppSettings settings) {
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

        List<String> files = temporaryReferences == null ? List.of() : temporaryReferences.stream()
                .filter(ref -> ref.targetType() == com.sprig.domain.ReferenceTargetType.FILE)
                .map(ContextReference::targetRef).distinct().toList();
        messageRepository.createPendingTurn(userMsg, assistantPlaceholder, requestRecord, files);
        workspaceRepository.touchUpdatedAt(workspaceId);

        List<ChatMessage> history = messageRepository.findByNodeId(nodeId).stream()
                .filter(m -> !m.id().equals(assistantMsgId))
                .toList();

        launchModelExecution(workspaceId, nodeId, requestId, assistantMsgId, history, temporaryReferences, listener, settings);
        return requestId;
    }

    public String retryRequest(String workspaceId, String nodeId, String requestId) {
        return retryRequest(workspaceId, nodeId, requestId, ChatStreamListener.NONE);
    }

    public String retryRequest(String workspaceId, String nodeId, String requestId, ChatStreamListener listener) {
        return retryRequest(workspaceId, nodeId, requestId, listener, snapshot(workspaceId));
    }

    public String retryRequest(String workspaceId, String nodeId, String requestId, ChatStreamListener listener, AppSettings settings) {
        reserveNode(nodeId);
        try {
            return retryTurn(workspaceId, nodeId, requestId, listener, settings);
        } finally {
            starting.remove(nodeId);
        }
    }

    private String retryTurn(String workspaceId, String nodeId, String requestId, ChatStreamListener listener, AppSettings settings) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(listener, "listener must not be null");

        if (activeByNode.containsKey(nodeId)) {
            throw new SprigException("当前话题正在等待模型回复，无法同时重试");
        }
        ChatRequestRecord record = messageRepository.findRequestById(requestId)
                .orElseThrow(() -> new SprigException("找不到待重试的请求记录: " + requestId));
        if (!record.nodeId().equals(nodeId) || !record.workspaceId().equals(workspaceId)) {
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
        launchModelExecution(workspaceId, nodeId, requestId, record.assistantMessageId(), history, List.of(), listener, settings);
        return requestId;
    }

    public void cancelRequest(String nodeId) {
        ActiveRequest active = activeByNode.get(nodeId);
        if (active == null) {
            return;
        }
        if (active.finished.compareAndSet(false, true)) {
            active.cancelled.set(true);
            ModelClient.ModelExecution execution = active.executionRef.get();
            if (execution != null) {
                execution.cancel();
            }
            String partial = active.currentText();
            try {
                messageRepository.updateRequestAndAssistant(
                        active.requestId,
                        active.assistantMessageId,
                        partial,
                        RequestStatus.CANCELLED,
                        "用户已取消");
                activeByNode.remove(nodeId, active);
                active.listener.onTerminal(
                        active.workspaceId,
                        active.nodeId,
                        active.requestId,
                        RequestStatus.CANCELLED,
                        partial,
                        "用户已取消");
            } catch (RuntimeException ex) {
                log.error("取消请求后更新数据库失败 requestId={}", active.requestId, ex);
                persistenceFailed(active, ex);
            } finally {
                changed(nodeId);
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
            ChatStreamListener listener, AppSettings settings) {
        List<ContextReference> refs = temporaryReferences == null ? List.of() : List.copyOf(temporaryReferences);
        ActiveRequest active = new ActiveRequest(workspaceId, nodeId, requestId, assistantMessageId, listener);
        if (activeByNode.putIfAbsent(nodeId, active) != null) {
            throw new SprigException("当前话题已有在途请求");
        }

        persistenceErrors.remove(nodeId);
        changed(nodeId);
        executor.submit(() -> {
            try {
                if (active.finished.get()) return;
                var assembled = contextAssemblyService == null ? null
                        : contextAssemblyService.assemble(workspaceId, nodeId, history, refs);
                active.assembled = assembled;
                if (active.finished.get()) return;
                ModelClient.ChatTurnRequest turnRequest = new ModelClient.ChatTurnRequest(
                        workspaceId, nodeId, assembled == null ? null : assembled.systemPrompt(),
                        assembled == null ? history : assembled.recentHistory(), toolExecutor,
                        assembled == null ? 0 : assembled.sources().stream()
                                .filter(source -> !source.sourceKey().startsWith("history:"))
                                .mapToInt(com.sprig.domain.ContextSourceReport::charsUsed).sum(), settings);
                ModelClient.ModelExecution execution = modelClient.streamChat(
                        turnRequest,
                        delta -> handleDelta(active, delta),
                        toolListener(active),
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

    private ModelClient.ToolListener toolListener(ActiveRequest active) {
        return new ModelClient.ToolListener() {
            // 手动重试复用消息请求 ID，每次执行仍需独立计量。
            private final String attempt = active.requestId + "/" + UUID.randomUUID();
            private int sequence;

            @Override
            public void usage(com.sprig.domain.CallUsage call) {
                if (usageRepository == null) return;
                try {
                    usageRepository.save(active.workspaceId, active.nodeId, attempt, call);
                    changed("usage:" + active.workspaceId);
                } catch (RuntimeException error) {
                    log.warn("保存调用用量失败 requestId={}", active.requestId, error);
                }
            }

            @Override
            public void started(String name, String precedingText) {
                synchronized (active) {
                    if (active.finished.get()) return;
                    active.buffer.setLength(0);
                    active.buffer.append(precedingText);
                    sequence = messageRepository.startTool(active.assistantMessageId, precedingText, name);
                }
                active.listener.onToolStarted(active.workspaceId, active.nodeId, active.requestId, name);
                changed(active.nodeId);
            }

            @Override
            public void accept(ToolCallSummary summary) {
                synchronized (active) {
                    if (active.finished.get()) return;
                    if (sequence == 0) {
                        sequence = messageRepository.startTool(active.assistantMessageId,
                                active.currentText(), summary.toolName());
                    }
                    messageRepository.finishTool(sequence, summary);
                    sequence = 0;
                }
                active.listener.onToolCall(active.workspaceId, active.nodeId, active.requestId, summary);
                changed(active.nodeId);
            }

            @Override
            public void suggested(BranchSuggestion suggestion) {
                synchronized (active) {
                    if (active.finished.get()) return;
                    messageRepository.addSuggestion(active.assistantMessageId, active.buffer.length(), suggestion);
                }
                active.listener.onSuggestion(active.workspaceId, active.nodeId, active.requestId, suggestion);
                changed(active.nodeId);
            }
        };
    }

    private void handleDelta(ActiveRequest active, String delta) {
        if (delta == null || delta.isEmpty() || !active.append(delta)) {
            return;
        }
        active.listener.onDelta(active.workspaceId, active.nodeId, active.requestId, delta);
        changed(active.nodeId);
    }

    private void handleTerminal(ActiveRequest active, ModelClient.ModelTerminal terminal) {
        if (active.cancelled.get() || !active.finished.compareAndSet(false, true)) {
            return;
        }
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
            activeByNode.remove(active.nodeId, active);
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
            persistenceFailed(active, ex);
        } finally {
            changed(active.nodeId);
        }
    }

    private void persistenceFailed(ActiveRequest active, RuntimeException error) {
        persistenceErrors.put(active.nodeId, "保存失败：" + error.getMessage());
        activeByNode.remove(active.nodeId, active);
        active.listener.onPersistenceFailure(active.workspaceId, active.nodeId, active.requestId, error);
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
        subscriptions.clear();
        // 退出时停止模型线程，保留未完成请求供下一次启动统一收敛为 INTERRUPTED。
        activeByNode.values().forEach(active -> {
            if (!active.finished.compareAndSet(false, true)) return;
            active.cancelled.set(true);
            var execution = active.executionRef.get();
            if (execution != null) execution.cancel();
        });
        activeByNode.clear();
        executor.shutdownNow();
    }

    private static final class ActiveRequest {
        final String workspaceId;
        final String nodeId;
        final String requestId;
        final String assistantMessageId;
        volatile ContextAssemblyService.AssembledContext assembled;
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
                ChatStreamListener listener) {
            this.workspaceId = workspaceId;
            this.nodeId = nodeId;
            this.requestId = requestId;
            this.assistantMessageId = assistantMessageId;
            this.listener = listener;
        }

        synchronized boolean append(String delta) {
            if (finished.get()) return false;
            buffer.append(delta);
            return true;
        }

        synchronized String currentText() {
            return buffer.toString();
        }
    }
}
