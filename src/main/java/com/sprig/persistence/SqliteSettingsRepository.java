package com.sprig.persistence;

import com.sprig.application.SettingsRepository;
import com.sprig.application.SettingsSnapshot;
import com.sprig.application.SprigException;
import com.sprig.domain.AppSettings;
import com.sprig.domain.AppTheme;
import com.sprig.domain.AppearanceSettings;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;
import com.sprig.domain.ModelProviderPreset;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 首次加载时将旧模型设置与密钥迁移到配置表；界面外观独立保存在全局键值中。
 */
public final class SqliteSettingsRepository implements SettingsRepository {

    private static final String KEY_PROVIDER = "model.provider";
    private static final String KEY_BASE_URL = "model.base_url";
    private static final String KEY_MODEL_ID = "model.model_id";
    private static final String KEY_API_KEY = "model.api_key";
    private static final String KEY_WINDOW = "model.context_window_tokens";
    private static final String KEY_ZOOM = "ui.zoom_percent.v2";
    private static final String KEY_THEME = "ui.theme";
    private static final String KEY_ACCENT_LIGHT = "ui.accent.light";
    private static final String KEY_ACCENT_DARK = "ui.accent.dark";
    private static final String KEY_DEFAULT = "model.default_id";

    private final DatabaseManager db;

    public SqliteSettingsRepository(DatabaseManager db) {
        this.db = Objects.requireNonNull(db, "db must not be null");
    }

    @Override
    public SettingsSnapshot load() {
        Map<String, String> values = new HashMap<>();
        Map<String, String> overrides = new HashMap<>();
        List<Profile> profiles = new ArrayList<>();
        try (Connection conn = db.openConnection(); Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT key, value FROM app_settings")) {
                while (rs.next()) values.put(rs.getString("key"), rs.getString("value"));
            }
            try (ResultSet rs = stmt.executeQuery("SELECT * FROM model_profiles ORDER BY rowid")) {
                while (rs.next()) {
                    int visionRaw = rs.getInt("vision_capable");
                    Boolean vision = rs.wasNull() ? null : visionRaw != 0;
                    AppSettings settings = new AppSettings(ModelProviderPreset.fromName(rs.getString("provider")),
                            rs.getString("base_url"), rs.getString("model_id"), rs.getString("api_key"),
                            rs.getInt("context_window"), vision, rs.getInt("max_tool_rounds"));
                    profiles.add(new Profile(rs.getString("id"), rs.getString("name"), settings));
                }
            }
            try (ResultSet rs = stmt.executeQuery("SELECT workspace_id, profile_id FROM workspace_models")) {
                while (rs.next()) overrides.put(rs.getString("workspace_id"), rs.getString("profile_id"));
            }
        } catch (SQLException ex) {
            throw new SprigException("读取应用设置失败", ex);
        }
        AppearanceSettings appearance = appearance(values);
        if (profiles.isEmpty()) {
            AppSettings previous = legacy(values);
            String id = UUID.randomUUID().toString();
            ModelCatalog initial = new ModelCatalog(List.of(new Profile(id, previous.effectiveModelId(), previous)),
                    id, overrides);
            SettingsSnapshot snapshot = new SettingsSnapshot(initial, appearance);
            save(snapshot, true);
            return snapshot;
        }
        return new SettingsSnapshot(new ModelCatalog(profiles, values.get(KEY_DEFAULT), overrides), appearance);
    }

    private AppearanceSettings appearance(Map<String, String> values) {
        return new AppearanceSettings(
                AppTheme.fromName(values.get(KEY_THEME)),
                parseInt(values.get(KEY_ZOOM), AppearanceSettings.DEFAULT_ZOOM),
                storedAccent(values.get(KEY_ACCENT_LIGHT)),
                storedAccent(values.get(KEY_ACCENT_DARK)));
    }

    private static String storedAccent(String raw) {
        try {
            return AppearanceSettings.canonicalAccent(raw);
        } catch (IllegalArgumentException ignored) {
            // 旧版本或手工修改留下的非法值回退主题默认，避免因一个外观键无法启动。
            return null;
        }
    }

    private AppSettings legacy(Map<String, String> values) {
        if (values.isEmpty()) return AppSettings.defaults();
        ModelProviderPreset provider = ModelProviderPreset.fromName(values.get(KEY_PROVIDER));
        String baseUrl = values.getOrDefault(KEY_BASE_URL, provider.defaultBaseUrl());
        String modelId = values.getOrDefault(KEY_MODEL_ID, provider.defaultModelId());
        String apiKey = values.getOrDefault(KEY_API_KEY, "");
        return new AppSettings(provider, baseUrl, modelId, apiKey,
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
    public void save(SettingsSnapshot snapshot) {
        save(snapshot, false);
    }

    private void save(SettingsSnapshot snapshot, boolean migrating) {
        write(conn -> {
            AppearanceSettings appearance = snapshot.appearance();
            put(conn, KEY_THEME, appearance.theme().name());
            if (!migrating) put(conn, KEY_ZOOM, Integer.toString(appearance.zoomPercent()));
            putOptional(conn, KEY_ACCENT_LIGHT, appearance.accentLight());
            putOptional(conn, KEY_ACCENT_DARK, appearance.accentDark());
            ModelCatalog catalog = snapshot.catalog();
            put(conn, KEY_DEFAULT, catalog.defaultId());
            if (migrating) removeLegacyKeys(conn);
            for (Profile profile : catalog.profiles()) saveProfile(conn, profile);
            List<String> removed = new ArrayList<>();
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT id FROM model_profiles")) {
                while (rs.next()) {
                    String id = rs.getString("id");
                    if (catalog.profiles().stream().noneMatch(profile -> profile.id().equals(id))) removed.add(id);
                }
            }
            try (PreparedStatement stmt = conn.prepareStatement("DELETE FROM model_profiles WHERE id = ?")) {
                for (String id : removed) {
                    stmt.setString(1, id);
                    stmt.executeUpdate();
                }
            }
        });
    }

    private void removeLegacyKeys(Connection conn) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement("DELETE FROM app_settings WHERE key=?")) {
            for (String key : List.of(KEY_PROVIDER, KEY_BASE_URL, KEY_MODEL_ID, KEY_API_KEY, KEY_WINDOW)) {
                stmt.setString(1, key);
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private void saveProfile(Connection conn, Profile profile) throws SQLException {
        // REPLACE 会触发外键级联删除，使编辑配置意外清除工作区选择。
        try (PreparedStatement stmt = conn.prepareStatement("""
                INSERT INTO model_profiles(id,name,provider,base_url,model_id,api_key,context_window,vision_capable,max_tool_rounds)
                VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET
                name=excluded.name, provider=excluded.provider, base_url=excluded.base_url,
                model_id=excluded.model_id, api_key=excluded.api_key, context_window=excluded.context_window,
                vision_capable=excluded.vision_capable, max_tool_rounds=excluded.max_tool_rounds
                """)) {
            AppSettings settings = profile.settings();
            stmt.setString(1, profile.id());
            stmt.setString(2, profile.name());
            stmt.setString(3, settings.provider().name());
            stmt.setString(4, settings.baseUrl());
            stmt.setString(5, settings.modelId());
            stmt.setString(6, settings.apiKey());
            stmt.setInt(7, settings.contextWindowOverride());
            stmt.setInt(9, settings.maxToolRounds());
            if (settings.visionCapable() == null) {
                stmt.setNull(8, java.sql.Types.INTEGER);
            } else {
                stmt.setInt(8, settings.visionCapable() ? 1 : 0);
            }
            stmt.executeUpdate();
        }
    }

    @Override
    public void select(String workspaceId, String profileId) {
        write(conn -> {
            if (workspaceId == null) {
                put(conn, KEY_DEFAULT, profileId);
                return;
            }
            String sql = profileId == null ? "DELETE FROM workspace_models WHERE workspace_id=?"
                    : "INSERT OR REPLACE INTO workspace_models(workspace_id,profile_id) VALUES(?,?)";
            try (PreparedStatement stmt = conn.prepareStatement(sql)) {
                stmt.setString(1, workspaceId);
                if (profileId != null) stmt.setString(2, profileId);
                stmt.executeUpdate();
            }
        });
    }

    private void putOptional(Connection conn, String key, String value) throws SQLException {
        if (value == null) {
            try (PreparedStatement stmt = conn.prepareStatement("DELETE FROM app_settings WHERE key=?")) {
                stmt.setString(1, key);
                stmt.executeUpdate();
            }
            return;
        }
        put(conn, key, value);
    }

    private void put(Connection conn, String key, String value) throws SQLException {
        try (PreparedStatement stmt = conn.prepareStatement("INSERT OR REPLACE INTO app_settings(key,value) VALUES(?,?)")) {
            stmt.setString(1, key);
            stmt.setString(2, value);
            stmt.executeUpdate();
        }
    }

    private interface Write {
        void run(Connection conn) throws SQLException;
    }

    private void write(Write operation) {
        try (Connection conn = db.openConnection()) {
            conn.setAutoCommit(false);
            try {
                operation.run(conn);
                conn.commit();
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            }
        } catch (SQLException ex) {
            throw new SprigException("保存应用设置失败", ex);
        }
    }
}
