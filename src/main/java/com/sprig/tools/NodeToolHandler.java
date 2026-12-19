package com.sprig.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.MessageRepository;
import com.sprig.application.NodeRepository;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.TopicNode;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.sprig.tools.ToolArguments.optionalInt;
import static com.sprig.tools.ToolArguments.optionalText;
import static com.sprig.tools.ToolArguments.requireText;
import static com.sprig.tools.ToolArguments.validateFields;

/** 节点对话读取与分支建议工具处理，保持既有输出语义。 */
final class NodeToolHandler {

    private static final List<String> FIELDS_NODE_MESSAGES = List.of("nodeId", "limit");
    private static final List<String> FIELDS_PROPOSE = List.of("title", "intent", "reason");

    private final NodeRepository nodeRepository;
    private final MessageRepository messageRepository;

    NodeToolHandler(NodeRepository nodeRepository, MessageRepository messageRepository) {
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.messageRepository = Objects.requireNonNull(messageRepository);
    }

    String readMessages(String workspaceId, JsonNode args) {
        validateFields(args, FIELDS_NODE_MESSAGES);
        String targetNodeId = requireText(args, "nodeId");
        Integer limitArg = optionalInt(args, "limit");
        int limit = limitArg == null ? 12 : limitArg;
        if (limit < 1 || limit > 30) {
            throw new IllegalArgumentException("limit 必须在 1..30 之间: " + limit);
        }
        TopicNode node = nodeRepository.findById(targetNodeId)
                .orElseThrow(() -> new IllegalArgumentException("节点不存在: " + targetNodeId));
        if (!node.workspaceId().equals(workspaceId) || node.archived()) {
            throw new IllegalArgumentException("节点不可访问或已归档: " + targetNodeId);
        }
        List<ChatMessage> msgs = messageRepository.findByNodeId(targetNodeId);
        int start = Math.max(0, msgs.size() - limit);
        StringBuilder sb = new StringBuilder("节点「" + node.title() + "」近期对话:\n");
        for (int i = start; i < msgs.size(); i++) {
            ChatMessage m = msgs.get(i);
            sb.append("[").append(m.role()).append("] ").append(m.content()).append("\n---\n");
        }
        return sb.toString();
    }

    String proposeBranch(String workspaceId, String nodeId, JsonNode args, List<BranchSuggestion> suggestionsOut) {
        validateFields(args, FIELDS_PROPOSE);
        String title = requireText(args, "title");
        String reason = requireText(args, "reason");
        String intent = optionalText(args, "intent");
        if (suggestionsOut != null) {
            suggestionsOut.add(new BranchSuggestion(
                    "sug-" + UUID.randomUUID(),
                    workspaceId,
                    nodeId,
                    title,
                    intent == null ? "" : intent,
                    reason));
        }
        return "已向用户提交分支建议「" + title + "」，等待用户确认后才会创建节点。";
    }
}
