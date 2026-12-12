package com.sprig.application;

import com.sprig.domain.AppSettings;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 应用设置管理服务：负责读写设置并在更新时通知监听者。
 */
public final class SettingsService {

    private final SettingsRepository repository;
    private final AtomicReference<AppSettings> currentSettings;
    private final List<Consumer<AppSettings>> changeListeners = new CopyOnWriteArrayList<>();

    public SettingsService(SettingsRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository must not be null");
        this.currentSettings = new AtomicReference<>(repository.load());
    }

    public AppSettings getSettings() {
        return currentSettings.get();
    }

    public void updateSettings(AppSettings next) {
        Objects.requireNonNull(next, "settings must not be null");
        String effectiveUrl = next.effectiveBaseUrl();
        if (effectiveUrl.isBlank() || (!effectiveUrl.startsWith("http://") && !effectiveUrl.startsWith("https://"))) {
            throw new SprigException("Base URL 必须以 http:// 或 https:// 开头");
        }
        if (next.effectiveModelId().isBlank()) {
            throw new SprigException("模型名称不能为空");
        }
        AppSettings normalized = new AppSettings(
                next.provider(),
                effectiveUrl,
                next.effectiveModelId(),
                next.apiKey(),
                next.theme(), next.zoomPercent(), next.contextWindowOverride()
        );
        repository.save(normalized);
        currentSettings.set(normalized);
        for (Consumer<AppSettings> listener : changeListeners) {
            listener.accept(normalized);
        }
    }

    public void addChangeListener(Consumer<AppSettings> listener) {
        changeListeners.add(Objects.requireNonNull(listener, "listener must not be null"));
    }
}
