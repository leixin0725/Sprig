package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;

import java.util.List;

/**
 * 对话流式事件监听端口，所有回调均显式携带工作区、节点与请求标识。
 */
public interface ChatStreamListener {

    void onDelta(String workspaceId, String nodeId, String requestId, String delta);

    default void onToolCall(String workspaceId, String nodeId, String requestId, ToolCallSummary summary) {
    }

    void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage);

    default void onTerminalDetails(
            String workspaceId,
            String nodeId,
            String requestId,
            RequestStatus status,
            String finalText,
            String errorMessage,
            List<ToolCallSummary> toolCalls,
            List<BranchSuggestion> branchSuggestions,
            ModelClient.ModelCallMetrics metrics) {
        onTerminal(workspaceId, nodeId, requestId, status, finalText, errorMessage);
    }

    void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error);
}
