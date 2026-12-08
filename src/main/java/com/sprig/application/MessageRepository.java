package com.sprig.application;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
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

    void prepareRetryTurn(String requestId, String assistantMessageId, RequestStatus status);

    void updateRequestAndAssistant(
            String requestId,
            String assistantMessageId,
            String content,
            RequestStatus status,
            String errorMessage
    );

    int recoverInterruptedRequests();

    void copyMessagesBefore(String sourceNodeId, String targetNodeId, String stopBeforeMessageId);
}
