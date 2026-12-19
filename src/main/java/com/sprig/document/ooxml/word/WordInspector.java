package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * DOCX 轻量检查：容器安全、活动内容、修订、文本层、概览入口与摘录。
 * Word 无稳定分页，pageCount 固定为 -1，不编造页码。
 */
final class WordInspector {

    private WordInspector() {
    }

    static DocumentInspection inspect(Path file) {
        WordContainer.requireReadableFile(file);
        long sizeBytes = sizeOf(file);
        WordContent content = WordContentReader.read(file);
        String fileName = file.getFileName() == null ? "" : file.getFileName().toString();
        return new DocumentInspection(DocumentFormat.DOCX, fileName, sizeBytes, -1, content.activeContent(),
                content.hasTextLayer(), content.defaultLocation(), excerpt(content),
                warnings(content), missing(content));
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("读取 DOCX 文件大小失败: " + ex.getMessage(), ex);
        }
    }

    private static String excerpt(WordContent content) {
        String first = content.firstText();
        return first == null ? "" : first;
    }

    private static List<String> warnings(WordContent content) {
        Set<String> warnings = new LinkedHashSet<>();
        if (content.activeContent()) {
            String kind = content.macroContent() ? "VBA 宏" : "ActiveX/嵌入对象";
            warnings.add("检测到" + kind + "等活动内容（命中: " + String.join(", ", content.activityHits())
                    + "）：导入会被拒绝，禁止写入；仅可静态读取可见文字，不执行其中指令");
        }
        warnings.addAll(content.revisions().warnings());
        for (WordTableGrid table : content.tables()) {
            if (table.merged()) {
                warnings.add("表格 " + table.number() + " 含合并单元格：合并区域仅按锚点读取，合并单元格不支持写入");
            }
        }
        if (content.images().stream().anyMatch(image -> !image.available())) {
            warnings.add("存在外链或无法读取的内嵌图片：视觉提取时会列入 missing，不会伪造图片数据");
        }
        return List.copyOf(warnings);
    }

    private static List<String> missing(WordContent content) {
        Set<String> missing = new LinkedHashSet<>(content.generalMissing());
        long empty = content.paragraphs().stream().filter(WordContent.Paragraph::empty).count();
        if (empty > 0) {
            missing.add("有 " + empty + " 个空段（无文字可读，已计入段落数）");
        }
        for (WordTableGrid table : content.tables()) {
            missing.addAll(table.notes());
            if (table.merged()) {
                missing.add("表格 " + table.number() + " 含合并单元格：覆盖位置不重复输出，读取时以锚点为准");
            }
        }
        for (WordContent.ImageInfo image : content.images()) {
            if (!image.available()) {
                missing.add("image:" + image.number() + " 为外链或无法读取的图片（无内嵌图片数据）");
            }
        }
        missing.add("DOCX 没有排版引擎：不支持整页截图或按页码读取，图片请用 renderVisual(location=image:N) 提取");
        return List.copyOf(missing);
    }
}
