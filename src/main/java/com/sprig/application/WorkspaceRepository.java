package com.sprig.application;

import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import com.sprig.domain.WorkspacePreview;

import java.util.List;
import java.util.Optional;

/**
 * 工作区持久化仓储端口。
 */
public interface WorkspaceRepository {

    void createWithRootNode(Workspace workspace, TopicNode rootNode);

    List<Workspace> findAllOrderByUpdatedDesc();

    List<WorkspacePreview> recentWorkspaces(int limit);

    Optional<Workspace> findById(String workspaceId);

    void delete(String workspaceId);

    void rename(Workspace workspace);

    void touchUpdatedAt(String workspaceId);
}
