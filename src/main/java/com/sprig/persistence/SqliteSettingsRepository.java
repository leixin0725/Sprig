package com.sprig.persistence;

import com.sprig.application.SettingsRepository;
import com.sprig.application.SprigException;
import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.ModelProviderPreset;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 基于 SQLite app_settings 表的应用设置仓储。
 */
public final class SqliteSettingsRepository implements SettingsRepository {

    private static final String KEY_PROVIDER = "model.provider";
    private static final String KEY_BASE_URL = "model.base_url";
    private static final String KEY_MODEL_ID = "model.model_id";
    private static final String KEY_API_KEY = "model.api_key";
    private static final String KEY_WINDOW = "model.context_window_tokens";
    private static final String KEY_ZOOM = "ui.zoom_percent.v2";
    private static final String KEY_THEME = "ui.theme";

    private final DatabaseManager db;

    public SqliteSettingsRepository(DatabaseManager db) {
        this.db = Objects.requireNonNull(db, "db must not be null");
    }

    @Override
    public AppSettings load() {
        Map<String, String> values = new HashMap<>();
        try (Connection conn = db.openConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT key, value FROM app_settings")) {
            while (rs.next()) {
                values.put(rs.getString("key"), rs.getString("value"));
            }
        } catch (SQLException ex) {
            throw new SprigException("读取应用设置失败", ex);
        }
        if (values.isEmpty()) {
            return AppSettings.defaults();
        }
        ModelProviderPreset provider = ModelProviderPreset.fromName(values.get(KEY_PROVIDER));
        String baseUrl = values.getOrDefault(KEY_BASE_URL, provider.defaultBaseUrl());
        String modelId = values.getOrDefault(KEY_MODEL_ID, provider.defaultModelId());
        String apiKey = values.getOrDefault(KEY_API_KEY, "");
        AppTheme theme = AppTheme.fromName(values.get(KEY_THEME));
        return new AppSettings(provider, baseUrl, modelId, apiKey, theme,
                parseInt(values.get(KEY_ZOOM), AppSettings.DEFAULT_ZOOM),
                Math.max(0, parseInt(values.get(KEY_WINDOW), 0)));
    }

    private static int parseInt(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    @Override
    public void save(AppSettings settings) {
        Objects.requireNonNull(settings, "settings must not be null");
        Map<String, String> entries = Map.of(
                KEY_PROVIDER, settings.provider().name(),
                KEY_BASE_URL, settings.baseUrl(),
                KEY_MODEL_ID, settings.modelId(),
                KEY_API_KEY, settings.apiKey(),
                KEY_THEME, settings.theme().name(),
                KEY_WINDOW, Integer.toString(settings.contextWindowOverride()),
                KEY_ZOOM, Integer.toString(settings.zoomPercent())
        );
        String sql = """
                INSERT INTO app_settings (key, value) VALUES (?, ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value
                """;
        try (Connection conn = db.openConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                for (Map.Entry<String, String> entry : entries.entrySet()) {
                    ps.setString(1, entry.getKey());
                    ps.setString(2, entry.getValue());
                    ps.addBatch();
                }
                ps.executeBatch();
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("保存应用设置失败", ex);
        }
    }
}
