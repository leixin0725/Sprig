package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ToolCallSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * 将模型工具回调落到消息事件/用量仓储并刷新所属节点；工具事件按请求隔离，
 * 手动重试复用消息请求 ID 时每次执行仍以独立 attempt 计量。
 */
final class ChatToolEventListener {

    private static final Logger log = LoggerFactory.getLogger(ChatToolEventListener.class);

    private final MessageRepository messageRepository;
    private final UsageRepository usageRepository;
    private final Consumer<String> changed;

    ChatToolEventListener(MessageRepository messageRepository, UsageRepository usageRepository,
                          Consumer<String> changed) {
        this.messageRepository = messageRepository;
        this.usageRepository = usageRepository;
        this.changed = changed;
    }

    ModelClient.ToolListener listener(ChatActiveRequest active) {
        return new ModelClient.ToolListener() {
            private final String attempt = active.requestId + "/" + UUID.randomUUID();
            private int sequence;

            @Override
            public void usage(com.sprig.domain.CallUsage call) {
                if (usageRepository == null) return;
                try {
                    usageRepository.save(active.workspaceId, active.nodeId, attempt, call);
                    changed.accept("usage:" + active.workspaceId);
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
                changed.accept(active.nodeId);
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
                changed.accept(active.nodeId);
            }

            @Override
            public void suggested(BranchSuggestion suggestion) {
                synchronized (active) {
                    if (active.finished.get()) return;
                    messageRepository.addSuggestion(active.assistantMessageId, active.buffer.length(), suggestion);
                }
                active.listener.onSuggestion(active.workspaceId, active.nodeId, active.requestId, suggestion);
                changed.accept(active.nodeId);
            }
        };
    }
}
