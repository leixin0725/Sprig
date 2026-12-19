package com.sprig.domain;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 模型配置目录；空工作区选择表示跟随默认，界面外观由独立的 AppearanceSettings 保存。 */
public record ModelCatalog(List<Profile> profiles, String defaultId, Map<String, String> overrides) {
    public record Profile(String id, String name, AppSettings settings) {
        @Override public String toString() { return name; }
    }

    public ModelCatalog {
        profiles = List.copyOf(profiles);
        overrides = Map.copyOf(overrides);
        if (profiles.stream().noneMatch(profile -> profile.id().equals(defaultId))) {
            throw new IllegalArgumentException("请先选择其他全局默认模型");
        }
    }

    public String selection(String workspaceId) {
        return workspaceId == null ? defaultId : overrides.get(workspaceId);
    }

    public Profile effective(String workspaceId) {
        String id = Objects.requireNonNullElse(selection(workspaceId), defaultId);
        return profiles.stream().filter(profile -> profile.id().equals(id)).findFirst()
                .orElseGet(() -> effective(null));
    }
}
