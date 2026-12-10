package com.sprig.persistence;

import com.sprig.application.SprigException;
import com.sprig.application.WorkbenchRepository;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/** 布局损坏不能影响草稿，删除话题时由外键同时清理它的草稿。 */
public final class SqliteWorkbenchRepository implements WorkbenchRepository {
    private static final String WINDOW_KEY = "ui.window";
    private final DatabaseManager db;

    public SqliteWorkbenchRepository(DatabaseManager db) {
        this.db = db;
        try (Connection connection = db.openConnection(); var stmt = connection.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS workbench_layout (
                        workspace_id TEXT PRIMARY KEY NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                        value TEXT NOT NULL
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS workbench_drafts (
                        node_id TEXT PRIMARY KEY NOT NULL REFERENCES nodes(id) ON DELETE CASCADE,
                        value TEXT NOT NULL
                    )
                    """);
        } catch (SQLException ex) {
            throw new SprigException("初始化工作现场存储失败", ex);
        }
    }

    @Override
    public String loadWindow() {
        return readValue("SELECT value FROM app_settings WHERE key = ?", WINDOW_KEY);
    }

    @Override
    public void saveWindow(String value) {
        writeValue("""
                INSERT INTO app_settings(key, value) VALUES (?, ?)
                ON CONFLICT(key) DO UPDATE SET value=excluded.value
                """, WINDOW_KEY, value);
    }

    @Override
    public String loadLayout(String workspaceId) {
        return readValue("SELECT value FROM workbench_layout WHERE workspace_id = ?", workspaceId);
    }

    @Override
    public void saveLayout(String workspaceId, String value) {
        writeValue("""
                INSERT INTO workbench_layout(workspace_id, value) VALUES (?, ?)
                ON CONFLICT(workspace_id) DO UPDATE SET value=excluded.value
                """, workspaceId, value);
    }

    private String readValue(String sql, String key) {
        try (Connection connection = db.openConnection(); var stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, key);
            try (var rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString("value") : null;
            }
        } catch (SQLException ex) {
            throw new SprigException("读取窗口或工作区布局失败", ex);
        }
    }

    private void writeValue(String sql, String key, String value) {
        try (Connection connection = db.openConnection(); var stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, key);
            stmt.setString(2, value);
            stmt.executeUpdate();
        } catch (SQLException ex) {
            throw new SprigException("保存窗口或工作区布局失败", ex);
        }
    }

    @Override
    public Map<String, String> loadDrafts(String workspaceId) {
        String sql = """
                SELECT node_id, value FROM workbench_drafts JOIN nodes ON nodes.id = node_id
                WHERE workspace_id = ?
                """;
        try (Connection connection = db.openConnection(); var stmt = connection.prepareStatement(sql)) {
            stmt.setString(1, workspaceId);
            Map<String, String> values = new HashMap<>();
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    values.put(rs.getString("node_id"), rs.getString("value"));
                }
            }
            return values;
        } catch (SQLException ex) {
            throw new SprigException("读取话题草稿失败", ex);
        }
    }

    @Override
    public void saveDrafts(String workspaceId, Map<String, String> drafts) {
        String clear = "DELETE FROM workbench_drafts WHERE node_id IN (SELECT id FROM nodes WHERE workspace_id = ?)";
        // 快照排队写入期间，话题可能已删除，不能再为其创建草稿。
        String insert = "INSERT INTO workbench_drafts(node_id, value) SELECT id, ? FROM nodes WHERE workspace_id = ? AND id = ?";
        try (Connection connection = db.openConnection()) {
            connection.setAutoCommit(false);
            try (var remove = connection.prepareStatement(clear); var add = connection.prepareStatement(insert)) {
                remove.setString(1, workspaceId);
                remove.executeUpdate();
                for (var draft : drafts.entrySet()) {
                    add.setString(1, draft.getValue());
                    add.setString(2, workspaceId);
                    add.setString(3, draft.getKey());
                    add.addBatch();
                }
                add.executeBatch();
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("保存话题草稿失败", ex);
        }
    }
}
