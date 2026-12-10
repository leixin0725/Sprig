package com.sprig.application;

import java.util.Map;

/** 布局只由界面解释，仓储按工作区及话题隔离保存。 */
public interface WorkbenchRepository {
    String loadWindow();

    void saveWindow(String value);

    String loadLayout(String workspaceId);

    void saveLayout(String workspaceId, String value);

    Map<String, String> loadDrafts(String workspaceId);

    void saveDrafts(String workspaceId, Map<String, String> drafts);
}
