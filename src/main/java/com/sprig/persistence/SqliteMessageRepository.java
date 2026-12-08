package com.sprig.persistence;

import com.sprig.application.MessageRepository;
import com.sprig.application.SprigException;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ChatRequestRecord;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;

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
 * 基于 SQLite 的对话消息与请求状态仓储实现。
 */
public final class SqliteMessageRepository implements MessageRepository {

    private final DatabaseManager databaseManager;

    public SqliteMessageRepository(DatabaseManager databaseManager) {
        this.databaseManager = Objects.requireNonNull(databaseManager, "databaseManager must not be null");
    }

    @Override
    public List<ChatMessage> findByNodeId(String nodeId) {
        String sql = """
                SELECT id, node_id, request_id, role, content, status, error_message, created_at
                FROM chat_messages
                WHERE node_id = ?
                ORDER BY seq ASC
                """;
        List<ChatMessage> list = new ArrayList<>();
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, nodeId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    list.add(mapMessage(rs));
                }
            }
            return list;
        } catch (SQLException ex) {
            throw new SprigException("读取节点对话历史失败: " + nodeId, ex);
        }
    }

    @Override
    public Optional<ChatMessage> findMessageById(String messageId) {
        String sql = """
                SELECT id, node_id, request_id, role, content, status, error_message, created_at
                FROM chat_messages WHERE id = ?
                """;
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, messageId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapMessage(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new SprigException("查询消息失败: " + messageId, ex);
        }
    }

    @Override
    public Optional<ChatRequestRecord> findRequestById(String requestId) {
        String sql = """
                SELECT id, workspace_id, node_id, user_message_id, assistant_message_id,
                       status, error_message, created_at, updated_at
                FROM chat_requests WHERE id = ?
                """;
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, requestId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? Optional.of(mapRequest(rs)) : Optional.empty();
            }
        } catch (SQLException ex) {
            throw new SprigException("查询请求记录失败: " + requestId, ex);
        }
    }

    @Override
    public void createPendingTurn(
            ChatMessage userMessage,
            ChatMessage assistantPlaceholder,
            ChatRequestRecord requestRecord) {
        String nextSeqSql = "SELECT COALESCE(MAX(seq), 0) FROM chat_messages WHERE node_id = ?";
        String insertMsg = """
                INSERT INTO chat_messages(id, node_id, request_id, role, content, status, error_message, seq, created_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        String insertReq = """
                INSERT INTO chat_requests(id, workspace_id, node_id, user_message_id, assistant_message_id,
                                          status, error_message, created_at, updated_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try {
                long baseSeq;
                try (PreparedStatement seqStmt = conn.prepareStatement(nextSeqSql)) {
                    seqStmt.setString(1, userMessage.nodeId());
                    try (ResultSet rs = seqStmt.executeQuery()) {
                        baseSeq = rs.next() ? rs.getLong(1) : 0L;
                    }
                }
                try (PreparedStatement msgStmt = conn.prepareStatement(insertMsg)) {
                    bindMessage(msgStmt, userMessage, baseSeq + 1);
                    msgStmt.executeUpdate();
                    bindMessage(msgStmt, assistantPlaceholder, baseSeq + 2);
                    msgStmt.executeUpdate();
                }
                try (PreparedStatement reqStmt = conn.prepareStatement(insertReq)) {
                    reqStmt.setString(1, requestRecord.id());
                    reqStmt.setString(2, requestRecord.workspaceId());
                    reqStmt.setString(3, requestRecord.nodeId());
                    reqStmt.setString(4, requestRecord.userMessageId());
                    reqStmt.setString(5, requestRecord.assistantMessageId());
                    reqStmt.setString(6, requestRecord.status().name());
                    reqStmt.setString(7, requestRecord.errorMessage());
                    reqStmt.setString(8, requestRecord.createdAt().toString());
                    reqStmt.setString(9, requestRecord.updatedAt().toString());
                    reqStmt.executeUpdate();
                }
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("持久化待处理对话轮次失败", ex);
        }
    }

    @Override
    public void prepareRetryTurn(String requestId, String assistantMessageId, RequestStatus status) {
        updateRequestAndAssistant(requestId, assistantMessageId, "", status, null);
    }

    @Override
    public void updateRequestAndAssistant(
            String requestId,
            String assistantMessageId,
            String content,
            RequestStatus status,
            String errorMessage) {
        String updateMsg = "UPDATE chat_messages SET content = ?, status = ?, error_message = ? WHERE id = ?";
        String updateReq = "UPDATE chat_requests SET status = ?, error_message = ?, updated_at = ? WHERE id = ?";
        String now = Instant.now().toString();
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement msgStmt = conn.prepareStatement(updateMsg);
                 PreparedStatement reqStmt = conn.prepareStatement(updateReq)) {
                msgStmt.setString(1, content == null ? "" : content);
                msgStmt.setString(2, status.name());
                msgStmt.setString(3, errorMessage);
                msgStmt.setString(4, assistantMessageId);
                msgStmt.executeUpdate();

                reqStmt.setString(1, status.name());
                reqStmt.setString(2, errorMessage);
                reqStmt.setString(3, now);
                reqStmt.setString(4, requestId);
                reqStmt.executeUpdate();

                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("更新请求终态失败: " + requestId, ex);
        }
    }

    @Override
    public int recoverInterruptedRequests() {
        String updateReqs = """
                UPDATE chat_requests
                SET status = ?, error_message = COALESCE(error_message, ?), updated_at = ?
                WHERE status IN (?, ?)
                """;
        String updateMsgs = """
                UPDATE chat_messages
                SET status = ?, error_message = COALESCE(error_message, ?)
                WHERE status IN (?, ?) AND role = ?
                """;
        String now = Instant.now().toString();
        String note = "应用重启导致上一轮请求未完成，可手动重试";
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement reqStmt = conn.prepareStatement(updateReqs);
                 PreparedStatement msgStmt = conn.prepareStatement(updateMsgs)) {
                reqStmt.setString(1, RequestStatus.INTERRUPTED.name());
                reqStmt.setString(2, note);
                reqStmt.setString(3, now);
                reqStmt.setString(4, RequestStatus.PENDING.name());
                reqStmt.setString(5, RequestStatus.STREAMING.name());
                int affected = reqStmt.executeUpdate();

                msgStmt.setString(1, RequestStatus.INTERRUPTED.name());
                msgStmt.setString(2, note);
                msgStmt.setString(3, RequestStatus.PENDING.name());
                msgStmt.setString(4, RequestStatus.STREAMING.name());
                msgStmt.setString(5, MessageRole.ASSISTANT.name());
                msgStmt.executeUpdate();

                conn.commit();
                return affected;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("恢复未完成请求状态失败", ex);
        }
    }

    @Override
    public void copyMessagesBefore(String sourceNodeId, String targetNodeId, String stopBeforeMessageId) {
        List<ChatMessage> sourceMessages = findByNodeId(sourceNodeId);
        List<ChatMessage> toCopy = new ArrayList<>();
        for (ChatMessage msg : sourceMessages) {
            if (msg.id().equals(stopBeforeMessageId)) {
                break;
            }
            if (msg.role() == MessageRole.USER || (msg.role() == MessageRole.ASSISTANT && !msg.content().isBlank())) {
                toCopy.add(msg);
            }
        }
        if (toCopy.isEmpty()) {
            return;
        }
        String insertMsg = """
                INSERT INTO chat_messages(id, node_id, request_id, role, content, status, error_message, seq, created_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = databaseManager.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement stmt = conn.prepareStatement(insertMsg)) {
                long seq = 1;
                for (ChatMessage msg : toCopy) {
                    ChatMessage cloned = new ChatMessage(
                            "msg-" + java.util.UUID.randomUUID(),
                            targetNodeId,
                            null,
                            msg.role(),
                            msg.content(),
                            RequestStatus.COMPLETED,
                            null,
                            msg.createdAt());
                    bindMessage(stmt, cloned, seq++);
                    stmt.addBatch();
                }
                stmt.executeBatch();
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("复制分叉前历史消息失败", ex);
        }
    }

    private static void bindMessage(PreparedStatement stmt, ChatMessage msg, long seq) throws SQLException {
        stmt.setString(1, msg.id());
        stmt.setString(2, msg.nodeId());
        stmt.setString(3, msg.requestId());
        stmt.setString(4, msg.role().name());
        stmt.setString(5, msg.content());
        stmt.setString(6, msg.status().name());
        stmt.setString(7, msg.errorMessage());
        stmt.setLong(8, seq);
        stmt.setString(9, msg.createdAt().toString());
    }

    private static ChatMessage mapMessage(ResultSet rs) throws SQLException {
        return new ChatMessage(
                rs.getString("id"),
                rs.getString("node_id"),
                rs.getString("request_id"),
                MessageRole.valueOf(rs.getString("role")),
                rs.getString("content"),
                RequestStatus.valueOf(rs.getString("status")),
                rs.getString("error_message"),
                Instant.parse(rs.getString("created_at"))
        );
    }

    private static ChatRequestRecord mapRequest(ResultSet rs) throws SQLException {
        return new ChatRequestRecord(
                rs.getString("id"),
                rs.getString("workspace_id"),
                rs.getString("node_id"),
                rs.getString("user_message_id"),
                rs.getString("assistant_message_id"),
                RequestStatus.valueOf(rs.getString("status")),
                rs.getString("error_message"),
                Instant.parse(rs.getString("created_at")),
                Instant.parse(rs.getString("updated_at"))
        );
    }
}
