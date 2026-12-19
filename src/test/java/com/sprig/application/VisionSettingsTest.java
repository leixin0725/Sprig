package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelProviderPreset;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.SqliteSettingsRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VisionSettingsTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsExplicitVisionCapabilityPerProfileAndMigratesOldTables() throws Exception {
        Path dbPath = tempDir.resolve("vision.db");
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
             var stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE model_profiles (
                        id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, provider TEXT NOT NULL,
                        base_url TEXT NOT NULL, model_id TEXT NOT NULL, api_key TEXT NOT NULL,
                        context_window INTEGER NOT NULL
                    )
                    """);
            stmt.execute("INSERT INTO model_profiles VALUES('old','旧配置','OPENAI','https://old.invalid/v1','gpt-4o-mini','',0)");
            stmt.execute("CREATE TABLE app_settings (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)");
            stmt.execute("INSERT INTO app_settings VALUES('model.default_id','old')");
        }
        DatabaseManager db = new DatabaseManager(dbPath);
        db.initializeSchema();
        SettingsRepository repo = new SqliteSettingsRepository(db);
        ModelCatalog migrated = repo.loadCatalog();
        assertEquals(List.of("old"), migrated.profiles().stream().map(ModelCatalog.Profile::id).toList());
        assertNull(migrated.effective(null).settings().visionCapable());
        assertTrue(migrated.effective(null).settings().supportsVision(), "自动判断仍识别 gpt-4o-mini");

        SettingsService service = new SettingsService(repo);
        ModelCatalog current = service.catalog();
        AppSettings newDefault = current.effective(null).settings().withVision(true);
        String id = current.defaultId();
        service.updateSettings(new ModelCatalog(
                List.of(new ModelCatalog.Profile(id, "主配置", newDefault)), id, current.overrides()));
        AppSettings reloaded = new SettingsService(new SqliteSettingsRepository(db)).effective(null);
        assertEquals(Boolean.TRUE, reloaded.visionCapable());
        assertTrue(reloaded.supportsVision());

        service.updateSettings(service.catalog().effective(null).settings().withVision(false));
        assertFalse(new SettingsService(new SqliteSettingsRepository(db)).effective(null).supportsVision());
        service.updateSettings(service.catalog().effective(null).settings().withVision(null));
        assertNull(new SettingsService(new SqliteSettingsRepository(db)).effective(null).visionCapable());
    }

    @Test
    void explicitCapabilitySurvivesNormalizeForUnknownCustomEndpoint() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("custom.db"));
        db.initializeSchema();
        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));
        AppSettings custom = new AppSettings(ModelProviderPreset.CUSTOM, "https://example.invalid/v1",
                "acme-multimodal", "k", AppTheme.LIGHT, 100, 0, true);
        String id = service.catalog().defaultId();
        service.updateSettings(new ModelCatalog(
                List.of(new ModelCatalog.Profile(id, "自定义", custom)), id, service.catalog().overrides()));
        AppSettings reloaded = new SettingsService(new SqliteSettingsRepository(db)).effective(null);
        assertNotNull(reloaded.visionCapable());
        assertTrue(reloaded.supportsVision());
        assertEquals("acme-multimodal", reloaded.effectiveModelId());
    }
}
