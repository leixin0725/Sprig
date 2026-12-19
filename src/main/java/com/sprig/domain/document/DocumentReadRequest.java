package com.sprig.domain.document;

import java.util.Locale;

/**
 * 文档读取请求。概览、范围读取与续读共享同一入口；maxChars 是正文预算，调用方另行序列化信封。
 */
public record DocumentReadRequest(Mode mode, String location, String cursor, int maxChars) {

    public enum Mode { OVERVIEW, RANGE, CONTINUE }

    public DocumentReadRequest {
        mode = mode == null ? Mode.OVERVIEW : mode;
        location = location == null ? "" : location.trim();
        cursor = cursor == null ? "" : cursor.trim();
        if (maxChars < 500) {
            maxChars = 500;
        }
    }

    public static DocumentReadRequest overview(int maxChars) {
        return new DocumentReadRequest(Mode.OVERVIEW, "", "", maxChars);
    }

    public static DocumentReadRequest range(String location, int maxChars) {
        return new DocumentReadRequest(Mode.RANGE, location, "", maxChars);
    }

    public static DocumentReadRequest continuation(String cursor, int maxChars) {
        return new DocumentReadRequest(Mode.CONTINUE, "", cursor, maxChars);
    }

    public static Mode parseMode(String raw) {
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("auto")) {
            return Mode.OVERVIEW;
        }
        try {
            return Mode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("不支持的读取模式: " + raw + "（可选 overview/range/continue）");
        }
    }
}
