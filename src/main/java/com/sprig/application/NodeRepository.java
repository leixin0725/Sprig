package com.sprig.application;

import com.sprig.domain.TopicNode;

import java.util.List;
import java.util.Optional;

/**
 * 话题节点持久化仓储端口。
 */
public interface NodeRepository {

    void insert(TopicNode node);

    Optional<TopicNode> findById(String nodeId);

    Optional<TopicNode> findRootByWorkspaceId(String workspaceId);

    List<TopicNode> findByWorkspaceId(String workspaceId);

    void updateTitle(String nodeId, String title);
}
