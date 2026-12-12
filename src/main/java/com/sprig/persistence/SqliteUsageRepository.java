package com.sprig.persistence;

import com.sprig.application.SprigException;
import com.sprig.application.UsageRepository;
import com.sprig.domain.CallUsage;
import com.sprig.domain.UsageSnapshot;
import com.sprig.domain.UsageTotals;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/** 按请求与调用序号记录用量，查询时在同一个 SQLite 快照中汇总。 */
public final class SqliteUsageRepository implements UsageRepository {
    private static final String UPSERT = """
            INSERT INTO model_usage (workspace_id, node_id, request_id, round, model, capacity,
                input_tokens, output_tokens, cached_tokens, latency_ms, tools, system_chars,
                tool_chars, message_chars, reference_chars)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(request_id, round) DO UPDATE SET
                input_tokens = COALESCE(excluded.input_tokens, input_tokens),
                output_tokens = COALESCE(excluded.output_tokens, output_tokens),
                cached_tokens = COALESCE(excluded.cached_tokens, cached_tokens),
                latency_ms = excluded.latency_ms, tools = excluded.tools
            """;
    private static final String TOTALS = """
            SELECT COUNT(*) AS calls, SUM(tools) AS tools,
                   SUM(input_tokens) AS input, SUM(output_tokens) AS output,
                   SUM(cached_tokens) FILTER (WHERE input_tokens IS NOT NULL) AS cached,
                   SUM(input_tokens) FILTER (WHERE cached_tokens IS NOT NULL) AS eligible,
                   SUM(latency_ms) AS latency
            FROM model_usage WHERE workspace_id = ?
            """;
    private static final String NODE = " AND node_id = ?";
    private static final String TURN = """
             AND request_id = (SELECT request_id FROM model_usage
                 WHERE workspace_id = ? AND node_id = ? ORDER BY seq DESC LIMIT 1)
            """;
    private final DatabaseManager db;

    public SqliteUsageRepository(DatabaseManager db) {
        this.db = Objects.requireNonNull(db);
    }

    @Override
    public void save(String workspace, String node, String request, CallUsage call) {
        try (Connection conn = db.openConnection(); var stmt = conn.prepareStatement(UPSERT)) {
            stmt.setString(1, workspace);
            stmt.setString(2, node);
            stmt.setString(3, request);
            stmt.setInt(4, call.round());
            stmt.setString(5, call.model());
            stmt.setInt(6, call.capacity());
            stmt.setObject(7, call.input());
            stmt.setObject(8, call.output());
            stmt.setObject(9, call.cached());
            stmt.setLong(10, call.latencyMs());
            stmt.setInt(11, call.tools());
            stmt.setInt(12, call.systemChars());
            stmt.setInt(13, call.toolChars());
            stmt.setInt(14, call.messageChars());
            stmt.setInt(15, call.referenceChars());
            stmt.executeUpdate();
        } catch (SQLException ex) {
            throw new SprigException("保存模型调用用量失败", ex);
        }
    }

    @Override
    public UsageSnapshot load(String workspace, String node) {
        try (Connection conn = db.openConnection()) {
            conn.setAutoCommit(false);
            try {
                UsageSnapshot snapshot = new UsageSnapshot(
                        totals(conn, TOTALS + NODE, workspace, node),
                        totals(conn, TOTALS, workspace),
                        totals(conn, TOTALS + NODE + TURN, workspace, node, workspace, node),
                        lastMeasured(conn, workspace, node));
                conn.commit();
                return snapshot;
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("读取模型调用用量失败", ex);
        }
    }

    private static UsageTotals totals(Connection conn, String sql, String... keys) throws SQLException {
        try (var stmt = conn.prepareStatement(sql)) {
            for (int i = 0; i < keys.length; i++) stmt.setString(i + 1, keys[i]);
            try (ResultSet rs = stmt.executeQuery()) {
                rs.next();
                return new UsageTotals(rs.getLong("calls"), rs.getLong("tools"),
                        nullableLong(rs, "input"), nullableLong(rs, "output"),
                        nullableLong(rs, "cached"), rs.getLong("eligible"), rs.getLong("latency"));
            }
        }
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static CallUsage lastMeasured(Connection conn, String workspace, String node) throws SQLException {
        String sql = """
                SELECT * FROM model_usage WHERE workspace_id = ? AND node_id = ?
                    AND input_tokens IS NOT NULL ORDER BY seq DESC LIMIT 1
                """;
        try (var stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, workspace);
            stmt.setString(2, node);
            try (ResultSet rs = stmt.executeQuery()) {
                if (!rs.next()) return null;
                return new CallUsage(rs.getInt("round"), rs.getString("model"), rs.getInt("capacity"),
                        rs.getInt("input_tokens"), (Integer) rs.getObject("output_tokens"),
                        (Integer) rs.getObject("cached_tokens"), rs.getLong("latency_ms"),
                        rs.getInt("tools"), rs.getInt("system_chars"), rs.getInt("tool_chars"),
                        rs.getInt("message_chars"), rs.getInt("reference_chars"));
            }
        }
    }
}
