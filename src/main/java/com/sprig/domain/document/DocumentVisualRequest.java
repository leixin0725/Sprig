package com.sprig.domain.document;

import java.util.Locale;

/**
 * 按需视觉识别请求。仅用于模型输入，不进入 UI、日志、SQLite 或检索缓存。
 * location 使用与读取相同的定位语法，例如 page:12、pages:12-13、slide:12、image:2。
 */
public record DocumentVisualRequest(String location, int maxImages, int maxPixelsPerImage, int maxTotalBytes) {

    public static final int DEFAULT_MAX_IMAGES = 4;
    public static final int DEFAULT_MAX_PIXELS = 4_000_000;
    public static final int DEFAULT_MAX_TOTAL_BYTES = 12 * 1024 * 1024;

    public DocumentVisualRequest {
        location = location == null ? "" : location.trim();
        if (maxImages <= 0) maxImages = DEFAULT_MAX_IMAGES;
        maxImages = Math.min(maxImages, 6);
        if (maxPixelsPerImage <= 0) maxPixelsPerImage = DEFAULT_MAX_PIXELS;
        maxPixelsPerImage = Math.min(maxPixelsPerImage, 12_000_000);
        if (maxTotalBytes <= 0) maxTotalBytes = DEFAULT_MAX_TOTAL_BYTES;
        maxTotalBytes = Math.min(maxTotalBytes, 24 * 1024 * 1024);
    }

    public static DocumentVisualRequest parse(String location) {
        return new DocumentVisualRequest(location, DEFAULT_MAX_IMAGES, DEFAULT_MAX_PIXELS, DEFAULT_MAX_TOTAL_BYTES);
    }

    public String normalizedLocation() {
        return location == null ? "" : location.trim().toLowerCase(Locale.ROOT);
    }
}
