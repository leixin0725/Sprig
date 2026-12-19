package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.document.DocumentVisualPayload;
import dev.langchain4j.agent.tool.ToolSpecification;

import java.util.List;

/**
 * Agent 工具定义与执行端口。视觉工具在许可后返回的图片只作为独立附件交给模型循环，
 * 结果文本保持简短，不内嵌图片字节。
 */
public interface ToolExecutorPort {

    List<ToolSpecification> toolSpecifications();

    ToolExecutionOutcome execute(
            String workspaceId,
            String nodeId,
            String toolName,
            String argumentsJson,
            List<BranchSuggestion> suggestionsOut
    );

    default ToolExecutionOutcome execute(
            String workspaceId,
            String nodeId,
            String toolName,
            String argumentsJson,
            List<BranchSuggestion> suggestionsOut,
            VisualAccessBroker visualAccess) {
        return execute(workspaceId, nodeId, toolName, argumentsJson, suggestionsOut);
    }

    record ToolExecutionOutcome(boolean success, String resultText, List<DocumentVisualPayload> visualPayloads) {
        public ToolExecutionOutcome(boolean success, String resultText) {
            this(success, resultText, List.of());
        }

        public ToolExecutionOutcome {
            visualPayloads = visualPayloads == null ? List.of() : List.copyOf(visualPayloads);
        }
    }
}
