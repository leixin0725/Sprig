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
                    CREATE TABLE IF NOT EXISTS file_identities (
                        workspace_id TEXT NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                        path TEXT NOT NULL, identity TEXT NOT NULL, PRIMARY KEY(workspace_id, path)
                    )
                    """);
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

    @Override
    public Map<String, String> identities(String workspace) {
        try (var c = db.openConnection(); var q = c.prepareStatement(
                "SELECT path, identity FROM file_identities WHERE workspace_id=?")) {
            q.setString(1, workspace);
            Map<String, String> keys = new HashMap<>();
            try (var rows = q.executeQuery()) {
                while (rows.next()) keys.put(rows.getString(1), rows.getString(2));
            }
            return keys;
        } catch (SQLException ex) {
            throw new SprigException("读取文件标识失败", ex);
        }
    }

    @Override
    public void syncFiles(String ws, Map<String, String> keys, Map<String, String> moves,
                          String layout, Map<String, String> drafts) {
        try (var c = db.openConnection()) {
            c.setAutoCommit(false);
            try {
                update(c, "DELETE FROM file_identities WHERE workspace_id=?", ws);
                try (var insert = c.prepareStatement("INSERT INTO file_identities VALUES(?,?,?)")) {
                    for (var entry : keys.entrySet()) {
                        insert.setString(1, ws);
                        insert.setString(2, entry.getKey());
                        insert.setString(3, entry.getValue());
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
                for (var move : moves.entrySet()) relink(c, ws, move.getKey(), move.getValue());
                if (layout != null) update(c, "UPDATE workbench_layout SET value=? WHERE workspace_id=?", layout, ws);
                for (var draft : drafts.entrySet()) {
                    update(c, "UPDATE workbench_drafts SET value=? WHERE node_id=?", draft.getValue(), draft.getKey());
                }
                c.commit();
            } catch (SQLException ex) {
                c.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("文件引用更新失败", ex);
        }
    }

    private void relink(Connection c, String ws, String from, String to) throws SQLException {
        update(c, """
                UPDATE node_references SET target_ref=?, display_label=?
                WHERE target_type='FILE' AND target_ref=? AND node_id IN
                (SELECT id FROM nodes WHERE workspace_id=?)
                """, to, to, from, ws);
        update(c, """
                UPDATE OR REPLACE message_files SET path=? WHERE path=? AND message_id IN
                (SELECT m.id FROM chat_messages m JOIN nodes n ON n.id=m.node_id WHERE n.workspace_id=?)
                """, to, from, ws);
        update(c, """
                UPDATE OR REPLACE message_file_metadata SET path=? WHERE path=? AND message_id IN
                (SELECT m.id FROM chat_messages m JOIN nodes n ON n.id=m.node_id WHERE n.workspace_id=?)
                """, to, from, ws);
    }

    private void update(Connection c, String sql, String... values) throws SQLException {
        try (var stmt = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) stmt.setString(i + 1, values[i]);
            stmt.executeUpdate();
        }
    }
}
