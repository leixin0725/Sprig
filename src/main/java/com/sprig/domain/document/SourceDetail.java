package com.sprig.domain.document;

import java.util.Objects;

/**
 * 来源引用的轻量快照：定位、短摘录与文件版本。引用在生成后不重新解析文档，只与当前文件状态比较是否过期。
 */
public record SourceDetail(String location, String excerpt, DocumentVersion version) {

    public SourceDetail {
        location = location == null ? "" : location;
        excerpt = excerpt == null ? "" : excerpt;
        Objects.requireNonNull(version, "version must not be null");
    }

    public String versionSha256() { return version.sha256(); }

    public long modifiedMillis() { return version.modifiedMillis(); }

    public long sizeBytes() { return version.sizeBytes(); }
}
