package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import dev.langchain4j.agent.tool.ToolSpecification;

import java.util.List;

/**
 * Agent 工具定义与执行端口。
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

    record ToolExecutionOutcome(boolean success, String resultText) {
    }
}
