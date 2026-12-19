package com.sprig.domain.document;

/** 文档内定位命中；location 可直接回传给 read_workspace_file。 */
public record DocumentSearchHit(String location, String title, String excerpt, String kind) {
    public DocumentSearchHit {
        location = location == null ? "" : location;
        title = title == null ? "" : title;
        excerpt = excerpt == null ? "" : excerpt;
        kind = kind == null ? "正文" : kind;
    }
}
