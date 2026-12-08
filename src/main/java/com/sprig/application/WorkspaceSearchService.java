package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.persistence.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 工作区跨节点中文子串检索服务：自动排除已归档或已删除节点及其资源。
 */
public final class WorkspaceSearchService {

    public enum HitSourceType {
        NODE_TITLE,
        MESSAGE,
        COGNITION_FILE,
        WORKSPACE_FILE
    }

    public record SearchHit(
            HitSourceType sourceType,
            String nodeId,
            String relativePath,
            String title,
            String snippet
    ) {
    }

    private final DatabaseManager databaseManager;
    private final NodeRepository nodeRepository;
    private final WorkspaceFileService fileService;

    public WorkspaceSearchService(
            DatabaseManager databaseManager,
            NodeRepository nodeRepository,
            WorkspaceFileService fileService) {
        this.databaseManager = Objects.requireNonNull(databaseManager);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
        this.fileService = Objects.requireNonNull(fileService);
    }

    public List<SearchHit> search(String workspaceId, String rawKeyword, int maxHits) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        String keyword = rawKeyword == null ? "" : rawKeyword.trim();
        if (keyword.isEmpty() || maxHits <= 0) {
            return List.of();
        }
        List<SearchHit> hits = new ArrayList<>();

        // 1. 有效节点标题优先
        List<TopicNode> activeNodes = nodeRepository.findActiveByWorkspaceId(workspaceId);
        for (TopicNode node : activeNodes) {
            if (hits.size() >= maxHits) {
                return hits;
            }
            if (node.title().contains(keyword)) {
                hits.add(new SearchHit(HitSourceType.NODE_TITLE, node.id(), node.dirRelativePath(), node.title(), node.title()));
            }
        }

        // 2. 有效节点的认知文件与普通文本按需扫描
        List<WorkspaceFileService.WorkspaceFileEntry> files = fileService.listFiles(workspaceId, null, false);
        for (WorkspaceFileService.WorkspaceFileEntry entry : files) {
            if (hits.size() >= maxHits) {
                return hits;
            }
            String content = fileService.readTextFile(workspaceId, entry.relativePath());
            int idx = content.indexOf(keyword);
            if (idx >= 0) {
                String ownerNodeId = extractNodeId(entry.relativePath());
                HitSourceType type = entry.cognitionFile() ? HitSourceType.COGNITION_FILE : HitSourceType.WORKSPACE_FILE;
                hits.add(new SearchHit(type, ownerNodeId, entry.relativePath(), entry.name(), extractSnippet(content, idx, keyword.length())));
            }
        }

        // 3. 有效节点原始对话（SQLite instr 中文短词匹配，严格排除 archived = 1）
        if (hits.size() < maxHits) {
            searchActiveMessages(workspaceId, keyword, maxHits - hits.size(), hits);
        }
        return hits;
    }

    private void searchActiveMessages(String workspaceId, String keyword, int remaining, List<SearchHit> out) {
        String sql = """
                SELECT m.node_id, n.title, m.content
                FROM chat_messages m
                JOIN nodes n ON m.node_id = n.id
                WHERE n.workspace_id = ? AND n.archived = 0 AND instr(m.content, ?) > 0
                ORDER BY m.created_at DESC
                LIMIT ?
                """;
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            stmt.setString(2, keyword);
            stmt.setInt(3, remaining);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    String content = rs.getString("content");
                    int idx = content.indexOf(keyword);
                    out.add(new SearchHit(
                            HitSourceType.MESSAGE,
                            rs.getString("node_id"),
                            null,
                            rs.getString("title"),
                            extractSnippet(content, Math.max(0, idx), keyword.length())));
                }
            }
        } catch (SQLException ex) {
            throw new SprigException("检索对话记录失败: " + ex.getMessage(), ex);
        }
    }

    private static String extractNodeId(String relativePath) {
        if (relativePath != null && relativePath.startsWith("nodes/")) {
            String[] parts = relativePath.split("/", 3);
            if (parts.length >= 2) {
                return parts[1];
            }
        }
        return null;
    }

    private static String extractSnippet(String content, int matchIndex, int matchLen) {
        int start = Math.max(0, matchIndex - 30);
        int end = Math.min(content.length(), matchIndex + matchLen + 60);
        String raw = content.substring(start, end).replace('\n', ' ').trim();
        return (start > 0 ? "..." : "") + raw + (end < content.length() ? "..." : "");
    }
}
