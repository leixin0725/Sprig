package com.sprig.domain;

import java.time.Instant;

/** 主页工作区预览的时间与摘要来自同一条可见消息。 */
public record WorkspacePreview(String id, String name, Instant time, String summary) {
}
