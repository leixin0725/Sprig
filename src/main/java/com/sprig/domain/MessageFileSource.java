package com.sprig.domain;

/**
 * 随用户消息持久化的文件来源。旧消息只有路径时，定位、摘录与版本摘要为空。
 */
public record MessageFileSource(
        String messageId,
        String path,
        String location,
        String excerpt,
        String versionSha256,
        long modifiedMillis,
        long sizeBytes
) {
    public MessageFileSource {
        messageId = messageId == null ? "" : messageId;
        path = path == null ? "" : path;
        location = location == null ? "" : location;
        excerpt = excerpt == null ? "" : excerpt;
        versionSha256 = versionSha256 == null ? "" : versionSha256;
    }

    public boolean hasSnapshot() {
        return !versionSha256.isBlank();
    }
}
