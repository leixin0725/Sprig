package com.sprig.application;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.ContextReference;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.document.SourceDetail;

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
    private final MessageRepository messageRepository;

    public ReferenceService(ReferenceRepository referenceRepository, NodeRepository nodeRepository) {
        this(referenceRepository, nodeRepository, null);
    }

    public ReferenceService(ReferenceRepository referenceRepository, NodeRepository nodeRepository,
                            MessageRepository messageRepository) {
        this.messageRepository = messageRepository;
        this.referenceRepository = Objects.requireNonNull(referenceRepository);
        this.nodeRepository = Objects.requireNonNull(nodeRepository);
    }

    public ContextReference pinReference(
            String nodeId,
            ReferenceTargetType targetType,
            String targetRef,
            String displayLabel) {
        return pinReference(nodeId, targetType, targetRef, displayLabel, null);
    }

    public ContextReference pinReference(
            String nodeId,
            ReferenceTargetType targetType,
            String targetRef,
            String displayLabel,
            SourceDetail sourceDetail) {
        Objects.requireNonNull(nodeId, "nodeId must not be null");
        Objects.requireNonNull(targetType, "targetType must not be null");
        if (targetRef == null || targetRef.isBlank()) {
            throw new SprigException("引用目标不能为空");
        }
        TopicNode owner = nodeRepository.findById(nodeId)
                .orElseThrow(() -> new SprigException("话题节点不存在: " + nodeId));
        if (targetType == ReferenceTargetType.MESSAGE
                && resolveMessage(owner.workspaceId(), targetRef.trim(), nodeRepository, messageRepository) == null) {
            throw new SprigException("消息已失效或不可引用");
        }

        List<ContextReference> existing = referenceRepository.findByNodeId(nodeId);
        for (ContextReference ref : existing) {
            if (ref.targetType() == targetType && ref.targetRef().equals(targetRef.trim())) {
                return ref;
            }
        }

        String label = (displayLabel == null || displayLabel.isBlank()) ? targetRef.trim() : displayLabel.trim();
        ContextReference created = sourceDetail == null
                ? new ContextReference(
                        "ref-" + UUID.randomUUID(), nodeId, targetType, targetRef.trim(), label,
                        ReferenceScope.PINNED, Instant.now())
                : new ContextReference(
                        "ref-" + UUID.randomUUID(), nodeId, targetType, targetRef.trim(), label,
                        ReferenceScope.PINNED, Instant.now(),
                        sourceDetail.location(), sourceDetail.excerpt(), sourceDetail.version().sha256(),
                        sourceDetail.version().modifiedMillis(), sourceDetail.version().sizeBytes());
        referenceRepository.insert(created);
        return created;
    }

    record MessageSource(TopicNode topic, ChatMessage message) {}

    static MessageSource resolveMessage(String workspaceId, String messageId, NodeRepository nodes,
                                        MessageRepository messages) {
        if (messages == null) {
            return null;
        }
        return messages.findMessageById(messageId)
                .filter(m -> m.role() == MessageRole.USER || m.role() == MessageRole.ASSISTANT)
                .filter(m -> m.status() == RequestStatus.COMPLETED && !m.content().isBlank())
                .flatMap(m -> nodes.findById(m.nodeId())
                        .filter(n -> n.workspaceId().equals(workspaceId) && !n.archived())
                        .map(n -> new MessageSource(n, m)))
                .orElse(null);
    }

    public List<ContextReference> listPinnedReferences(String nodeId) {
        return referenceRepository.findByNodeId(nodeId);
    }

    public void unpinReference(String referenceId) {
        referenceRepository.deleteById(referenceId);
    }
}
