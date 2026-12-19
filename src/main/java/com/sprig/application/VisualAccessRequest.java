package com.sprig.application;

import com.sprig.domain.document.DocumentFormat;

/**
 * 向用户申请视觉识别的具体范围。界面据此说明端点、模型、文件与将提交的页/图，不自动外发。
 */
public record VisualAccessRequest(
        String workspaceId,
        String nodeId,
        String requestId,
        String path,
        DocumentFormat format,
        String location,
        int maxImages,
        String endpoint,
        String model,
        String version
) {
    public VisualAccessRequest(String workspaceId, String nodeId, String requestId, String path,
                               DocumentFormat format, String location, int maxImages, String endpoint, String model) {
        this(workspaceId, nodeId, requestId, path, format, location, maxImages, endpoint, model, "");
    }

    public VisualAccessRequest withRequestId(String id) {
        return new VisualAccessRequest(workspaceId, nodeId, id, path, format, location, maxImages, endpoint, model, version);
    }

    public VisualAccessRequest withEndpoint(String baseUrl, String modelId) {
        return new VisualAccessRequest(workspaceId, nodeId, requestId, path, format, location, maxImages, baseUrl, modelId, version);
    }
}
