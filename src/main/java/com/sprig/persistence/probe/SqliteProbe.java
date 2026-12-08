package com.sprig.persistence.probe;

import org.sqlite.SQLiteConfig;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 阶段 00 SQLite 存储边界探针：验证外键约束、短事务回滚与中文短词 instr 匹配。
 */
public final class SqliteProbe {

    private final String jdbcUrl;

    public SqliteProbe(Path dbPath) {
        Objects.requireNonNull(dbPath, "dbPath must not be null");
        this.jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
    }

    public Connection openConnection() throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(5000);
        return DriverManager.getConnection(jdbcUrl, config.toProperties());
    }

    public void initSchema() throws SQLException {
        try (Connection conn = openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS workspaces (
                        id TEXT PRIMARY KEY NOT NULL,
                        name TEXT NOT NULL
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS nodes (
                        id TEXT PRIMARY KEY NOT NULL,
                        workspace_id TEXT NOT NULL,
                        title TEXT NOT NULL,
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS messages (
                        id TEXT PRIMARY KEY NOT NULL,
                        node_id TEXT NOT NULL,
                        content TEXT NOT NULL,
                        FOREIGN KEY (node_id) REFERENCES nodes(id) ON DELETE CASCADE
                    );
                    """);
        }
    }

    public void insertWorkspaceAndNode(String workspaceId, String workspaceName, String nodeId, String nodeTitle)
            throws SQLException {
        try (Connection conn = openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement wsStmt = conn.prepareStatement("INSERT INTO workspaces(id, name) VALUES(?, ?)");
                 PreparedStatement nodeStmt = conn.prepareStatement("INSERT INTO nodes(id, workspace_id, title) VALUES(?, ?, ?)")) {
                wsStmt.setString(1, workspaceId);
                wsStmt.setString(2, workspaceName);
                wsStmt.executeUpdate();

                nodeStmt.setString(1, nodeId);
                nodeStmt.setString(2, workspaceId);
                nodeStmt.setString(3, nodeTitle);
                nodeStmt.executeUpdate();

                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }

    public void insertMessage(String messageId, String nodeId, String content) throws SQLException {
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement("INSERT INTO messages(id, node_id, content) VALUES(?, ?, ?)")) {
            stmt.setString(1, messageId);
            stmt.setString(2, nodeId);
            stmt.setString(3, content);
            stmt.executeUpdate();
        }
    }

    public List<String> searchMessagesBySubstring(String keyword) throws SQLException {
        Objects.requireNonNull(keyword, "keyword must not be null");
        List<String> results = new ArrayList<>();
        try (Connection conn = openConnection();
             PreparedStatement stmt = conn.prepareStatement(
                     "SELECT content FROM messages WHERE instr(content, ?) > 0 ORDER BY id")) {
            stmt.setString(1, keyword);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    results.add(rs.getString("content"));
                }
            }
        }
        return results;
    }

    public int countWorkspaces() throws SQLException {
        try (Connection conn = openConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) AS cnt FROM workspaces")) {
            return rs.next() ? rs.getInt("cnt") : 0;
        }
    }
}
