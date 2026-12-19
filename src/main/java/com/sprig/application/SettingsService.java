package com.sprig.application;

import com.sprig.domain.AppSettings;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import com.sprig.domain.ModelCatalog;
import com.sprig.domain.ModelCatalog.Profile;
import java.util.function.Consumer;

/**
 * 应用设置管理服务：负责读写设置并在更新时通知监听者。
 */
public final class SettingsService {

    private final SettingsRepository repository;
    private volatile ModelCatalog catalog;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final List<Consumer<AppSettings>> changeListeners = new CopyOnWriteArrayList<>();

    public SettingsService(SettingsRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        catalog = repository.loadCatalog();
    }

    public AppSettings getSettings() {
        return effective(null);
    }

    public AppSettings effective(String workspaceId) {
        return catalog.effective(workspaceId).settings();
    }

    public ModelCatalog catalog() { return catalog; }

    public synchronized void select(String workspaceId, String id) {
        if (id == null && workspaceId == null || id != null && catalog.profiles().stream()
                .noneMatch(profile -> profile.id().equals(id))) {
            throw new SprigException("请选择已有模型配置");
        }
        repository.select(workspaceId, id);
        refresh();
    }

    public synchronized void updateSettings(AppSettings next) {
        updateSettings(new ModelCatalog(catalog.profiles().stream().map(profile ->
                profile.id().equals(catalog.defaultId()) ? new Profile(profile.id(), profile.name(), next) : profile
        ).toList(), catalog.defaultId(), catalog.overrides()));
    }

    public synchronized void updateSettings(ModelCatalog next) {
        AppSettings appearance = next.effective(null).settings();
        List<Profile> profiles = next.profiles().stream().map(profile -> new Profile(profile.id(),
                profile.name().strip(), normalize(profile.settings(), appearance))).toList();
        if (profiles.stream().anyMatch(profile -> profile.name().isBlank())
                || profiles.stream().map(Profile::name).distinct().count() != profiles.size()) {
            throw new SprigException("显示名不能为空或重复");
        }
        repository.save(new ModelCatalog(profiles, next.defaultId(), next.overrides()));
        refresh();
    }

    public synchronized void refresh() {
        catalog = repository.loadCatalog();
        for (Consumer<AppSettings> listener : changeListeners) listener.accept(getSettings());
        listeners.forEach(Runnable::run);
    }

    public void addListener(Runnable listener) { listeners.add(listener); }
    public void removeListener(Runnable listener) { listeners.remove(listener); }

    private AppSettings normalize(AppSettings next, AppSettings appearance) {
        Objects.requireNonNull(next, "settings must not be null");
        String effectiveUrl = next.effectiveBaseUrl();
        if (effectiveUrl.isBlank() || (!effectiveUrl.startsWith("http://") && !effectiveUrl.startsWith("https://"))) {
            throw new SprigException("Base URL 必须以 http:// 或 https:// 开头");
        }
        if (next.effectiveModelId().isBlank()) {
            throw new SprigException("模型名称不能为空");
        }
        return new AppSettings(
                next.provider(),
                effectiveUrl,
                next.effectiveModelId(),
                next.apiKey(),
                appearance.theme(), appearance.zoomPercent(), next.contextWindowOverride(), next.visionCapable(), next.maxToolRounds()
        );
    }

    public void addChangeListener(Consumer<AppSettings> listener) {
        changeListeners.add(Objects.requireNonNull(listener, "listener must not be null"));
    }
}
