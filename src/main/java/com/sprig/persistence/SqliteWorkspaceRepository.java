package com.sprig.persistence;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceRepository;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.WorkspacePreview;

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
 * 基于 SQLite 的工作区仓储实现。
 */
public final class SqliteWorkspaceRepository implements WorkspaceRepository {

    private final DatabaseManager databaseManager;

    public SqliteWorkspaceRepository(DatabaseManager databaseManager) {
        this.databaseManager = Objects.requireNonNull(databaseManager, "databaseManager must not be null");
    }

    @Override
    public List<WorkspacePreview> recentWorkspaces(int limit) {
        // 使用节点序号索引跳过历史正文，每个未归档节点仅用最后一条可见消息参与排序。
        String sql = """
                WITH candidates AS (
                    SELECT n.workspace_id, m.id, m.created_at,
                           row_number() OVER (PARTITION BY n.workspace_id
                               ORDER BY rtrim(m.created_at, 'Z') DESC, m.rowid DESC) AS position
                    FROM nodes n JOIN chat_messages m ON m.rowid = (
                        SELECT rowid FROM chat_messages
                        WHERE node_id = n.id AND role IN ('USER', 'ASSISTANT')
                          AND trim(content, char(9,10,11,12,13,32,12288)) <> ''
                        ORDER BY seq DESC LIMIT 1
                    )
                    WHERE n.archived = 0
                )
                SELECT w.id, w.name, coalesce(c.created_at, w.created_at) AS activity,
                       coalesce(m.content, '暂无消息') AS summary
                FROM workspaces w
                LEFT JOIN candidates c ON c.workspace_id = w.id AND c.position = 1
                LEFT JOIN chat_messages m ON m.id = c.id
                ORDER BY rtrim(coalesce(c.created_at, w.created_at), 'Z') DESC, w.id
                LIMIT ?
                """;
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setInt(1, limit);
            List<WorkspacePreview> result = new ArrayList<>();
            try (ResultSet rows = stmt.executeQuery()) {
                while (rows.next()) {
                    result.add(new WorkspacePreview(rows.getString("id"), rows.getString("name"),
                            Instant.parse(rows.getString("activity")),
                            rows.getString("summary").strip().replaceAll("(?U)\\s+", " ")));
                }
            }
            return result;
        } catch (SQLException ex) {
            throw new SprigException("读取最近工作区失败", ex);
        }
    }

    @Override
    public void delete(String workspaceId) {
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement("DELETE FROM workspaces WHERE id = ?")) {
            stmt.setString(1, workspaceId);
            if (stmt.executeUpdate() != 1) throw new SprigException("工作区不存在");
        } catch (SQLException ex) {
            throw new SprigException("删除工作区失败", ex);
        }
    }

    @Override
    public void rename(Workspace workspace) {
        String sql = "UPDATE workspaces SET name = ?, updated_at = ? WHERE id = ?";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspace.name());
            stmt.setString(2, workspace.updatedAt().toString());
            stmt.setString(3, workspace.id());
            if (stmt.executeUpdate() != 1) throw new SprigException("工作区不存在");
        } catch (SQLException ex) {
            throw new SprigException("重命名工作区失败", ex);
        }
    }

    @Override
    public void createWithRootNode(Workspace workspace, TopicNode rootNode) {
        Objects.requireNonNull(workspace, "workspace must not be null");
        Objects.requireNonNull(rootNode, "rootNode must not be null");
        String insertWs = """
                INSERT INTO workspaces(id, name, root_rel_path, created_at, updated_at)
                VALUES(?, ?, ?, ?, ?)
                """;
        String insertNode = """
                INSERT INTO nodes(id, workspace_id, parent_id, title, dir_rel_path,
                                  fork_source_message_id, fork_intent, archived, created_at, updated_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement wsStmt = conn.prepareStatement(insertWs);
                 PreparedStatement nodeStmt = conn.prepareStatement(insertNode)) {
                wsStmt.setString(1, workspace.id());
                wsStmt.setString(2, workspace.name());
                wsStmt.setString(3, workspace.rootRelativePath());
                wsStmt.setString(4, workspace.createdAt().toString());
                wsStmt.setString(5, workspace.updatedAt().toString());
                wsStmt.executeUpdate();

                nodeStmt.setString(1, rootNode.id());
                nodeStmt.setString(2, rootNode.workspaceId());
                nodeStmt.setString(3, rootNode.parentId());
                nodeStmt.setString(4, rootNode.title());
                nodeStmt.setString(5, rootNode.dirRelativePath());
                nodeStmt.setString(6, rootNode.forkSourceMessageId());
                nodeStmt.setString(7, rootNode.forkIntent());
                nodeStmt.setInt(8, rootNode.archived() ? 1 : 0);
                nodeStmt.setString(9, rootNode.createdAt().toString());
                nodeStmt.setString(10, rootNode.updatedAt().toString());
                nodeStmt.executeUpdate();

                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("写入工作区及主节点失败", ex);
        }
    }

    @Override
    public List<Workspace> findAllOrderByUpdatedDesc() {
        String sql = "SELECT id, name, root_rel_path, created_at, updated_at FROM workspaces ORDER BY updated_at DESC";
        List<Workspace> list = new ArrayList<>();
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            while (rs.next()) {
                list.add(mapRow(rs));
            }
            return list;
        } catch (SQLException ex) {
            throw new SprigException("读取工作区列表失败", ex);
        }
    }

    @Override
    public Optional<Workspace> findById(String workspaceId) {
        String sql = "SELECT id, name, root_rel_path, created_at, updated_at FROM workspaces WHERE id = ?";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new SprigException("查询工作区失败: " + workspaceId, ex);
        }
    }

    @Override
    public void touchUpdatedAt(String workspaceId) {
        String sql = "UPDATE workspaces SET updated_at = ? WHERE id = ?";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, Instant.now().toString());
            stmt.setString(2, workspaceId);
            stmt.executeUpdate();
        } catch (SQLException ex) {
            throw new SprigException("更新工作区时间戳失败: " + workspaceId, ex);
        }
    }

    private static Workspace mapRow(ResultSet rs) throws SQLException {
        return new Workspace(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("root_rel_path"),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
        );
    }
}
