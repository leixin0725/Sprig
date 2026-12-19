package com.sprig.document.odf;

/** 三种 OpenDocument 格式在容器层的最小差异：mimetype、正文根元素和中文名称。 */
enum OdfKind {
    ODT("ODT", "OpenDocument 文本", "application/vnd.oasis.opendocument.text", "office:text"),
    ODS("ODS", "OpenDocument 电子表格", "application/vnd.oasis.opendocument.spreadsheet", "office:spreadsheet"),
    ODP("ODP", "OpenDocument 演示文稿", "application/vnd.oasis.opendocument.presentation", "office:presentation");

    private final String shortName;
    private final String label;
    private final String mediaType;
    private final String contentRootName;

    OdfKind(String shortName, String label, String mediaType, String contentRootName) {
        this.shortName = shortName;
        this.label = label;
        this.mediaType = mediaType;
        this.contentRootName = contentRootName;
    }

    String shortName() {
        return shortName;
    }

    String label() {
        return label;
    }

    String mediaType() {
        return mediaType;
    }

    String contentRootName() {
        return contentRootName;
    }
}
