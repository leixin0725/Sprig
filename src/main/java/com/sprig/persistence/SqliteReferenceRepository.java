package com.sprig.persistence;

import com.sprig.application.ReferenceRepository;
import com.sprig.application.SprigException;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 基于 SQLite 的节点固定引用仓储实现。
 */
public final class SqliteReferenceRepository implements ReferenceRepository {

    private final DatabaseManager databaseManager;

    public SqliteReferenceRepository(DatabaseManager databaseManager) {
        this.databaseManager = Objects.requireNonNull(databaseManager, "databaseManager must not be null");
    }

    @Override
    public void insert(ContextReference reference) {
        try (Connection conn = databaseManager.openConnection()) {
            insert(conn, reference);
        } catch (SQLException ex) {
            throw new SprigException("保存节点引用失败", ex);
        }
    }

    static void insert(Connection conn, ContextReference reference) throws SQLException {
        String sql = """
                INSERT INTO node_references(id, node_id, target_type, target_ref, display_label, created_at)
                VALUES(?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, reference.id());
            stmt.setString(2, reference.nodeId());
            stmt.setString(3, reference.targetType().name());
            stmt.setString(4, reference.targetRef());
            stmt.setString(5, reference.displayLabel());
            stmt.setString(6, reference.createdAt().toString());
            stmt.executeUpdate();
        }
    }

    @Override
    public List<ContextReference> findByNodeId(String nodeId) {
        String sql = """
                SELECT id, node_id, target_type, target_ref, display_label, created_at
                FROM node_references WHERE node_id = ? ORDER BY created_at ASC
                """;
        List<ContextReference> list = new ArrayList<>();
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, nodeId);
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    list.add(new ContextReference(
                            rs.getString("id"),
                            rs.getString("node_id"),
                            ReferenceTargetType.valueOf(rs.getString("target_type")),
                            rs.getString("target_ref"),
                            rs.getString("display_label"),
                            ReferenceScope.PINNED,
                            Instant.parse(rs.getString("created_at"))));
                }
            }
            return list;
        } catch (SQLException ex) {
            throw new SprigException("查询节点引用失败: " + nodeId, ex);
        }
    }

    @Override
    public void deleteById(String referenceId) {
        String sql = "DELETE FROM node_references WHERE id = ?";
        try (Connection conn = databaseManager.openConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, referenceId);
            stmt.executeUpdate();
        } catch (SQLException ex) {
            throw new SprigException("解除节点引用失败: " + referenceId, ex);
        }
    }
}
