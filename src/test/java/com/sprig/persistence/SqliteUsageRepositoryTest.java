package com.sprig.persistence;

import com.sprig.domain.CallUsage;
import com.sprig.domain.UsageTotals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 验证不同范围的累计、调用补记与历史用量的生命周期。 */
class SqliteUsageRepositoryTest {
    private DatabaseManager db;
    private SqliteUsageRepository usage;

    @BeforeEach
    void setUp(@TempDir Path dir) throws SQLException {
        db = new DatabaseManager(dir.resolve("usage.db"));
        db.initializeSchema();
        usage = new SqliteUsageRepository(db);
        try (var conn = db.openConnection(); var stmt = conn.createStatement()) {
            stmt.execute("INSERT INTO workspaces VALUES ('w','W','w','t','t'), ('v','V','v','t','t')");
            stmt.execute("""
                    INSERT INTO nodes (id, workspace_id, title, dir_rel_path, created_at, updated_at)
                    VALUES ('a','w','A','a','t','t'), ('b','w','B','b','t','t')
                    """);
        }
    }

    @Test
    void aggregatesMeasuredCallsAcrossRoundsAndNodesAfterRestart() {
        usage.save("w", "a", "first", call(1, 100, null, 0));
        usage.save("w", "a", "next", call(1, 200, 100, 0));
        usage.save("w", "a", "next", call(1, 200, 100, 2));
        var last = call(2, 800, 720, 0);
        usage.save("w", "a", "next", last);
        usage.save("w", "b", "other", call(1, 50, 0, 0));
        db.initializeSchema();
        var snapshot = new SqliteUsageRepository(db).load("w", "a");
        assertEquals(new UsageTotals(3, 2, 1100L, 30L, 820L, 1000, 300), snapshot.node());
        assertEquals(new UsageTotals(4, 2, 1150L, 40L, 820L, 1050, 400), snapshot.workspace());
        assertEquals(new UsageTotals(2, 2, 1000L, 20L, 820L, 1000, 200), snapshot.turn());
        assertEquals(last, snapshot.last());
        assertEquals(0, usage.load("v", "a").workspace().calls());
    }

    @Test
    void missingUsageDoesNotEraseLastMeasurementOrImplyZero() {
        assertNull(usage.load("w", "a").last());
        var measured = call(1, 0, null, 0);
        usage.save("w", "a", "measured", measured);
        usage.save("w", "a", "cancelled", new CallUsage(1, "model", 0, null, null, null,
                10, 0, 0, 0, 0, 0));
        var snapshot = usage.load("w", "a");
        assertEquals(measured, snapshot.last());
        assertEquals(new UsageTotals(1, 0, null, null, null, 0, 10), snapshot.turn());
    }

    @Test
    void onlyWorkspaceDeletionRemovesUsage() throws SQLException {
        usage.save("w", "a", "first", call(1, 100, 50, 0));
        try (var conn = db.openConnection(); var stmt = conn.createStatement()) {
            stmt.execute("DELETE FROM nodes WHERE id = 'a'");
            assertEquals(1, usage.load("w", "b").workspace().calls());
            stmt.execute("DELETE FROM workspaces WHERE id = 'w'");
            assertEquals(0, usage.load("w", "b").workspace().calls());
        }
    }

    private static CallUsage call(int round, int input, Integer cached, int tools) {
        return new CallUsage(round, "model", 4096, input, 10, cached, 100, tools, 11, 12, 13, 14);
    }
}
