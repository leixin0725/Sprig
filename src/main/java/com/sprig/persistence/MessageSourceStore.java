package com.sprig.persistence;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageFileSource;
import com.sprig.domain.ReferenceTargetType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 消息文件来源及版本快照的持久化：路径存于 message_files，定位/摘录/版本存于 message_file_metadata。
 * 与消息正文、请求状态仓储分离，避免主仓储继续膨胀，也便于分叉复制时整体保留来源。
 */
final class MessageSourceStore {

    private MessageSourceStore() {
    }

    static List<String> fileSources(Connection conn, String nodeId) throws SQLException {
        String sql = """
                SELECT path FROM message_files JOIN chat_messages ON message_id = id
                WHERE node_id = ? GROUP BY path ORDER BY MAX(seq) DESC, path
                """;
        try (PreparedStatement query = conn.prepareStatement(sql)) {
            query.setString(1, nodeId);
            List<String> result = new ArrayList<>();
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    result.add(rows.getString(1));
                }
            }
            return result;
        }
    }

    static List<MessageFileSource> fileSourceDetails(Connection conn, String nodeId) throws SQLException {
        String sql = """
                SELECT mf.message_id, mf.path,
                       COALESCE(md.source_location, ''), COALESCE(md.excerpt, ''),
                       COALESCE(md.version_sha256, ''), COALESCE(md.version_modified_ms, 0),
                       COALESCE(md.version_size_bytes, 0)
                FROM message_files mf
                JOIN chat_messages m ON mf.message_id = m.id
                LEFT JOIN message_file_metadata md ON md.message_id = mf.message_id AND md.path = mf.path
                WHERE m.node_id = ?
                GROUP BY mf.path
                ORDER BY MAX(m.seq) DESC, mf.path
                """;
        try (PreparedStatement query = conn.prepareStatement(sql)) {
            query.setString(1, nodeId);
            List<MessageFileSource> result = new ArrayList<>();
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    result.add(new MessageFileSource(rows.getString(1), rows.getString(2), rows.getString(3),
                            rows.getString(4), rows.getString(5), rows.getLong(6), rows.getLong(7)));
                }
            }
            return result;
        }
    }

    /** 记录显式临时引用、固定文件引用及其快照；固定引用与旧格式保持兼容。 */
    static void recordFiles(Connection conn, ChatMessage user, List<String> paths,
                            List<ContextReference> references) throws SQLException {
        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT OR IGNORE INTO message_files(message_id, path) VALUES (?, ?)")) {
            for (String path : paths) {
                insert.setString(1, user.id());
                insert.setString(2, path);
                insert.addBatch();
            }
            insert.executeBatch();
        }
        try (PreparedStatement pinned = conn.prepareStatement("""
                INSERT OR IGNORE INTO message_files SELECT ?, target_ref FROM node_references
                WHERE node_id = ? AND target_type = 'FILE'
                """)) {
            pinned.setString(1, user.id());
            pinned.setString(2, user.nodeId());
            pinned.executeUpdate();
        }
        try (PreparedStatement copyPinned = conn.prepareStatement("""
                INSERT OR REPLACE INTO message_file_metadata(message_id, path, source_location, excerpt,
                    version_sha256, version_modified_ms, version_size_bytes)
                SELECT ?, target_ref, source_location, excerpt, version_sha256, version_modified_ms, version_size_bytes
                FROM node_references WHERE node_id = ? AND target_type = 'FILE'
                """)) {
            copyPinned.setString(1, user.id());
            copyPinned.setString(2, user.nodeId());
            copyPinned.executeUpdate();
        }
        if (references == null) {
            return;
        }
        try (PreparedStatement meta = conn.prepareStatement("""
                INSERT OR REPLACE INTO message_file_metadata(message_id, path, source_location, excerpt,
                    version_sha256, version_modified_ms, version_size_bytes)
                VALUES(?, ?, ?, ?, ?, ?, ?)
                """)) {
            Set<String> seen = new HashSet<>();
            for (ContextReference ref : references) {
                if (ref.targetType() != ReferenceTargetType.FILE || !ref.hasSourceSnapshot()
                        || !seen.add(ref.targetRef())) {
                    continue;
                }
                meta.setString(1, user.id());
                meta.setString(2, ref.targetRef());
                meta.setString(3, ref.sourceLocation());
                meta.setString(4, ref.excerpt());
                meta.setString(5, ref.versionSha256());
                meta.setLong(6, ref.versionModifiedMillis());
                meta.setLong(7, ref.versionSizeBytes());
                meta.addBatch();
            }
            meta.executeBatch();
        }
    }

    /** 建枝复制历史消息时同步复制来源快照，避免旧来源降级为无版本路径。 */
    static void copyMetadata(Connection conn, String targetMessageId, String sourceMessageId) throws SQLException {
        try (PreparedStatement meta = conn.prepareStatement("""
                INSERT OR REPLACE INTO message_file_metadata(message_id, path, source_location, excerpt,
                    version_sha256, version_modified_ms, version_size_bytes)
                SELECT ?, path, source_location, excerpt, version_sha256, version_modified_ms,
                    version_size_bytes FROM message_file_metadata WHERE message_id = ?
                """)) {
            meta.setString(1, targetMessageId);
            meta.setString(2, sourceMessageId);
            meta.executeUpdate();
        }
    }
}
