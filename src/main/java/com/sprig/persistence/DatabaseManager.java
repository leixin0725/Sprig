package com.sprig.persistence;

import com.sprig.application.SprigException;
import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;

/**
 * SQLite 数据库连接与结构初始化管理器。
 */
public final class DatabaseManager {

    private final String jdbcUrl;
    private final SQLiteConfig sqliteConfig;

    public DatabaseManager(Path dbPath) {
        Objects.requireNonNull(dbPath, "dbPath must not be null");
        Path parent = dbPath.toAbsolutePath().getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException ex) {
                throw new SprigException("无法创建数据库目录: " + parent, ex);
            }
        }
        this.jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
        this.sqliteConfig = new SQLiteConfig();
        this.sqliteConfig.enforceForeignKeys(true);
        this.sqliteConfig.setBusyTimeout(5000);
    }

    public Connection openConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, sqliteConfig.toProperties());
    }

    public void initializeSchema() {
        try (Connection conn = openConnection(); Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA journal_mode = WAL;");
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS workspaces (
                        id TEXT PRIMARY KEY NOT NULL,
                        name TEXT NOT NULL,
                        root_rel_path TEXT NOT NULL,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS model_profiles (
                        id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, provider TEXT NOT NULL,
                        base_url TEXT NOT NULL, model_id TEXT NOT NULL, api_key TEXT NOT NULL,
                        context_window INTEGER NOT NULL
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS workspace_models (
                        workspace_id TEXT PRIMARY KEY REFERENCES workspaces(id) ON DELETE CASCADE,
                        profile_id TEXT NOT NULL REFERENCES model_profiles(id) ON DELETE CASCADE
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS nodes (
                        id TEXT PRIMARY KEY NOT NULL,
                        workspace_id TEXT NOT NULL,
                        parent_id TEXT,
                        title TEXT NOT NULL,
                        dir_rel_path TEXT NOT NULL,
                        fork_source_message_id TEXT,
                        fork_intent TEXT,
                        fork_kind TEXT,
                        archived INTEGER NOT NULL DEFAULT 0,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL,
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
                        FOREIGN KEY (parent_id) REFERENCES nodes(id) ON DELETE CASCADE
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS chat_messages (
                        id TEXT PRIMARY KEY NOT NULL,
                        node_id TEXT NOT NULL,
                        request_id TEXT,
                        role TEXT NOT NULL,
                        content TEXT NOT NULL,
                        status TEXT NOT NULL,
                        error_message TEXT,
                        seq INTEGER NOT NULL,
                        created_at TEXT NOT NULL,
                        FOREIGN KEY (node_id) REFERENCES nodes(id) ON DELETE CASCADE
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS chat_requests (
                        id TEXT PRIMARY KEY NOT NULL,
                        workspace_id TEXT NOT NULL,
                        node_id TEXT NOT NULL,
                        user_message_id TEXT NOT NULL,
                        assistant_message_id TEXT NOT NULL,
                        status TEXT NOT NULL,
                        error_message TEXT,
                        created_at TEXT NOT NULL,
                        updated_at TEXT NOT NULL,
                        FOREIGN KEY (workspace_id) REFERENCES workspaces(id) ON DELETE CASCADE,
                        FOREIGN KEY (node_id) REFERENCES nodes(id) ON DELETE CASCADE,
                        FOREIGN KEY (user_message_id) REFERENCES chat_messages(id) ON DELETE CASCADE,
                        FOREIGN KEY (assistant_message_id) REFERENCES chat_messages(id) ON DELETE CASCADE
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS message_files (
                        message_id TEXT NOT NULL REFERENCES chat_messages(id) ON DELETE CASCADE,
                        path TEXT NOT NULL,
                        PRIMARY KEY(message_id, path)
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS node_references (
                        id TEXT PRIMARY KEY NOT NULL,
                        node_id TEXT NOT NULL,
                        target_type TEXT NOT NULL,
                        target_ref TEXT NOT NULL,
                        display_label TEXT NOT NULL,
                        created_at TEXT NOT NULL,
                        FOREIGN KEY (node_id) REFERENCES nodes(id) ON DELETE CASCADE
                    );
                    """);
            stmt.execute("""
                    CREATE TABLE IF NOT EXISTS app_settings (
                        key TEXT PRIMARY KEY NOT NULL,
                        value TEXT NOT NULL
                    );
                    """);
            // 旧档位按 110% 新基准折算到最近档位，旧默认值随新默认值升级。
            stmt.execute("""
                    UPDATE app_settings SET key = 'ui.zoom_percent.v2',
                        value = CASE value
                            WHEN '80' THEN '80' WHEN '90' THEN '80'
                            WHEN '125' THEN '110' WHEN '150' THEN '125'
                            ELSE '100' END
                    WHERE key = 'ui.zoom_percent'
                      AND NOT EXISTS (SELECT 1 FROM app_settings WHERE key = 'ui.zoom_percent.v2')
                    """);
            ensureForkKind(stmt);
            ensureSourceColumns(stmt);
            ensureModelProfileColumns(stmt);
            createChatEvents(stmt);
            createModelUsage(stmt);
            createMessageFileMetadata(stmt);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_nodes_workspace ON nodes(workspace_id);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_messages_node_seq ON chat_messages(node_id, seq);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_requests_node_status ON chat_requests(node_id, status);");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_references_node ON node_references(node_id);");
        } catch (SQLException ex) {
            throw new SprigException("初始化数据库表结构失败", ex);
        }
    }

    private static void createModelUsage(Statement stmt) throws SQLException {
        // 节点和请求可能被删除，已发生的用量只随工作区清除。
        stmt.execute("""
                CREATE TABLE IF NOT EXISTS model_usage (
                    seq INTEGER PRIMARY KEY,
                    workspace_id TEXT NOT NULL REFERENCES workspaces(id) ON DELETE CASCADE,
                    node_id TEXT NOT NULL,
                    request_id TEXT NOT NULL,
                    round INTEGER NOT NULL,
                    model TEXT NOT NULL,
                    capacity INTEGER NOT NULL,
                    input_tokens INTEGER,
                    output_tokens INTEGER,
                    cached_tokens INTEGER,
                    latency_ms INTEGER NOT NULL,
                    tools INTEGER NOT NULL,
                    system_chars INTEGER NOT NULL,
                    tool_chars INTEGER NOT NULL,
                    message_chars INTEGER NOT NULL,
                    reference_chars INTEGER NOT NULL,
                    UNIQUE(request_id, round)
                )
                """);
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_usage_node ON model_usage(workspace_id, node_id, seq)");
    }

    private static void ensureForkKind(Statement stmt) throws SQLException {
        try (var columns = stmt.executeQuery("PRAGMA table_info(nodes)")) {
            while (columns.next()) {
                if ("fork_kind".equals(columns.getString("name"))) {
                    return;
                }
            }
        }
        stmt.execute("ALTER TABLE nodes ADD COLUMN fork_kind TEXT");
    }

    /** 固定文件引用保存来源定位、短摘录与版本快照；旧库按列补齐。 */
    private static void ensureSourceColumns(Statement stmt) throws SQLException {
        java.util.Set<String> columns = new java.util.HashSet<>();
        try (var rows = stmt.executeQuery("PRAGMA table_info(node_references)")) {
            while (rows.next()) {
                columns.add(rows.getString("name"));
            }
        }
        if (!columns.contains("source_location")) {
            stmt.execute("ALTER TABLE node_references ADD COLUMN source_location TEXT NOT NULL DEFAULT ''");
        }
        if (!columns.contains("excerpt")) {
            stmt.execute("ALTER TABLE node_references ADD COLUMN excerpt TEXT NOT NULL DEFAULT ''");
        }
        if (!columns.contains("version_sha256")) {
            stmt.execute("ALTER TABLE node_references ADD COLUMN version_sha256 TEXT NOT NULL DEFAULT ''");
        }
        if (!columns.contains("version_modified_ms")) {
            stmt.execute("ALTER TABLE node_references ADD COLUMN version_modified_ms INTEGER NOT NULL DEFAULT 0");
        }
        if (!columns.contains("version_size_bytes")) {
            stmt.execute("ALTER TABLE node_references ADD COLUMN version_size_bytes INTEGER NOT NULL DEFAULT 0");
        }
    }

    private static void ensureModelProfileColumns(Statement stmt) throws SQLException {
        boolean hasVision = false;
        boolean hasToolRounds = false;
        try (var columns = stmt.executeQuery("PRAGMA table_info(model_profiles)")) {
            while (columns.next()) {
                String name = columns.getString("name");
                hasVision |= "vision_capable".equals(name);
                hasToolRounds |= "max_tool_rounds".equals(name);
            }
        }
        // 旧配置的视觉能力留空，继续按模型名自动判断。
        if (!hasVision) stmt.execute("ALTER TABLE model_profiles ADD COLUMN vision_capable INTEGER");
        if (!hasToolRounds) {
            stmt.execute("ALTER TABLE model_profiles ADD COLUMN max_tool_rounds INTEGER NOT NULL DEFAULT "
                    + com.sprig.domain.AppSettings.DEFAULT_MAX_TOOL_ROUNDS);
        }
    }

    /** 消息来源快照独立于 message_files，继续保留旧消息的纯路径兼容。 */
    private static void createMessageFileMetadata(Statement stmt) throws SQLException {
        stmt.execute("""
                CREATE TABLE IF NOT EXISTS message_file_metadata (
                    message_id TEXT NOT NULL REFERENCES chat_messages(id) ON DELETE CASCADE,
                    path TEXT NOT NULL,
                    source_location TEXT NOT NULL DEFAULT '',
                    excerpt TEXT NOT NULL DEFAULT '',
                    version_sha256 TEXT NOT NULL DEFAULT '',
                    version_modified_ms INTEGER NOT NULL DEFAULT 0,
                    version_size_bytes INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY(message_id, path)
                )
                """);
    }

    private static void createChatEvents(Statement stmt) throws SQLException {
        stmt.execute("""
                CREATE TABLE IF NOT EXISTS chat_events (
                    seq INTEGER PRIMARY KEY,
                    message_id TEXT NOT NULL REFERENCES chat_messages(id) ON DELETE CASCADE,
                    text_offset INTEGER NOT NULL,
                    tool_name TEXT,
                    arguments_preview TEXT,
                    result_preview TEXT,
                    success INTEGER,
                    suggestion_id TEXT UNIQUE,
                    title TEXT,
                    intent TEXT,
                    reason TEXT,
                    decision TEXT,
                    created_node_id TEXT
                )
                """);
        stmt.execute("CREATE INDEX IF NOT EXISTS idx_events_message ON chat_events(message_id, seq)");
    }
}
