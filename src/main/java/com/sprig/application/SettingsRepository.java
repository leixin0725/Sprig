package com.sprig.application;

/**
 * 应用设置持久化端口。
 */
public interface SettingsRepository {

    SettingsSnapshot load();

    void save(SettingsSnapshot settings);

    void select(String workspaceId, String profileId);
}
