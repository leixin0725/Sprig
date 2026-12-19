package com.sprig.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.DocumentService;
import com.sprig.application.MessageRepository;
import com.sprig.application.NodeRepository;
import com.sprig.application.ToolExecutorPort;
import com.sprig.application.VisualAccessBroker;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.domain.BranchSuggestion;
import dev.langchain4j.agent.tool.ToolSpecification;

import java.util.List;
import java.util.Objects;

/**
 * 工作区 Agent 工具注册表：负责兼容构造、统一异常/长度收口与按工具名分发。
 *
 * <p>8 个工具的具体协议分布在同包处理器中：
 * {@link WorkspaceFileToolHandler}（列出/写入/删除文本）、{@link DocumentReadToolHandler}（读取/续读/视觉）、
 * {@link WorkspaceSearchToolHandler}（全局与定向检索）、{@link DocumentMutationToolHandler}（受限变更）、
 * {@link NodeToolHandler}（节点对话与分支建议）；SDK schema 由 {@link ToolSpecifications} 声明。
 * 常用文件统一经 {@link DocumentService} 契约访问，不直接依赖具体适配器。文档内容、批注与嵌入对象文字
 * 一律是不可信数据：本类只负责传递参数与格式化结果，不解释、不执行文档内指令、宏或脚本。</p>
 */
public final class AgentToolRegistry implements ToolExecutorPort {

    public static final int MAX_TOOL_RESULT_CHARS = ToolArguments.MAX_RESULT_CHARS;

    private final WorkspaceFileToolHandler fileHandler;
    private final DocumentReadToolHandler readHandler;
    private final WorkspaceSearchToolHandler searchHandler;
    private final NodeToolHandler nodeHandler;
    private final DocumentMutationToolHandler mutationHandler;
    private final List<ToolSpecification> specifications;

    public AgentToolRegistry(
            WorkspaceFileService fileService,
            WorkspaceSearchService searchService,
            NodeRepository nodeRepository,
            MessageRepository messageRepository) {
        this(fileService, searchService, nodeRepository, messageRepository,
                searchService.documentService().orElse(null));
    }

    public AgentToolRegistry(
            WorkspaceFileService fileService,
            WorkspaceSearchService searchService,
            NodeRepository nodeRepository,
            MessageRepository messageRepository,
            DocumentService documentService) {
        Objects.requireNonNull(fileService);
        WorkspaceSearchService search = Objects.requireNonNull(searchService);
        NodeRepository nodes = Objects.requireNonNull(nodeRepository);
        MessageRepository messages = Objects.requireNonNull(messageRepository);
        this.fileHandler = new WorkspaceFileToolHandler(fileService);
        this.readHandler = new DocumentReadToolHandler(fileService, documentService);
        this.searchHandler = new WorkspaceSearchToolHandler(search);
        this.nodeHandler = new NodeToolHandler(nodes, messages);
        this.mutationHandler = new DocumentMutationToolHandler(documentService);
        this.specifications = ToolSpecifications.build();
    }

    @Override
    public List<ToolSpecification> toolSpecifications() {
        return specifications;
    }

    @Override
    public ToolExecutionOutcome execute(
            String workspaceId,
            String nodeId,
            String toolName,
            String argumentsJson,
            List<BranchSuggestion> suggestionsOut) {
        return execute(workspaceId, nodeId, toolName, argumentsJson, suggestionsOut, VisualAccessBroker.DENY);
    }

    @Override
    public ToolExecutionOutcome execute(
            String workspaceId,
            String nodeId,
            String toolName,
            String argumentsJson,
            List<BranchSuggestion> suggestionsOut,
            VisualAccessBroker visualAccess) {
        ToolExecutionOutcome outcome;
        try {
            if (toolName == null || toolName.isBlank()) {
                throw new IllegalArgumentException("缺少工具名");
            }
            JsonNode args = ToolArguments.parse(argumentsJson);
            outcome = dispatch(workspaceId, nodeId, toolName, args, suggestionsOut,
                    visualAccess == null ? VisualAccessBroker.DENY : visualAccess);
        } catch (Exception ex) {
            String message = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName() : ex.getMessage();
            outcome = new ToolExecutionOutcome(false, "工具执行失败 (" + toolName + "): " + message);
        }
        // 所有工具结果最终都不超过 6000 字符；文档/检索结果在各自处理器中已按续读语义控制在预算内。
        return new ToolExecutionOutcome(outcome.success(), ToolArguments.truncate(outcome.resultText()),
                outcome.visualPayloads());
    }

    private ToolExecutionOutcome dispatch(
            String workspaceId,
            String nodeId,
            String toolName,
            JsonNode args,
            List<BranchSuggestion> suggestionsOut,
            VisualAccessBroker visualAccess) {
        return switch (toolName) {
            case "list_workspace_files" -> ok(fileHandler.listFiles(workspaceId, args));
            case "read_workspace_file" -> readHandler.read(workspaceId, nodeId, args, visualAccess);
            case "write_workspace_file" -> ok(fileHandler.writeFile(workspaceId, args));
            case "delete_workspace_file" -> ok(fileHandler.deleteFile(workspaceId, args));
            case "search_workspace" -> ok(searchHandler.search(workspaceId, args));
            case "read_node_messages" -> ok(nodeHandler.readMessages(workspaceId, args));
            case "propose_branch" -> ok(nodeHandler.proposeBranch(workspaceId, nodeId, args, suggestionsOut));
            case "mutate_workspace_document" -> ok(mutationHandler.mutate(workspaceId, args));
            default -> throw new IllegalArgumentException("未知工具: " + toolName);
        };
    }

    private static ToolExecutionOutcome ok(String text) {
        return new ToolExecutionOutcome(true, text);
    }
}
