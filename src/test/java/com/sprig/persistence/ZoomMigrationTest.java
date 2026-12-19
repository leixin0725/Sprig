package com.sprig.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 验证旧缩放档位只换算一次。 */
class ZoomMigrationTest {
    @Test
    void migratesLegacyZoomOnce(@TempDir Path dir) throws SQLException {
        for (var pair : Map.of(80, 80, 90, 80, 100, 100, 110, 100, 125, 110, 150, 125).entrySet()) {
            var db = new DatabaseManager(dir.resolve(pair.getKey() + ".db"));
            db.initializeSchema();
            var settings = new SqliteSettingsRepository(db);
            assertEquals(100, settings.load().appearance().zoomPercent());
            try (var conn = db.openConnection();
                 var stmt = conn.prepareStatement("INSERT INTO app_settings VALUES ('ui.zoom_percent', ?)")) {
                stmt.setInt(1, pair.getKey());
                stmt.executeUpdate();
            }
            db.initializeSchema();
            assertEquals(pair.getValue(), settings.load().appearance().zoomPercent());
            db.initializeSchema();
            assertEquals(pair.getValue(), settings.load().appearance().zoomPercent());
        }
    }
}
