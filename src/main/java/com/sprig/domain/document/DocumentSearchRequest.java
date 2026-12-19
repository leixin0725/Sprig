package com.sprig.domain.document;

/** 单文件定向检索请求。location 可限定页、工作表、段落或幻灯片范围。 */
public record DocumentSearchRequest(String keyword, String location, int maxHits, String cursor, int maxChars) {
    public DocumentSearchRequest {
        keyword = keyword == null ? "" : keyword.trim();
        location = location == null ? "" : location.trim();
        cursor = cursor == null ? "" : cursor.trim();
        if (maxHits <= 0) maxHits = 8;
        if (maxHits > 20) maxHits = 20;
        if (maxChars < 500) maxChars = 500;
    }
}
