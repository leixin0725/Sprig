package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;
import java.util.List;
import com.sprig.domain.ModelProviderPreset;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.SqliteSettingsRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SettingsServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsProviderApiKeyAndThemeAcrossReload() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();

        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));
        AppSettings initial = service.getSettings();
        assertEquals(ModelProviderPreset.DEEPSEEK, initial.provider());
        assertEquals(30, initial.maxToolRounds());
        assertEquals(AppTheme.LIGHT, initial.theme());

        AtomicReference<AppSettings> notified = new AtomicReference<>();
        service.addChangeListener(notified::set);

        AppSettings updated = new AppSettings(
                ModelProviderPreset.CUSTOM,
                "https://example.invalid/v1",
                "custom-model-1",
                "sk-test-local-only",
                AppTheme.DARK, 100, 0, null, 12
        );
        service.updateSettings(updated);

        assertEquals(updated, notified.get());

        SettingsService reloadedService = new SettingsService(new SqliteSettingsRepository(db));
        AppSettings reloaded = reloadedService.getSettings();
        assertEquals(ModelProviderPreset.CUSTOM, reloaded.provider());
        assertEquals("https://example.invalid/v1", reloaded.baseUrl());
        assertEquals("custom-model-1", reloaded.modelId());
        assertEquals("sk-test-local-only", reloaded.apiKey());
        assertEquals(AppTheme.DARK, reloaded.theme());
        assertEquals(12, reloaded.maxToolRounds());
    }

    @Test
    void resolvesKnownModelsAndPreservesWindowOverride() {
        assertEquals(1_000_000, AppSettings.defaults().contextWindowTokens());
        assertEquals(128_000, new AppSettings(ModelProviderPreset.OPENAI, "", "", "", AppTheme.LIGHT)
                .contextWindowTokens());
        assertEquals(0, new AppSettings(ModelProviderPreset.CUSTOM, "", "gpt-4o-mini", "", AppTheme.LIGHT)
                .contextWindowTokens());

        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        SqliteSettingsRepository repository = new SqliteSettingsRepository(db);
        SettingsService service = new SettingsService(repository);
        service.updateSettings(new AppSettings(ModelProviderPreset.OPENAI, "", "", "", AppTheme.LIGHT,
                AppSettings.DEFAULT_ZOOM, 64_000));
        assertEquals(64_000, repository.load().withTheme(AppTheme.DARK).contextWindowTokens());
    }

    @Test
    void rejectsInvalidBaseUrlOrBlankModelId() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));

        assertThrows(SprigException.class, () -> service.updateSettings(new AppSettings(
                ModelProviderPreset.CUSTOM,
                "ftp://bad-url",
                "some-model",
                "",
                AppTheme.LIGHT
        )));

        assertThrows(SprigException.class, () -> service.updateSettings(new AppSettings(
                ModelProviderPreset.CUSTOM,
                "https://api.example.com/v1",
                "   ",
                "",
                AppTheme.LIGHT
        )));
    }

    @Test
    void migratesOnceAndKeepsExplicitSelectionsUntilDeleted() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("legacy.db"));
        db.initializeSchema();
        try (var conn = db.openConnection(); var stmt = conn.createStatement()) {
            stmt.executeUpdate("""
                    INSERT INTO app_settings VALUES ('model.provider','CUSTOM'), ('model.model_id','shared'),
                    ('model.base_url','https://a.invalid'), ('model.api_key','legacy'),
                    ('model.context_window_tokens','4096'), ('ui.theme','DARK'), ('ui.zoom_percent.v2','125')
                    """);
            stmt.executeUpdate("INSERT INTO workspaces VALUES ('one','one','one','today','today')");
        }
        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));
        Profile first = service.catalog().profiles().getFirst();
        assertEquals(new AppSettings(ModelProviderPreset.CUSTOM, "https://a.invalid", "shared",
                "legacy", AppTheme.DARK, 125, 4096), first.settings());
        org.junit.jupiter.api.Assertions.assertFalse(first.settings().toString().contains("legacy"));
        try (var conn = db.openConnection(); var stmt = conn.createStatement();
             var rows = stmt.executeQuery("SELECT key FROM app_settings WHERE key='model.api_key'")) {
            org.junit.jupiter.api.Assertions.assertFalse(rows.next());
        }
        db.initializeSchema();
        service.refresh();
        assertEquals(List.of(first), service.catalog().profiles());
        Profile second = new Profile("second", "另一个端点", new AppSettings(ModelProviderPreset.CUSTOM,
                "https://b.invalid", "shared", "", AppTheme.DARK, 125));
        service.updateSettings(new ModelCatalog(List.of(first, second), first.id(), service.catalog().overrides()));
        service.select("one", first.id());
        service.select(null, second.id());
        SettingsService restart = new SettingsService(new SqliteSettingsRepository(db));
        assertEquals(first.settings(), restart.effective("one"));
        assertEquals(second.settings(), restart.effective("two"));
        restart.updateSettings(restart.catalog());
        assertEquals(first.settings(), restart.effective("one"));
        restart.select("one", null);
        assertEquals(second.settings(), restart.effective("one"));
        restart.select("one", first.id());
        restart.updateSettings(new ModelCatalog(List.of(second), second.id(), restart.catalog().overrides()));
        assertEquals(0, restart.catalog().overrides().size());
        assertEquals(second.settings(), restart.effective("one"));
        assertThrows(SprigException.class, () -> restart.select(null, first.id()));
        assertEquals(second.settings(), restart.getSettings());
    }
}
