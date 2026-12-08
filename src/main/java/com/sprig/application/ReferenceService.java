package com.sprig.application;

import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 节点固定引用管理用例，引用严格隔离在指定节点，不随建枝自动复制。
 */
public final class ReferenceService {

    private final ReferenceRepository referenceRepository;
    private final NodeRepository nodeRepository;

    public ReferenceService(ReferenceRepository referenceRepository, NodeRepository nodeRepository) {
        this.referenceRepository = Objects.requireNonNull(referenceRepository);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
    }

    public ContextReference pinReference(
            String nodeId,
            ReferenceTargetType targetType,
            String targetRef,
            String displayLabel) {
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        if (targetRef == null || targetRef.isBlank()) {
            throw new SprigException("引用目标不能为空");
        }
        nodeRepository.findById(nodeId)
                .orElseThrow(() -> new SprigException("话题节点不存在: " + nodeId));

        List<ContextReference> existing = referenceRepository.findByNodeId(nodeId);
        for (ContextReference ref : existing) {
            if (ref.targetType() == targetType && ref.targetRef().equals(targetRef.trim())) {
                return ref;
            }
        }

        String label = (displayLabel == null || displayLabel.isBlank()) ? targetRef.trim() : displayLabel.trim();
        ContextReference created = new ContextReference(
                "ref-" + UUID.randomUUID(),
                nodeId,
                targetType,
                targetRef.trim(),
                label,
                ReferenceScope.PINNED,
                Instant.now());
        referenceRepository.insert(created);
        return created;
    }

    public List<ContextReference> listPinnedReferences(String nodeId) {
        return referenceRepository.findByNodeId(nodeId);
    }

    public void unpinReference(String referenceId) {
        referenceRepository.deleteById(referenceId);
    }
}
