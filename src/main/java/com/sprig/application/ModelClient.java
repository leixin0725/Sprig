package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;

import java.util.List;
import java.util.function.Consumer;

/**
 * 模型流式调用端口，支持工具循环与用量指标回传。
 */
public interface ModelClient {

    interface ModelExecution {
        void cancel();
    }

    record ModelCallMetrics(
            int modelCalls,
            int inputTokens,
            int outputTokens,
            long latencyMs
    ) {
        public static final ModelCallMetrics EMPTY = new ModelCallMetrics(0, 0, 0, 0L);
    }

    record ModelTerminal(
            RequestStatus status,
            String finalText,
            String errorMessage,
            List<ToolCallSummary> toolCalls,
            List<BranchSuggestion> branchSuggestions,
            ModelCallMetrics metrics
    ) {
        public ModelTerminal(RequestStatus status, String finalText, String errorMessage) {
            this(status, finalText, errorMessage, List.of(), List.of(), ModelCallMetrics.EMPTY);
        }
    }

    record ChatTurnRequest(
            String workspaceId,
            String nodeId,
            String systemPrompt,
            List<ChatMessage> history,
            ToolExecutorPort toolExecutor,
            int referenceChars,
            AppSettings settings,
            VisualAccessBroker visualAccess
    ) {
        public ChatTurnRequest(String workspaceId, String nodeId, String systemPrompt,
                               List<ChatMessage> history, ToolExecutorPort toolExecutor) {
            this(workspaceId, nodeId, systemPrompt, history, toolExecutor, 0, null, VisualAccessBroker.DENY);
        }

        public ChatTurnRequest(String workspaceId, String nodeId, String systemPrompt,
                               List<ChatMessage> history, ToolExecutorPort toolExecutor,
                               int referenceChars, AppSettings settings) {
            this(workspaceId, nodeId, systemPrompt, history, toolExecutor, referenceChars, settings, VisualAccessBroker.DENY);
        }
    }

    @FunctionalInterface
    interface ToolListener extends Consumer<ToolCallSummary> {
        default void usage(com.sprig.domain.CallUsage call) {
        }

        default void started(String toolName, String precedingText) {
        }

        default void suggested(BranchSuggestion suggestion) {
        }
    }

    ModelExecution streamChat(
            ChatTurnRequest turnRequest,
            Consumer<String> onDelta,
            ToolListener onToolCall,
            Consumer<ModelTerminal> onTerminal
    );
}
