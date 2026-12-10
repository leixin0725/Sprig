package com.sprig.application;

import com.sprig.domain.ContextReference;
import com.sprig.domain.TopicNode;

import java.util.List;
import java.util.Optional;

/**
 * 话题节点持久化仓储端口。
 */
public interface NodeRepository {

    default void insert(TopicNode node) {
        insert(node, null, null);
    }

    /** 节点、初始引用和提议处理结果必须同时提交，避免失败重试时重复建枝。 */
    void insert(TopicNode node, ContextReference initialReference, String suggestionId);

    Optional<TopicNode> findById(String nodeId);

    Optional<TopicNode> findRootByWorkspaceId(String workspaceId);

    List<TopicNode> findByWorkspaceId(String workspaceId);

    List<TopicNode> findActiveByWorkspaceId(String workspaceId);

    void updateTitle(String nodeId, String title);

    void setArchived(List<String> nodeIds, boolean archived);

    void deleteByIds(List<String> nodeIds);
}
