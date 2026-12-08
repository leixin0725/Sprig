package com.sprig.domain;

/**
 * 模型请求与助手消息的生命周期状态。
 */
public enum RequestStatus {
    PENDING,
    STREAMING,
    COMPLETED,
    CANCELLED,
    TRUNCATED,
    FAILED,
    INTERRUPTED;

    public boolean isInFlight() {
        return this == PENDING || this == STREAMING;
    }

    public boolean isRetryable() {
        return this == CANCELLED || this == TRUNCATED || this == FAILED || this == INTERRUPTED;
    }
}
