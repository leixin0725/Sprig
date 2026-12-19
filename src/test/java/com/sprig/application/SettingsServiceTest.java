package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.AppearanceSettings;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;
import com.sprig.domain.ModelProviderPreset;
import com.sprig.persistence.DatabaseManager;
import com.sprig.persistence.SqliteSettingsRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SettingsServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void persistsModelAndIndependentAppearanceAcrossReload() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();

        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));
        AppSettings initial = service.getSettings();
        assertEquals(ModelProviderPreset.DEEPSEEK, initial.provider());
        assertEquals(30, initial.maxToolRounds());
        assertEquals(AppearanceSettings.defaults(), service.appearance());

        AtomicReference<AppSettings> notified = new AtomicReference<>();
        service.addChangeListener(notified::set);

        AppSettings updatedModel = new AppSettings(ModelProviderPreset.CUSTOM,
                "https://example.invalid/v1", "custom-model-1", "sk-test-local-only", 0, null, 12);
        AppearanceSettings updatedAppearance = new AppearanceSettings(AppTheme.DARK, 125, "#176B63", "#7EC9BC");
        service.updateSettings(new SettingsSnapshot(new ModelCatalog(
                List.of(new Profile(service.catalog().defaultId(), "本地模型", updatedModel)),
                service.catalog().defaultId(), java.util.Map.of()), updatedAppearance));

        assertEquals(updatedModel, notified.get());
        SettingsService reloadedService = new SettingsService(new SqliteSettingsRepository(db));
        assertEquals(updatedModel, reloadedService.getSettings());
        assertEquals(12, reloadedService.getSettings().maxToolRounds());
        assertEquals(updatedAppearance, reloadedService.appearance());
    }

    @Test
    void resolvesKnownModelsAndPreservesWindowOverrideWithoutTouchingAppearance() {
        assertEquals(1_000_000, AppSettings.defaults().contextWindowTokens());
        assertEquals(128_000, new AppSettings(ModelProviderPreset.OPENAI, "", "", "")
                .contextWindowTokens());
        assertEquals(0, new AppSettings(ModelProviderPreset.CUSTOM, "", "gpt-4o-mini", "")
                .contextWindowTokens());

        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        SqliteSettingsRepository repository = new SqliteSettingsRepository(db);
        SettingsService service = new SettingsService(repository);
        AppearanceSettings appearance = new AppearanceSettings(AppTheme.DARK, 110, null, "#7EC9BC");
        service.updateAppearance(appearance);
        service.updateSettings(new AppSettings(ModelProviderPreset.OPENAI, "", "", "", 64_000));
        SettingsSnapshot reloaded = repository.load();
        assertEquals(64_000, reloaded.catalog().effective(null).settings().contextWindowTokens());
        assertEquals(appearance, reloaded.appearance());
    }

    @Test
    void rejectsInvalidBaseUrlOrBlankModelId() {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("sprig.db"));
        db.initializeSchema();
        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));

        assertThrows(SprigException.class, () -> service.updateSettings(new AppSettings(
                ModelProviderPreset.CUSTOM, "ftp://bad-url", "some-model", "")));
        assertThrows(SprigException.class, () -> service.updateSettings(new AppSettings(
                ModelProviderPreset.CUSTOM, "https://api.example.com/v1", "   ", "")));
    }

    @Test
    void accentSupportsDefaultResetAndRejectsMalformedValues() {
        AppearanceSettings appearance = new AppearanceSettings(AppTheme.LIGHT, 100, "#abcdef", "#123456");
        assertEquals("#ABCDEF", appearance.accentLight());
        assertEquals("#123456", appearance.accentDark());
        assertEquals("#ABCDEF", appearance.accentOverride(AppTheme.LIGHT));
        assertEquals("#123456", appearance.accentOverride(AppTheme.DARK));
        assertThrows(IllegalArgumentException.class, () -> appearance.withAccent(AppTheme.LIGHT, "#12345"));
        assertThrows(IllegalArgumentException.class, () -> appearance.withAccent(AppTheme.DARK, "red"));

        DatabaseManager db = new DatabaseManager(tempDir.resolve("accent.db"));
        db.initializeSchema();
        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));
        service.updateAppearance(appearance);
        service.updateAppearance(service.appearance().withAccent(AppTheme.LIGHT, null));
        SettingsService reloaded = new SettingsService(new SqliteSettingsRepository(db));
        assertNull(reloaded.appearance().accentLight());
        assertEquals("#123456", reloaded.appearance().accentDark());
    }

    @Test
    void invalidStoredAccentFallsBackToDefaultWithoutBlockingStartup() throws Exception {
        DatabaseManager db = new DatabaseManager(tempDir.resolve("broken-accent.db"));
        db.initializeSchema();
        try (var conn = db.openConnection(); var stmt = conn.createStatement()) {
            stmt.executeUpdate("""
                    INSERT INTO app_settings VALUES ('ui.accent.light','not-a-color'), ('ui.accent.dark','#GHIJKL')
                    """);
        }
        SettingsService service = new SettingsService(new SqliteSettingsRepository(db));
        assertNull(service.appearance().accentLight());
        assertNull(service.appearance().accentDark());
        assertEquals(AppearanceSettings.defaults(), service.appearance());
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
                "legacy", 4096), first.settings());
        assertEquals(AppearanceSettings.defaults().withTheme(AppTheme.DARK).withZoom(125), service.appearance());
        org.junit.jupiter.api.Assertions.assertFalse(first.settings().toString().contains("legacy"));
        try (var conn = db.openConnection(); var stmt = conn.createStatement();
             var rows = stmt.executeQuery("SELECT key FROM app_settings WHERE key='model.api_key'")) {
            org.junit.jupiter.api.Assertions.assertFalse(rows.next());
        }
        db.initializeSchema();
        service.refresh();
        assertEquals(List.of(first), service.catalog().profiles());
        AppearanceSettings appearance = new AppearanceSettings(AppTheme.LIGHT, 110, "#176B63", "#7EC9BC");
        service.updateAppearance(appearance);
        Profile second = new Profile("second", "另一个端点", new AppSettings(ModelProviderPreset.CUSTOM,
                "https://b.invalid", "shared", ""));
        service.updateSettings(new ModelCatalog(List.of(first, second), first.id(), service.catalog().overrides()));
        service.select("one", first.id());
        service.select(null, second.id());
        SettingsService restart = new SettingsService(new SqliteSettingsRepository(db));
        assertEquals(first.settings(), restart.effective("one"));
        assertEquals(second.settings(), restart.effective("two"));
        assertEquals(appearance, restart.appearance());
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
        assertEquals(appearance, restart.appearance());
    }
}
