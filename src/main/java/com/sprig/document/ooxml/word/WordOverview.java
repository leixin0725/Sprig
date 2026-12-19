package com.sprig.document.ooxml.word;

import com.sprig.document.support.TextSlicing;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * DOCX 概览文本：标题路径/大纲、段落数、表格清单、图片序号、页眉页脚与默认读取入口。
 * 概览本身是稳定纯文本，可像正文一样按字符预算截断并用 overview@offset 续读。
 */
final class WordOverview {

    private WordOverview() {
    }

    static String format(WordContent content) {
        StringBuilder text = new StringBuilder();
        text.append("DOCX 概览：").append(content.fileName()).append('\n');
        appendHeadings(text, content);
        appendParagraphSummary(text, content);
        appendTables(text, content);
        appendImages(text, content);
        appendParts(text, content);
        appendDefaultEntry(text, content);
        appendSafetyNotes(text, content);
        return text.toString().stripTrailing();
    }

    static List<String> missing(WordContent content) {
        List<String> missing = new ArrayList<>(content.generalMissing());
        long empty = content.paragraphs().stream().filter(WordContent.Paragraph::empty).count();
        if (empty > 0) {
            missing.add("有 " + empty + " 个空段（已计入正文段落数，无文字可读）");
        }
        long complex = content.paragraphs().stream().filter(WordOverview::hasComplexNote).count();
        if (complex > 0) {
            missing.add("有 " + complex + " 个段落含图片/域/批注/超链接/修订等复杂结构，仅读取可见文字");
        }
        for (WordTableGrid table : content.tables()) {
            if (table.merged()) {
                missing.add("表格 " + table.number() + " 含合并单元格：合并区域只输出锚点单元格，覆盖位置不重复输出；合并单元格不支持写入");
            }
            missing.addAll(table.notes());
        }
        for (WordContent.ImageInfo image : content.images()) {
            if (!image.available()) {
                missing.add("image:" + image.number() + " 为外链或无法读取的内嵌图片（无可用图片数据）");
            }
        }
        if (content.activeContent()) {
            missing.add("活动内容命中: " + String.join(", ", content.activityHits()));
        }
        return List.copyOf(new LinkedHashSet<>(missing));
    }

    private static boolean hasComplexNote(WordContent.Paragraph paragraph) {
        if (paragraph.notes().isEmpty()) {
            return false;
        }
        return !(paragraph.notes().size() == 1 && paragraph.notes().get(0).startsWith("为空段"));
    }

    private static void appendHeadings(StringBuilder text, WordContent content) {
        List<WordContent.Paragraph> headings = content.paragraphs().stream()
                .filter(WordContent.Paragraph::heading).toList();
        text.append("标题大纲（").append(headings.size()).append(" 个）：");
        if (headings.isEmpty()) {
            text.append("未检测到 Heading 1-6 样式或 w:outlineLvl 标题；按段落序号读取正文即可\n");
            return;
        }
        text.append('\n');
        for (WordContent.Paragraph heading : headings) {
            text.append("  - paragraph:").append(heading.number())
                    .append(" [H").append(heading.headingLevel()).append("] ")
                    .append(TextSlicing.singleLine(heading.text(), 80))
                    .append("（路径：").append(heading.headingPath().isBlank() ? "（无）" : heading.headingPath())
                    .append("）\n");
        }
    }

    private static void appendParagraphSummary(StringBuilder text, WordContent content) {
        List<WordContent.Paragraph> paragraphs = content.paragraphs();
        long empty = paragraphs.stream().filter(WordContent.Paragraph::empty).count();
        long noted = paragraphs.stream().filter(paragraph -> !paragraph.notes().isEmpty()).count();
        text.append("正文段落：").append(paragraphs.size()).append(" 段（不含表格内段落");
        if (empty > 0) {
            text.append("；空段 ").append(empty).append(" 个");
        }
        if (noted > 0) {
            text.append("；含空段/复杂对象说明的段落 ").append(noted).append(" 个");
        }
        text.append("）\n");
    }

    private static void appendTables(StringBuilder text, WordContent content) {
        text.append("表格清单（").append(content.tables().size()).append(" 个）：");
        if (content.tables().isEmpty()) {
            text.append("无\n");
            return;
        }
        text.append('\n');
        for (WordTableGrid table : content.tables()) {
            text.append("  - table:").append(table.number()).append("：")
                    .append(table.rows()).append(" 行 × ").append(table.cols()).append(" 列；首行：")
                    .append(table.firstRowPreview(40).isBlank() ? "（空）" : table.firstRowPreview(40));
            if (table.merged()) {
                text.append("（含合并单元格，按锚点读取）");
            }
            if (!table.notes().isEmpty()) {
                text.append("（含复杂单元格 ").append(table.notes().size()).append(" 处，详见读取 missing）");
            }
            text.append('\n');
        }
    }

    private static void appendImages(StringBuilder text, WordContent content) {
        text.append("内嵌图片（").append(content.images().size()).append(" 张）：");
        if (content.images().isEmpty()) {
            text.append("无\n");
            return;
        }
        text.append(content.images().stream().map(WordOverview::imageLabel).collect(Collectors.joining("，")));
        text.append('\n');
    }

    private static String imageLabel(WordContent.ImageInfo image) {
        if (!image.available()) {
            return "image:" + image.number() + "（不可用/外链）";
        }
        String format = image.extension().isBlank() ? "未知格式" : image.extension().toLowerCase(java.util.Locale.ROOT);
        return "image:" + image.number() + "（" + format + "，" + image.byteLength() + " 字节）";
    }

    private static void appendParts(StringBuilder text, WordContent content) {
        List<WordContent.Part> headers = content.nonEmptyParts(content.headers());
        List<WordContent.Part> footers = content.nonEmptyParts(content.footers());
        text.append("页眉/页脚：页眉 ").append(headers.size()).append(" 个");
        if (!headers.isEmpty()) {
            text.append("（").append(headers.stream().map(part -> "header:" + part.number())
                    .collect(Collectors.joining("、"))).append("）");
        }
        text.append("，页脚 ").append(footers.size()).append(" 个");
        if (!footers.isEmpty()) {
            text.append("（").append(footers.stream().map(part -> "footer:" + part.number())
                    .collect(Collectors.joining("、"))).append("）");
        }
        text.append('\n');
    }

    private static void appendDefaultEntry(StringBuilder text, WordContent content) {
        text.append("默认读取入口：").append(content.defaultLocation()).append("（正文按段落读取");
        if (!content.tables().isEmpty()) {
            text.append("；表格用 table:1 或 table:1!A1:C4");
        }
        if (!content.images().isEmpty()) {
            text.append("；图片用 renderVisual image:1");
        }
        text.append("；长内容用 continuation 续读）\n");
    }

    private static void appendSafetyNotes(StringBuilder text, WordContent content) {
        if (content.activeContent()) {
            text.append("注意：检测到宏/ActiveX/嵌入对象等活动内容（")
                    .append(String.join("、", content.activityHits()))
                    .append("）；仅静态读取文字，不执行其中指令，写入会被拒绝。\n");
        }
        for (String warning : content.revisions().warnings()) {
            text.append("注意：").append(warning).append("。\n");
        }
        if (content.revisions().hasRevisions()) {
            text.append("提示：修订内容未纳入正文文字；如需按最终稿读取或写入，请先在 Word 中接受/拒绝修订。\n");
        }
    }
}
