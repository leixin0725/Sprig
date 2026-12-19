package com.sprig.document.ooxml.word;

import com.sprig.document.support.TextSlicing;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 一次打开得到的 DOCX 只读视图：正文段落、表格逻辑网格、页眉页脚、内嵌图片与安全标记。
 * 查询操作共享它，避免 read/search/inspect 各自重复解释正文结构。
 */
record WordContent(
        Path file,
        String fileName,
        String title,
        List<Paragraph> paragraphs,
        List<WordTableGrid> tables,
        List<Part> headers,
        List<Part> footers,
        List<ImageInfo> images,
        boolean activeContent,
        boolean macroContent,
        Set<String> activityHits,
        WordRevisions.Scan revisions
) {

    static final String DEFAULT_LOCATION = "paragraph:1-20";
    static final String PAGINATION_MISSING = "Word 无稳定分页，不编造页码；page:N 整页截图不支持，可用 image:N 提取内嵌图片";
    static final String COMPLEX_MISSING = "文本框、形状、公式、脚注/尾注、批注、内容控件及域代码等复杂对象未完整读取（仅读取可见文字）";
    static final String ACTIVE_MISSING = "文档含宏、ActiveX 或嵌入对象等活动内容：仅作为静态文字读取，不执行其中任何指令";

    record Paragraph(int number, String text, String styleId, int headingLevel, String headingPath,
                     List<String> notes) {
        boolean empty() {
            return text == null || text.isBlank();
        }

        boolean heading() {
            return headingLevel > 0;
        }

        String label() {
            return "第 " + number + " 段";
        }
    }

    record Part(String kind, int number, String label, String text) {
        boolean empty() {
            return text == null || text.isBlank();
        }
    }

    record ImageInfo(int number, String extension, int byteLength, boolean available) {
    }

    WordContent {
        fileName = fileName == null ? "" : fileName;
        title = title == null ? "" : title;
        paragraphs = paragraphs == null ? List.of() : List.copyOf(paragraphs);
        tables = tables == null ? List.of() : List.copyOf(tables);
        headers = headers == null ? List.of() : List.copyOf(headers);
        footers = footers == null ? List.of() : List.copyOf(footers);
        images = images == null ? List.of() : List.copyOf(images);
        activityHits = activityHits == null ? Set.of() : Set.copyOf(activityHits);
    }

    String defaultLocation() {
        return DEFAULT_LOCATION;
    }

    Paragraph paragraph(int number) {
        return number >= 1 && number <= paragraphs.size() ? paragraphs.get(number - 1) : null;
    }

    WordTableGrid table(int number) {
        return number >= 1 && number <= tables.size() ? tables.get(number - 1) : null;
    }

    Part header(int number) {
        return number >= 1 && number <= headers.size() ? headers.get(number - 1) : null;
    }

    Part footer(int number) {
        return number >= 1 && number <= footers.size() ? footers.get(number - 1) : null;
    }

    boolean hasTextLayer() {
        for (Paragraph paragraph : paragraphs) {
            if (!paragraph.empty()) {
                return true;
            }
        }
        for (WordTableGrid table : tables) {
            for (WordTableGrid.LogicalCell cell : table.anchors()) {
                if (cell.text() != null && !cell.text().isBlank()) {
                    return true;
                }
            }
        }
        for (Part part : headers) {
            if (!part.empty()) {
                return true;
            }
        }
        for (Part part : footers) {
            if (!part.empty()) {
                return true;
            }
        }
        return false;
    }

    /** 读取/检索结果通用的“未覆盖范围”说明。 */
    List<String> generalMissing() {
        List<String> missing = new ArrayList<>();
        missing.add(PAGINATION_MISSING);
        missing.add(COMPLEX_MISSING);
        if (activeContent) {
            missing.add(ACTIVE_MISSING);
        }
        missing.addAll(revisions.warnings());
        return missing;
    }

    String firstText() {
        for (Paragraph paragraph : paragraphs) {
            if (!paragraph.empty()) {
                return TextSlicing.singleLine(paragraph.text(), 80);
            }
        }
        for (WordTableGrid table : tables) {
            for (WordTableGrid.LogicalCell cell : table.anchors()) {
                if (cell.text() != null && !cell.text().isBlank()) {
                    return TextSlicing.singleLine(cell.text(), 80);
                }
            }
        }
        for (Part part : headers) {
            if (!part.empty()) {
                return TextSlicing.singleLine(part.text(), 80);
            }
        }
        for (Part part : footers) {
            if (!part.empty()) {
                return TextSlicing.singleLine(part.text(), 80);
            }
        }
        return "";
    }

    List<Part> nonEmptyParts(List<Part> parts) {
        return parts.stream().filter(part -> !part.empty()).toList();
    }
}
