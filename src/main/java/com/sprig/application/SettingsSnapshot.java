package com.sprig.application;

import com.sprig.domain.AppearanceSettings;
import com.sprig.domain.ModelCatalog;

import java.util.Objects;

/** 一次设置读取或保存的完整内容：模型目录与全局界面外观分别归属。 */
public record SettingsSnapshot(ModelCatalog catalog, AppearanceSettings appearance) {
    public SettingsSnapshot {
        Objects.requireNonNull(catalog, "catalog must not be null");
        Objects.requireNonNull(appearance, "appearance must not be null");
    }
}
