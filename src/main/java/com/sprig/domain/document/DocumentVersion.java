package com.sprig.domain.document;

import java.util.Objects;

/**
 * 文件内容版本：SHA-256 用于写事务冲突校验，大小与修改时间用于来源过期提示。
 */
public record DocumentVersion(String sha256, long sizeBytes, long modifiedMillis) {

    public DocumentVersion {
        Objects.requireNonNull(sha256, "sha256 must not be null");
        if (sha256.isBlank()) {
            throw new IllegalArgumentException("版本摘要不能为空");
        }
        if (sizeBytes < 0 || modifiedMillis < 0) {
            throw new IllegalArgumentException("版本大小与修改时间不能为负数");
        }
    }

    public String shortHash() {
        return sha256.length() > 12 ? sha256.substring(0, 12) : sha256;
    }
}
