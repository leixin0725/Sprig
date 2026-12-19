package com.sprig.domain.document;

/** 单张仅用于本次模型调用的图片输入；字节不得写入日志、数据库或检索缓存。 */
public record DocumentVisualPayload(
        String location,
        String mediaType,
        byte[] data,
        int width,
        int height,
        String note,
        String version
) {
    public DocumentVisualPayload(String location, String mediaType, byte[] data, int width, int height, String note) {
        this(location, mediaType, data, width, height, note, "");
    }

    public DocumentVisualPayload {
        location = location == null ? "" : location;
        mediaType = mediaType == null || mediaType.isBlank() ? "image/png" : mediaType;
        data = data == null ? new byte[0] : data.clone();
        note = note == null ? "" : note;
    }

    @Override
    public byte[] data() {
        return data.clone();
    }

    @Override
    public String toString() {
        // 避免意外打印图片字节。
        return "DocumentVisualPayload[location=" + location + ", mediaType=" + mediaType
                + ", bytes=" + data.length + ", width=" + width + ", height=" + height + "]";
    }
}
