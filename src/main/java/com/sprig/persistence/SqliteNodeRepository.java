package com.sprig.persistence;

import com.sprig.application.NodeRepository;
import com.sprig.application.SprigException;
import com.sprig.domain.ContextReference;
import com.sprig.domain.TopicNode;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 基于 SQLite 的话题节点仓储实现。
 */
public final class SqliteNodeRepository implements NodeRepository {

    private static final String SELECT_COLS = """
            SELECT id, workspace_id, parent_id, title, dir_rel_path,
                   fork_source_message_id, fork_intent, archived, created_at, updated_at, fork_kind
            FROM nodes
            """;

    private final DatabaseManager databaseManager;

    public SqliteNodeRepository(DatabaseManager databaseManager) {
        this.databaseManager = Objects.requireNonNull(databaseManager, "databaseManager must not be null");
    }

    @Override
    public void insert(TopicNode node, ContextReference initialReference, String suggestionId) {
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try {
                insertNode(conn, node);
                if (initialReference != null) {
                    SqliteReferenceRepository.insert(conn, initialReference);
                }
                if (suggestionId != null) {
                    acceptSuggestion(conn, node, suggestionId);
                }
                try (PreparedStatement touch = conn.prepareStatement("UPDATE workspaces SET updated_at = ? WHERE id = ?")) {
                    touch.setString(1, node.createdAt().toString());
                    touch.setString(2, node.workspaceId());
                    touch.executeUpdate();
                }
                conn.commit();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("创建话题节点失败: " + node.id(), ex);
        }
    }

    private static void acceptSuggestion(Connection conn, TopicNode node, String suggestionId) throws SQLException {
        String sql = """
                UPDATE chat_events SET decision = 'ACCEPTED', created_node_id = ?
                WHERE suggestion_id = ? AND decision = 'PENDING' AND title = ?
                  AND message_id IN (SELECT id FROM chat_messages WHERE node_id = ?)
                """;
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, node.id());
            stmt.setString(2, suggestionId);
            stmt.setString(3, node.title());
            stmt.setString(4, node.parentId());
            if (stmt.executeUpdate() != 1) {
                throw new SprigException("提议不存在或已处理");
            }
        }
    }

    private static void insertNode(Connection conn, TopicNode node) throws SQLException {
        Objects.requireNonNull(node, "node must not be null");
        String sql = """
                INSERT INTO nodes(id, workspace_id, parent_id, title, dir_rel_path,
                                  fork_source_message_id, fork_intent, archived, created_at, updated_at, fork_kind)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, node.id());
            stmt.setString(2, node.workspaceId());
            stmt.setString(3, node.parentId());
            stmt.setString(4, node.title());
            stmt.setString(5, node.dirRelativePath());
            stmt.setString(6, node.forkSourceMessageId());
            stmt.setString(7, node.forkIntent());
            stmt.setInt(8, node.archived() ? 1 : 0);
            stmt.setString(9, node.createdAt().toString());
            stmt.setString(10, node.updatedAt().toString());
            stmt.setString(11, node.forkKind().name());
            stmt.executeUpdate();
        }
    }

    @Override
    public Optional<TopicNode> findById(String nodeId) {
        String sql = SELECT_COLS + " WHERE id = ?";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, nodeId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new SprigException("查询节点失败: " + nodeId, ex);
        }
    }

    @Override
    public Optional<TopicNode> findRootByWorkspaceId(String workspaceId) {
        String sql = SELECT_COLS + " WHERE workspace_id = ? AND parent_id IS NULL ORDER BY created_at ASC LIMIT 1";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new SprigException("查询工作区主节点失败: " + workspaceId, ex);
        }
    }

    @Override
    public List<TopicNode> findByWorkspaceId(String workspaceId) {
        String sql = SELECT_COLS + " WHERE workspace_id = ? ORDER BY created_at ASC";
        List<TopicNode> nodes = new ArrayList<>();
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    nodes.add(mapRow(rs));
                }
            }
            return nodes;
        } catch (SQLException ex) {
            throw new SprigException("查询工作区节点列表失败: " + workspaceId, ex);
        }
    }

    @Override
    public List<TopicNode> findActiveByWorkspaceId(String workspaceId) {
        String sql = SELECT_COLS + " WHERE workspace_id = ? AND archived = 0 ORDER BY created_at ASC";
        List<TopicNode> nodes = new ArrayList<>();
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    nodes.add(mapRow(rs));
                }
            }
            return nodes;
        } catch (SQLException ex) {
            throw new SprigException("查询有效节点列表失败: " + workspaceId, ex);
        }
    }

    @Override
    public void updateTitle(String nodeId, String title) {
        String sql = "UPDATE nodes SET title = ?, updated_at = ? WHERE id = ?";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, title);
            stmt.setString(2, Instant.now().toString());
            stmt.setString(3, nodeId);
            stmt.executeUpdate();
        } catch (SQLException ex) {
            throw new SprigException("更新节点标题失败: " + nodeId, ex);
        }
    }

    @Override
    public void setArchived(List<String> nodeIds, boolean archived) {
        if (nodeIds == null || nodeIds.isEmpty()) {
            return;
        }
        String sql = "UPDATE nodes SET archived = ?, updated_at = ? WHERE id = ?";
        String now = Instant.now().toString();
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                for (String id : nodeIds) {
                    stmt.setInt(1, archived ? 1 : 0);
                    stmt.setString(2, now);
                    stmt.setString(3, id);
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("更新节点归档状态失败", ex);
        }
    }

    @Override
    public void deleteByIds(List<String> nodeIds) {
        if (nodeIds == null || nodeIds.isEmpty()) {
            return;
        }
        String sql = "DELETE FROM nodes WHERE id = ?";
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                // 逆序删除叶子优先，确保外键清晰
                for (int i = nodeIds.size() - 1; i >= 0; i--) {
                    stmt.setString(1, nodeIds.get(i));
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("删除节点失败", ex);
        }
    }

    private static TopicNode mapRow(ResultSet rs) throws SQLException {
        return new TopicNode(
                rs.getString("id"),
                rs.getString("workspace_id"),
                rs.getString("parent_id"),
                rs.getString("title"),
                rs.getString("dir_rel_path"),
                rs.getString("fork_source_message_id"),
                rs.getString("fork_intent"),
                rs.getInt("archived") != 0,
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at")),
                rs.getString("fork_kind") == null ? null : TopicNode.ForkKind.valueOf(rs.getString("fork_kind"))
        );
    }
}
