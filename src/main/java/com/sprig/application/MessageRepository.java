package com.sprig.application;

import com.sprig.domain.ChatEvent;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ToolCallSummary;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageFileSource;
import com.sprig.domain.RequestStatus;

import java.util.List;
import java.util.Optional;

/**
 * 对话消息与请求状态持久化仓储端口。
 */
public interface MessageRepository {

    List<ChatMessage> findByNodeId(String nodeId);

    Optional<ChatMessage> findMessageById(String messageId);

    Optional<ChatRequestRecord> findRequestById(String requestId);

    void createPendingTurn(ChatMessage userMessage, ChatMessage assistantPlaceholder, ChatRequestRecord requestRecord);

    default void createPendingTurn(ChatMessage user, ChatMessage assistant, ChatRequestRecord request,
                                   List<String> files) {
        createPendingTurn(user, assistant, request);
    }

    default List<String> fileSources(String nodeId) { return List.of(); }

    /** 带定位、摘录与版本快照的用户消息文件来源；默认实现仅保留路径。 */
    default List<MessageFileSource> fileSourceDetails(String nodeId) {
        return fileSources(nodeId).stream()
                .map(path -> new MessageFileSource("", path, "", "", "", 0L, 0L))
                .toList();
    }

    /** 发送时同时记录文件来源快照；默认实现退化为仅记录路径。 */
    default void createPendingTurnWithSources(ChatMessage user, ChatMessage assistant,
                                              ChatRequestRecord request, List<ContextReference> references) {
        List<String> paths = references == null ? List.of() : references.stream()
                .filter(ref -> ref.targetType() == com.sprig.domain.ReferenceTargetType.FILE)
                .map(ContextReference::targetRef).distinct().toList();
        createPendingTurn(user, assistant, request, paths);
    }

    void prepareRetryTurn(String requestId, String assistantMessageId, RequestStatus status);

    void updateRequestAndAssistant(
            String requestId,
            String assistantMessageId,
            String content,
            RequestStatus status,
            String errorMessage
    );

    default List<ChatEvent> events(String nodeId) {
        return List.of();
    }

    default int startTool(String messageId, String precedingText, String toolName) {
        throw new UnsupportedOperationException("仓储未支持工具记录");
    }

    default void finishTool(int sequence, ToolCallSummary summary) {
        throw new UnsupportedOperationException("仓储未支持工具记录");
    }

    default void addSuggestion(String messageId, int offset, BranchSuggestion suggestion) {
        throw new UnsupportedOperationException("仓储未支持分支提议");
    }

    default String rejectSuggestion(String id) {
        throw new UnsupportedOperationException("仓储未支持分支提议");
    }

    int recoverInterruptedRequests();

    void copyMessagesBefore(String sourceNodeId, String targetNodeId, String stopBeforeMessageId);
}
