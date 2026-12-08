package com.sprig.application;

import com.sprig.domain.RequestStatus;

/**
 * 对话流式事件监听端口，所有回调均显式携带工作区、节点与请求标识。
 */
public interface ChatStreamListener {

    void onDelta(String workspaceId, String nodeId, String requestId, String delta);

    void onTerminal(String workspaceId, String nodeId, String requestId, RequestStatus status, String finalText, String errorMessage);

    void onPersistenceFailure(String workspaceId, String nodeId, String requestId, Throwable error);
}
