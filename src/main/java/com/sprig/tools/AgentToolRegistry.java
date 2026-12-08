package com.sprig.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.application.MessageRepository;
import com.sprig.application.NodeRepository;
import com.sprig.application.ToolExecutorPort;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceSearchService;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.TopicNode;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 工作区 Agent 工具注册表：复用共享文件服务、跨节点检索与分支建议结构化输出。
 */
public final class AgentToolRegistry implements ToolExecutorPort {

    public static final int MAX_TOOL_RESULT_CHARS = 6000;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final WorkspaceFileService fileService;
    private final WorkspaceSearchService searchService;
    private final NodeRepository nodeRepository;
    private final MessageRepository messageRepository;
    private final List<ToolSpecification> specifications;

    public AgentToolRegistry(
            WorkspaceFileService fileService,
            WorkspaceSearchService searchService,
            NodeRepository nodeRepository,
            MessageRepository messageRepository) {
        this.fileService = Objects.requireNonNull(fileService);
        this.searchService = Objects.requireNonNull(searchService);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.messageRepository = Objects.requireNonNull(messageRepository);
        this.specifications = buildSpecifications();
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
        try {
            JsonNode args = (argumentsJson == null || argumentsJson.isBlank())
                    ? MAPPER.createObjectNode()
                    : MAPPER.readTree(argumentsJson);

            String rawResult = switch (toolName) {
                case "list_workspace_files" -> handleListFiles(workspaceId, args);
                case "read_workspace_file" -> handleReadFile(workspaceId, args);
                case "write_workspace_file" -> handleWriteFile(workspaceId, args);
                case "delete_workspace_file" -> handleDeleteFile(workspaceId, args);
                case "search_workspace" -> handleSearch(workspaceId, args);
                case "read_node_messages" -> handleReadNodeMessages(workspaceId, args);
                case "propose_branch" -> handleProposeBranch(workspaceId, nodeId, args, suggestionsOut);
                default -> throw new IllegalArgumentException("未知工具: " + toolName);
            };
            return new ToolExecutionOutcome(true, truncate(rawResult));
        } catch (Exception ex) {
            return new ToolExecutionOutcome(false, "工具执行失败 (" + toolName + "): " + ex.getMessage());
        }
    }

    private String handleListFiles(String workspaceId, JsonNode args) {
        String dir = optionalText(args, "dir");
        var entries = fileService.listFiles(workspaceId, dir, false);
        if (entries.isEmpty()) {
            return "当前范围下暂无 .txt 或 .md 文件。";
        }
        StringBuilder sb = new StringBuilder();
        for (var e : entries) {
            sb.append("- ").append(e.relativePath())
                    .append(" (").append(e.sizeBytes()).append(" bytes")
                    .append(e.cognitionFile() ? ", 认知文件" : "")
                    .append(")\n");
        }
        return sb.toString();
    }

    private String handleReadFile(String workspaceId, JsonNode args) {
        String path = requireText(args, "path");
        return fileService.readTextFile(workspaceId, path);
    }

    private String handleWriteFile(String workspaceId, JsonNode args) {
        String path = requireText(args, "path");
        String content = requireText(args, "content");
        var entry = fileService.writeTextFile(workspaceId, path, content, null);
        return "已写入文件: " + entry.relativePath() + " (" + entry.sizeBytes() + " bytes)";
    }

    private String handleDeleteFile(String workspaceId, JsonNode args) {
        String path = requireText(args, "path");
        fileService.deleteTextFile(workspaceId, path);
        return "已删除文件: " + path;
    }

    private String handleSearch(String workspaceId, JsonNode args) {
        String keyword = requireText(args, "keyword");
        int maxHits = args.has("maxHits") && args.get("maxHits").isInt()
                ? Math.min(20, Math.max(1, args.get("maxHits").asInt()))
                : 8;
        var hits = searchService.search(workspaceId, keyword, maxHits);
        if (hits.isEmpty()) {
            return "未在有效话题或文件中找到关键词「" + keyword + "」。";
        }
        StringBuilder sb = new StringBuilder();
        for (var h : hits) {
            sb.append("[").append(h.sourceType()).append("] ");
            if (h.nodeId() != null) sb.append("nodeId=").append(h.nodeId()).append(" ");
            if (h.relativePath() != null) sb.append("path=").append(h.relativePath()).append(" ");
            sb.append("标题=").append(h.title()).append(" | 片段: ").append(h.snippet()).append("\n");
        }
        return sb.toString();
    }

    private String handleReadNodeMessages(String workspaceId, JsonNode args) {
        String targetNodeId = requireText(args, "nodeId");
        TopicNode node = nodeRepository.findById(targetNodeId)
                .orElseThrow(() -> new IllegalArgumentException("节点不存在: " + targetNodeId));
        if (!node.workspaceId().equals(workspaceId) || node.archived()) {
            throw new IllegalArgumentException("节点不可访问或已归档: " + targetNodeId);
        }
        int limit = args.has("limit") && args.get("limit").isInt()
                ? Math.min(30, Math.max(1, args.get("limit").asInt()))
                : 12;
        List<ChatMessage> msgs = messageRepository.findByNodeId(targetNodeId);
        int start = Math.max(0, msgs.size() - limit);
        StringBuilder sb = new StringBuilder("节点「" + node.title() + "」近期对话:\n");
        for (int i = start; i < msgs.size(); i++) {
            ChatMessage m = msgs.get(i);
            sb.append("[").append(m.role()).append("] ").append(m.content()).append("\n---\n");
        }
        return sb.toString();
    }

    private String handleProposeBranch(
            String workspaceId,
            String nodeId,
            JsonNode args,
            List<BranchSuggestion> suggestionsOut) {
        String title = requireText(args, "title");
        String intent = optionalText(args, "intent");
        String reason = optionalText(args, "reason");
        if (suggestionsOut != null) {
            suggestionsOut.add(new BranchSuggestion(
                    "sug-" + UUID.randomUUID(),
                    workspaceId,
                    nodeId,
                    title,
                    intent == null ? "" : intent,
                    reason == null ? "" : reason));
        }
        return "已向用户提交分支建议「" + title + "」，等待用户确认后才会创建节点。";
    }

    private static String requireText(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull() || node.asText().isBlank()) {
            throw new IllegalArgumentException("缺少必填参数: " + field);
        }
        return node.asText();
    }

    private static String optionalText(JsonNode args, String field) {
        JsonNode node = args.get(field);
        return (node == null || node.isNull()) ? null : node.asText();
    }

    private static String truncate(String text) {
        if (text == null || text.length() <= MAX_TOOL_RESULT_CHARS) {
            return text == null ? "" : text;
        }
        return text.substring(0, MAX_TOOL_RESULT_CHARS)
                + "\n...[已截断，原文共 " + text.length() + " 字符]";
    }

    private static List<ToolSpecification> buildSpecifications() {
        return List.of(
                ToolSpecification.builder()
                        .name("list_workspace_files")
                        .description("列举当前有效工作区内的 .txt 与 .md 文件（含节点 cognition.md 与公共 files/）")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("dir", "可选相对子目录，如 files 或 nodes/<nodeId>")
                                .build())
                        .build(),
                ToolSpecification.builder()
                        .name("read_workspace_file")
                        .description("读取工作区内指定 .txt 或 .md 文件的 UTF-8 正文")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("path", "相对工作区根目录的路径，如 files/spec.md 或 nodes/<id>/cognition.md")
                                .required("path")
                                .build())
                        .build(),
                ToolSpecification.builder()
                        .name("write_workspace_file")
                        .description("在工作区 files/ 或 nodes/<id>/ 下创建或覆写 .txt/.md 文件（可用于更新 cognition.md）")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("path", "目标相对路径")
                                .addStringProperty("content", "完整 UTF-8 文本内容")
                                .required("path", "content")
                                .build())
                        .build(),
                ToolSpecification.builder()
                        .name("delete_workspace_file")
                        .description("删除工作区内普通 .txt/.md 文件（禁止删除 cognition.md）")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("path", "待删除文件相对路径")
                                .required("path")
                                .build())
                        .build(),
                ToolSpecification.builder()
                        .name("search_workspace")
                        .description("按中文短词跨节点搜索有效话题标题、原始对话及文本文件，自动排除已归档节点")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("keyword", "检索关键词")
                                .addIntegerProperty("maxHits", "最大命中条数（默认 8）")
                                .required("keyword")
                                .build())
                        .build(),
                ToolSpecification.builder()
                        .name("read_node_messages")
                        .description("读取指定有效话题节点的近期原始对话记录")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("nodeId", "目标节点 ID")
                                .addIntegerProperty("limit", "最多读取条数（默认 12）")
                                .required("nodeId")
                                .build())
                        .build(),
                ToolSpecification.builder()
                        .name("propose_branch")
                        .description("向用户提出一个结构化分支建议；仅当用户确认后才创建新话题节点")
                        .parameters(JsonObjectSchema.builder()
                                .addStringProperty("title", "建议的子话题标题")
                                .addStringProperty("intent", "分支探索方向")
                                .addStringProperty("reason", "建议独立建枝的依据")
                                .required("title", "reason")
                                .build())
                        .build()
        );
    }
}
