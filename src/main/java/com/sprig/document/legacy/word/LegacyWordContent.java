package com.sprig.document.legacy.word;

import com.sprig.document.support.TextSlicing;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 一次打开得到的旧版 DOC 只读视图：清理后的段落（按 HWPF 段落顺序，含表格内段落，跳过纯行结束标记）、
 * 经 HWPF 尽力提取的基础表格、内嵌图片序号与宏检测标记。
 */
record LegacyWordContent(
        Path file,
        String fileName,
        String title,
        List<Paragraph> paragraphs,
        List<TableData> tables,
        List<ImageInfo> images,
        boolean activeContent,
        List<String> extractionWarnings
) {

    static final String DEFAULT_LOCATION = "paragraph:1-20";
    static final String TABLE_BOUNDARY = "旧版 DOC 表格结构/整页渲染有限；可读取段落文字"
            + "（基础表格经 HWPF 尽力提取为 table:T，合并/嵌套表格可能不完整或按物理单元格重复）";

    record Paragraph(int number, String text, boolean inTable, int tableNumber, List<String> notes) {
        boolean empty() {
            return text == null || text.isBlank();
        }

        String label() {
            return "第 " + number + " 段";
        }
    }

    record TableData(int number, int rowCount, int colCount, boolean merged, List<List<String>> cells,
                     String firstRowPreview, List<String> notes) {
        String text(int row, int col) {
            if (row < 1 || row > rowCount || col < 1 || col > colCount) {
                return "";
            }
            return cells.get(row - 1).get(col - 1);
        }
    }

    record ImageInfo(int number, String extension, int byteLength, boolean available) {
    }

    LegacyWordContent {
        fileName = fileName == null ? "" : fileName;
        title = title == null ? "" : title;
        paragraphs = paragraphs == null ? List.of() : List.copyOf(paragraphs);
        tables = tables == null ? List.of() : List.copyOf(tables);
        images = images == null ? List.of() : List.copyOf(images);
        extractionWarnings = extractionWarnings == null ? List.of() : List.copyOf(extractionWarnings);
    }

    String defaultLocation() {
        return DEFAULT_LOCATION;
    }

    Paragraph paragraph(int number) {
        return number >= 1 && number <= paragraphs.size() ? paragraphs.get(number - 1) : null;
    }

    TableData table(int number) {
        return number >= 1 && number <= tables.size() ? tables.get(number - 1) : null;
    }

    boolean hasTextLayer() {
        for (Paragraph paragraph : paragraphs) {
            if (!paragraph.empty()) {
                return true;
            }
        }
        return false;
    }

    String firstText() {
        for (Paragraph paragraph : paragraphs) {
            if (!paragraph.empty()) {
                return TextSlicing.singleLine(paragraph.text(), 80);
            }
        }
        return "";
    }

    List<String> generalMissing() {
        List<String> missing = new ArrayList<>();
        missing.add(TABLE_BOUNDARY);
        missing.add("旧版 DOC 无稳定分页，不编造页码；page:N 整页截图/渲染不支持，内嵌图片可用 renderVisual(location=image:N) 尝试提取");
        missing.add("页眉页脚、脚注/尾注、批注、文本框、形状、域代码等未纳入正文段落读取");
        missing.add("段落序号按 HWPF 段落顺序排列，包含表格单元格内段落与空段；段落/单元格/行结束等 Word 控制符已清理");
        if (activeContent) {
            missing.add("检测到宏或活动内容：旧版 DOC 仅允许只读，写入一律拒绝；不执行其中任何宏、脚本或嵌入对象");
        }
        missing.addAll(extractionWarnings);
        for (TableData table : tables) {
            missing.addAll(table.notes());
        }
        for (ImageInfo image : images) {
            if (!image.available()) {
                missing.add("image:" + image.number() + " 由 HWPF 识别到但无法读取图片数据，视觉提取时会说明");
            }
        }
        return List.copyOf(new java.util.LinkedHashSet<>(missing));
    }
}
