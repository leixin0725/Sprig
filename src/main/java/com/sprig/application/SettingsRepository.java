package com.sprig.application;

import com.sprig.domain.AppSettings;

/**
 * 应用设置持久化端口。
 */
public interface SettingsRepository {

    AppSettings load();

    void save(AppSettings settings);
}
