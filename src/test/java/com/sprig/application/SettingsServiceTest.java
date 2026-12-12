package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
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
        assertEquals(AppTheme.LIGHT, initial.theme());

        AtomicReference<AppSettings> notified = new AtomicReference<>();
        service.addChangeListener(notified::set);

        AppSettings updated = new AppSettings(
                ModelProviderPreset.CUSTOM,
                "https://example.invalid/v1",
                "custom-model-1",
                "sk-test-local-only",
                AppTheme.DARK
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
}
