package com.sprig.application;

import com.sprig.domain.ModelCatalog;

/**
 * 应用设置持久化端口。
 */
public interface SettingsRepository {

    ModelCatalog loadCatalog();

    void save(ModelCatalog catalog);

    void select(String workspaceId, String profileId);
}
