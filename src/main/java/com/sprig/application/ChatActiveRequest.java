package com.sprig.application;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 单轮在途请求的共享状态；工具事件、取消与终态回写通过它协作。 */
final class ChatActiveRequest {

    final String workspaceId;
    final String nodeId;
    final String requestId;
    final String assistantMessageId;
    volatile ContextAssemblyService.AssembledContext assembled;
    final ChatStreamListener listener;
    final AtomicBoolean cancelled = new AtomicBoolean(false);
    final AtomicBoolean finished = new AtomicBoolean(false);
    final AtomicReference<ModelClient.ModelExecution> executionRef = new AtomicReference<>();
    final StringBuilder buffer = new StringBuilder();

    ChatActiveRequest(String workspaceId, String nodeId, String requestId, String assistantMessageId,
                      ChatStreamListener listener) {
        this.workspaceId = workspaceId;
        this.nodeId = nodeId;
        this.requestId = requestId;
        this.assistantMessageId = assistantMessageId;
        this.listener = listener;
    }

    synchronized boolean append(String delta) {
        if (finished.get()) return false;
        buffer.append(delta);
        return true;
    }

    synchronized String currentText() {
        return buffer.toString();
    }
}
