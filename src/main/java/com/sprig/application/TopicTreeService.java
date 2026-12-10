package com.sprig.application;

import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode.ForkKind;
import com.sprig.domain.MessageRole;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 话题树与分支生命周期用例：创建子节点、历史用户消息改写建枝、归档与删除。
 */
public final class TopicTreeService {

    private final WorkspaceRepository workspaceRepository;
    private final NodeRepository nodeRepository;
    private final MessageRepository messageRepository;
    private final WorkspaceStorage workspaceStorage;
    private final ChatService chatService;

    public TopicTreeService(
            WorkspaceRepository workspaceRepository,
            NodeRepository nodeRepository,
            MessageRepository messageRepository,
            WorkspaceStorage workspaceStorage,
            ChatService chatService) {
        this.workspaceRepository = Objects.requireNonNull(workspaceRepository);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.messageRepository = Objects.requireNonNull(messageRepository);
        this.workspaceStorage = Objects.requireNonNull(workspaceStorage);
        this.chatService = Objects.requireNonNull(chatService);
    }

    public List<TopicNode> listAllNodes(String workspaceId) {
        return nodeRepository.findByWorkspaceId(workspaceId);
    }

    public List<TopicNode> listActiveNodes(String workspaceId) {
        return nodeRepository.findActiveByWorkspaceId(workspaceId);
    }

    public TopicNode createChildNode(String workspaceId, String parentNodeId, String rawTitle) {
        Workspace ws = requireWorkspace(workspaceId);
        TopicNode parent = requireNodeInWorkspace(workspaceId, parentNodeId);
        if (parent.archived()) {
            throw new SprigException("已归档节点下不能直接创建新分支");
        }
        String title = normalizeTitle(rawTitle, "新分支");
        return insertChildNode(ws, parent.id(), title, null, null, ForkKind.NONE, null);
    }

    public TopicNode acceptSuggestion(BranchSuggestion suggestion) {
        Workspace ws = requireWorkspace(suggestion.workspaceId());
        TopicNode parent = requireNodeInWorkspace(ws.id(), suggestion.parentNodeId());
        if (parent.archived() || suggestion.id() == null || suggestion.title().isBlank()) {
            throw new SprigException("无法采纳此分支提议");
        }
        return insertChildNode(ws, parent.id(), suggestion.title(), null, null, ForkKind.NONE, suggestion.id());
    }

    public TopicNode branchFromMessage(String workspaceId, String nodeId, String messageId, String title) {
        Workspace ws = requireWorkspace(workspaceId);
        TopicNode parent = requireNodeInWorkspace(workspaceId, nodeId);
        ChatMessage source = messageRepository.findMessageById(messageId)
                .filter(m -> nodeId.equals(m.nodeId()) && m.status() == RequestStatus.COMPLETED)
                .filter(m -> !m.content().isBlank() && (m.role() == MessageRole.USER || m.role() == MessageRole.ASSISTANT))
                .orElseThrow(() -> new SprigException("只能从本话题已完成的消息建枝"));
        if (parent.archived()) {
            throw new SprigException("已归档节点下不能创建新分支");
        }
        return insertChildNode(ws, nodeId, normalizeTitle(title, "消息分支"), source.id(), null, ForkKind.MESSAGE, null);
    }

    public record Regeneration(TopicNode node, String prompt) {}

    public Optional<ChatMessage> originalPrompt(String nodeId, String assistantMessageId) {
        ChatMessage reply = messageRepository.findMessageById(assistantMessageId)
                .filter(m -> nodeId.equals(m.nodeId()) && m.role() == MessageRole.ASSISTANT)
                .filter(m -> m.status() == RequestStatus.COMPLETED).orElse(null);
        if (reply == null) {
            return Optional.empty();
        }
        if (reply.requestId() != null) {
            return messageRepository.findRequestById(reply.requestId())
                    .filter(r -> r.nodeId().equals(nodeId) && r.assistantMessageId().equals(reply.id()))
                    .flatMap(r -> messageRepository.findMessageById(r.userMessageId()))
                    .filter(m -> nodeId.equals(m.nodeId()) && m.role() == MessageRole.USER);
        }
        // 复制进历史分支的消息没有请求记录，仅接受紧邻的同批用户提问。
        List<ChatMessage> history = messageRepository.findByNodeId(nodeId);
        int index = history.indexOf(reply);
        if (index <= 0) {
            return Optional.empty();
        }
        ChatMessage previous = history.get(index - 1);
        return previous.role() == MessageRole.USER && previous.requestId() == null
                ? Optional.of(previous) : Optional.empty();
    }

    public Regeneration regenerate(String workspaceId, String nodeId, String assistantMessageId, String title) {
        ChatMessage prompt = originalPrompt(nodeId, assistantMessageId)
                .orElseThrow(() -> new SprigException("找不到这条成功回复对应的原始提问"));
        TopicNode child = forkHistory(workspaceId, nodeId, prompt.id(),
                normalizeTitle(title, "重新生成"), null, ForkKind.REGENERATE);
        return new Regeneration(child, prompt.content());
    }

    public TopicNode forkFromUserMessage(
            String workspaceId,
            String sourceNodeId,
            String sourceUserMessageId,
            String rawTitle,
            String intent) {
        return forkHistory(workspaceId, sourceNodeId, sourceUserMessageId, rawTitle, intent, ForkKind.EDIT);
    }

    private TopicNode forkHistory(String workspaceId, String sourceNodeId, String sourceUserMessageId,
                                  String rawTitle, String intent, ForkKind kind) {
        Workspace ws = requireWorkspace(workspaceId);
        TopicNode sourceNode = requireNodeInWorkspace(workspaceId, sourceNodeId);
        if (sourceNode.archived()) {
            throw new SprigException("已归档节点不支持改写建枝");
        }
        ChatMessage sourceMsg = messageRepository.findMessageById(sourceUserMessageId)
                .orElseThrow(() -> new SprigException("找不到分叉源消息: " + sourceUserMessageId));
        if (!sourceMsg.nodeId().equals(sourceNodeId) || sourceMsg.role() != MessageRole.USER) {
            throw new SprigException("只能从当前节点的用户消息发起改写建枝");
        }

        String title = normalizeTitle(rawTitle, "改写分支");
        String cleanIntent = intent == null || intent.isBlank() ? null : intent.trim();
        TopicNode forked = insertChildNode(ws, sourceNode.id(), title, sourceUserMessageId, cleanIntent, kind, null);
        // 仅复制被改写用户消息之前的对话历史，旧 Prompt 及后续回答留在原节点
        messageRepository.copyMessagesBefore(sourceNode.id(), forked.id(), sourceUserMessageId);
        return forked;
    }

    public void archiveSubtree(String workspaceId, String nodeId) {
        requireWorkspace(workspaceId);
        TopicNode target = requireNodeInWorkspace(workspaceId, nodeId);
        if (target.parentId() == null) {
            throw new SprigException("工作区主节点不能归档");
        }
        List<TopicNode> subtree = collectSubtree(workspaceId, target.id());
        for (TopicNode node : subtree) {
            chatService.cancelRequest(node.id());
        }
        nodeRepository.setArchived(subtree.stream().map(TopicNode::id).toList(), true);
        workspaceRepository.touchUpdatedAt(workspaceId);
    }

    public void unarchiveNode(String workspaceId, String nodeId) {
        requireWorkspace(workspaceId);
        TopicNode target = requireNodeInWorkspace(workspaceId, nodeId);
        if (target.parentId() != null) {
            TopicNode parent = nodeRepository.findById(target.parentId()).orElse(null);
            if (parent != null && parent.archived()) {
                throw new SprigException("请先取消归档父节点: " + parent.title());
            }
        }
        nodeRepository.setArchived(List.of(target.id()), false);
        workspaceRepository.touchUpdatedAt(workspaceId);
    }

    public void deleteSubtree(String workspaceId, String nodeId) {
        Workspace ws = requireWorkspace(workspaceId);
        TopicNode target = requireNodeInWorkspace(workspaceId, nodeId);
        if (target.parentId() == null) {
            throw new SprigException("工作区主节点不能删除");
        }
        List<TopicNode> subtree = collectSubtree(workspaceId, target.id());
        for (TopicNode node : subtree) {
            chatService.cancelRequest(node.id());
        }
        nodeRepository.deleteByIds(subtree.stream().map(TopicNode::id).toList());
        for (TopicNode node : subtree) {
            workspaceStorage.deleteNodeDirectoryQuietly(ws.rootRelativePath(), node.dirRelativePath());
        }
        workspaceRepository.touchUpdatedAt(workspaceId);
    }

    public void renameNode(String workspaceId, String nodeId, String rawTitle) {
        requireNodeInWorkspace(workspaceId, nodeId);
        String title = normalizeTitle(rawTitle, "");
        if (title.isEmpty()) {
            throw new SprigException("节点标题不能为空");
        }
        nodeRepository.updateTitle(nodeId, title);
        workspaceRepository.touchUpdatedAt(workspaceId);
    }

    private TopicNode insertChildNode(
            Workspace ws,
            String parentId,
            String title,
            String forkSourceMessageId,
            String forkIntent,
            ForkKind kind,
            String suggestionId) {
        String nodeId = "node-" + UUID.randomUUID();
        String dirRelPath = "nodes/" + nodeId;
        Instant now = Instant.now();
        TopicNode node = new TopicNode(
                nodeId,
                ws.id(),
                parentId,
                title,
                dirRelPath,
                forkSourceMessageId,
                forkIntent,
                false,
                now,
                now,
                kind);
        ContextReference source = kind == ForkKind.MESSAGE
                ? new ContextReference("ref-" + UUID.randomUUID(), nodeId, ReferenceTargetType.MESSAGE,
                        forkSourceMessageId, "分支来源消息", ReferenceScope.PINNED, now)
                : null;
        try {
            workspaceStorage.ensureWorkspaceDirectories(ws.rootRelativePath());
            workspaceStorage.ensureNodeResources(ws.rootRelativePath(), dirRelPath, title);
            nodeRepository.insert(node, source, suggestionId);
            return node;
        } catch (RuntimeException ex) {
            workspaceStorage.deleteNodeDirectoryQuietly(ws.rootRelativePath(), dirRelPath);
            throw ex;
        }
    }

    private List<TopicNode> collectSubtree(String workspaceId, String rootId) {
        List<TopicNode> all = nodeRepository.findByWorkspaceId(workspaceId);
        List<TopicNode> result = new ArrayList<>();
        appendChildren(rootId, all, result);
        return result;
    }

    private void appendChildren(String currentId, List<TopicNode> all, List<TopicNode> out) {
        for (TopicNode n : all) {
            if (n.id().equals(currentId)) {
                out.add(n);
                break;
            }
        }
        for (TopicNode n : all) {
            if (currentId.equals(n.parentId())) {
                appendChildren(n.id(), all, out);
            }
        }
    }

    private Workspace requireWorkspace(String workspaceId) {
        return workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new SprigException("工作区不存在: " + workspaceId));
    }

    private TopicNode requireNodeInWorkspace(String workspaceId, String nodeId) {
        TopicNode node = nodeRepository.findById(nodeId)
                .orElseThrow(() -> new SprigException("话题节点不存在: " + nodeId));
        if (!node.workspaceId().equals(workspaceId)) {
            throw new SprigException("节点不属于当前工作区");
        }
        return node;
    }

    private static String normalizeTitle(String rawTitle, String fallback) {
        String trimmed = rawTitle == null ? "" : rawTitle.trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }
}
