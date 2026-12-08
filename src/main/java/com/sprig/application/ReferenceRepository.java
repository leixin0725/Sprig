package com.sprig.application;

import com.sprig.domain.ContextReference;

import java.util.List;

/**
 * 节点固定引用持久化仓储端口。
 */
public interface ReferenceRepository {

    void insert(ContextReference reference);

    List<ContextReference> findByNodeId(String nodeId);

    void deleteById(String referenceId);
}
