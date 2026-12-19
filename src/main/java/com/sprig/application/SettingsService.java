package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.AppearanceSettings;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 应用设置管理服务：模型目录与全局外观独立维护，更新后统一通知。
 */
public final class SettingsService {

    private final SettingsRepository repository;
    private volatile ModelCatalog catalog;
    private volatile AppearanceSettings appearance;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<AppSettings>> changeListeners = new CopyOnWriteArrayList<>();

    public SettingsService(SettingsRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        SettingsSnapshot snapshot = repository.load();
        catalog = snapshot.catalog();
        appearance = snapshot.appearance();
    }

    /** 当前生效的模型配置；界面外观请使用 {@link #appearance()}。 */
    public AppSettings getSettings() {
        return effective(null);
    }

    public AppSettings effective(String workspaceId) {
        return catalog.effective(workspaceId).settings();
    }

    public ModelCatalog catalog() {
        return catalog;
    }

    public AppearanceSettings appearance() {
        return appearance;
    }

    public SettingsSnapshot snapshot() {
        return new SettingsSnapshot(catalog, appearance);
    }

    public synchronized void select(String workspaceId, String id) {
        if (id == null && workspaceId == null || id != null && catalog.profiles().stream()
                .noneMatch(profile -> profile.id().equals(id))) {
            throw new SprigException("请选择已有模型配置");
        }
        repository.select(workspaceId, id);
        refresh();
    }

    /** 仅更新默认模型配置，保留独立保存的界面外观。 */
    public synchronized void updateSettings(AppSettings next) {
        updateSettings(new ModelCatalog(catalog.profiles().stream().map(profile ->
                profile.id().equals(catalog.defaultId()) ? new Profile(profile.id(), profile.name(), next) : profile
        ).toList(), catalog.defaultId(), catalog.overrides()));
    }

    public synchronized void updateSettings(ModelCatalog next) {
        updateSettings(new SettingsSnapshot(next, appearance));
    }

    public synchronized void updateAppearance(AppearanceSettings next) {
        updateSettings(new SettingsSnapshot(catalog, next));
    }

    public synchronized void updateSettings(SettingsSnapshot next) {
        Objects.requireNonNull(next, "next settings must not be null");
        ModelCatalog models = next.catalog();
        List<Profile> profiles = models.profiles().stream().map(profile -> new Profile(profile.id(),
                profile.name().strip(), normalize(profile.settings()))).toList();
        if (profiles.stream().anyMatch(profile -> profile.name().isBlank())
                || profiles.stream().map(Profile::name).distinct().count() != profiles.size()) {
            throw new SprigException("显示名不能为空或重复");
        }
        repository.save(new SettingsSnapshot(new ModelCatalog(profiles, models.defaultId(), models.overrides()),
                next.appearance()));
        refresh();
    }

    public synchronized void refresh() {
        SettingsSnapshot snapshot = repository.load();
        catalog = snapshot.catalog();
        appearance = snapshot.appearance();
        for (Consumer<AppSettings> listener : changeListeners) listener.accept(getSettings());
        listeners.forEach(Runnable::run);
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private AppSettings normalize(AppSettings next) {
        Objects.requireNonNull(next, "settings must not be null");
        String effectiveUrl = next.effectiveBaseUrl();
        if (effectiveUrl.isBlank() || (!effectiveUrl.startsWith("http://") && !effectiveUrl.startsWith("https://"))) {
            throw new SprigException("Base URL 必须以 http:// 或 https:// 开头");
        }
        if (next.effectiveModelId().isBlank()) {
            throw new SprigException("模型名称不能为空");
        }
        return new AppSettings(next.provider(), effectiveUrl, next.effectiveModelId(),
                next.apiKey(), next.contextWindowOverride(), next.visionCapable(), next.maxToolRounds());
    }

    public void addChangeListener(Consumer<AppSettings> listener) {
        changeListeners.add(Objects.requireNonNull(listener, "listener must not be null"));
    }
}
