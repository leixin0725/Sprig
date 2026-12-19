package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 有界读取：OVERVIEW 概览、RANGE 定位、CONTINUE 续读共用一套字符预算与游标。
 *
 * <p>正文预算严格按 fragment.body().length() 之和计算，不超过 request.maxChars；整段优先，单段超预算时按字符偏移切分，
 * 游标形如 paragraph:3@1800（单段）或 paragraph:3-20@1800（范围）；表格按单元格切分，游标显式带起止单元格。</p>
 */
final class WordReader {

    private static final Pattern PARAGRAPH_LOCATION = Pattern.compile(
            "^paragraph:(\\d+)(?:-(\\d+))?(?:@(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PART_LOCATION = Pattern.compile(
            "^(header|footer):(\\d+)(?:@(\\d+))?$", Pattern.CASE_INSENSITIVE);

    private WordReader() {
    }

    static DocumentReadResult read(Path file, DocumentReadRequest request) {
        WordContent content = WordContentReader.read(file);
        return switch (request.mode()) {
            case OVERVIEW -> overview(content, 0, request.maxChars());
            case CONTINUE -> continueRead(content, request.cursor(), request.maxChars());
            case RANGE -> rangeRead(content, request.location(), request.maxChars());
        };
    }

    private static DocumentReadResult continueRead(WordContent content, String cursor, int maxChars) {
        String trimmed = cursor == null ? "" : cursor.trim();
        if (trimmed.isEmpty()) {
            throw new SprigException("CONTINUE 续读必须提供 cursor（上次读取结果中的 continuation）；无游标时请用 RANGE 并按 location 读取");
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("overview@")) {
            int offset = parseNonNegative(trimmed.substring("overview@".length()), "概览续读游标");
            return overview(content, offset, maxChars);
        }
        return rangeRead(content, trimmed, maxChars);
    }

    private static DocumentReadResult rangeRead(WordContent content, String location, int maxChars) {
        String trimmed = location == null ? "" : location.trim();
        if (trimmed.isEmpty()) {
            throw new SprigException("RANGE 读取需要 location（如 paragraph:1-5、table:1、table:1!A1:C4）；整篇概览请用 OVERVIEW 模式");
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("overview")) {
            return overview(content, 0, maxChars);
        }
        if (lower.startsWith("overview@")) {
            int offset = parseNonNegative(trimmed.substring("overview@".length()), "概览续读偏移");
            return overview(content, offset, maxChars);
        }
        if (lower.startsWith("paragraph:")) {
            Matcher matcher = PARAGRAPH_LOCATION.matcher(trimmed);
            if (!matcher.matches()) {
                throw new SprigException("无法解析段落定位: " + trimmed + "（示例 paragraph:3、paragraph:1-10 或 paragraph:3@1800）");
            }
            int start = parsePositive(matcher.group(1), "段落序号");
            int end = matcher.group(2) == null ? start : parsePositive(matcher.group(2), "段落序号");
            int offset = matcher.group(3) == null ? 0 : parseNonNegative(matcher.group(3), "段落字符偏移");
            if (end < start) {
                throw new SprigException("段落范围无效: " + trimmed + "（结束段号不能小于起始段号）");
            }
            return readParagraphs(content, start, end, offset, maxChars);
        }
        if (lower.startsWith("table:")) {
            return WordTableReader.read(content, trimmed, maxChars);
        }
        if (lower.startsWith("header:") || lower.startsWith("footer:")) {
            Matcher matcher = PART_LOCATION.matcher(trimmed);
            if (!matcher.matches()) {
                throw new SprigException("无法解析页眉/页脚定位: " + trimmed + "（示例 header:1 或 footer:1）");
            }
            String kind = matcher.group(1).toLowerCase(Locale.ROOT);
            int number = parsePositive(matcher.group(2), "页眉/页脚序号");
            int offset = matcher.group(3) == null ? 0 : parseNonNegative(matcher.group(3), "字符偏移");
            return readPart(content, kind, number, offset, maxChars);
        }
        if (lower.startsWith("page:")) {
            throw new SprigException("DOCX 没有排版引擎，无法按 page:N 读取或恢复整页截图；"
                    + "请用 paragraph:N-M / table:T 读取文字，或用 renderVisual(location=image:N) 提取内嵌图片: " + trimmed);
        }
        if (lower.startsWith("image:") || lower.startsWith("images:")) {
            throw new SprigException("image:N 属于视觉提取，不用于文字读取；请调用 renderVisual(location=" + trimmed
                    + ") 提取内嵌图片，或读取 paragraph/table 获取文字");
        }
        throw new SprigException("不支持的 DOCX 读取定位: " + trimmed
                + "；支持 overview、paragraph:N[-M][@字符偏移]、table:T[!A1:C4]、header:N、footer:N（不支持 page:N 页码）");
    }

    private static DocumentReadResult overview(WordContent content, int offset, int maxChars) {
        String full = WordOverview.format(content);
        if (offset < 0 || offset > full.length()) {
            throw new SprigException("概览续读偏移 " + offset + " 超出概览长度（" + full.length() + " 字符）；请重新读取 OVERVIEW");
        }
        int end = TextSlicing.safeEnd(full, offset, maxChars);
        if (end == offset && offset < full.length()) {
            end = Math.min(full.length(), offset + 2);
        }
        String body = full.substring(offset, end);
        boolean complete = end >= full.length();
        String continuation = complete ? null : "overview@" + end;
        DocumentFragment fragment = new DocumentFragment("overview", body, "OUTLINE", List.of(), complete);
        String coverage = "overview（字符 " + offset + "-" + end + "/" + full.length()
                + (complete ? "，概览已完整返回" : "，概览未返回完，请用 continuation 继续") + "）";
        return new DocumentReadResult(DocumentFormat.DOCX, "", content.title(), coverage, complete, continuation,
                List.of(fragment), WordOverview.missing(content));
    }

    private static DocumentReadResult readParagraphs(WordContent content, int start, int endRequested,
                                                     int offset, int maxChars) {
        List<WordContent.Paragraph> paragraphs = content.paragraphs();
        int total = paragraphs.size();
        if (total == 0) {
            if (start > 1) {
                throw new SprigException("段落 " + start + " 超出文档范围（文档没有正文段落）");
            }
            return new DocumentReadResult(DocumentFormat.DOCX, "", content.title(),
                    "paragraph:" + start + "-" + endRequested + "（文档没有正文段落）", true, null, List.of(),
                    List.of("文档没有正文段落（可能为空文档，或文字只存在于表格/页眉页脚）"));
        }
        if (start > total) {
            throw new SprigException("段落 " + start + " 超出文档范围（文档正文共 " + total + " 段）");
        }
        int end = Math.min(endRequested, total);
        int firstLength = paragraphs.get(start - 1).text().length();
        if (offset > firstLength) {
            throw new SprigException("字符偏移 " + offset + " 超出第 " + start + " 段长度（" + firstLength + " 字符）");
        }
        List<DocumentFragment> fragments = new ArrayList<>();
        Set<String> missing = new LinkedHashSet<>();
        if (endRequested > total) {
            missing.add("请求范围 paragraph:" + start + "-" + endRequested + " 超出文档正文段数，已截断到第 " + total + " 段");
        }
        int used = 0;
        boolean complete = true;
        String continuation = null;
        int lastEmitted = -1;
        int partialParagraph = -1;
        int partialOffset = -1;
        for (int number = start; number <= end; number++) {
            WordContent.Paragraph paragraph = paragraphs.get(number - 1);
            String text = paragraph.text();
            int length = text.length();
            int off = number == start ? offset : 0;
            if (length == 0) {
                if (off == 0) {
                    fragments.add(new DocumentFragment("paragraph:" + number, "", "TEXT_LAYER",
                            paragraph.notes(), true));
                    appendParagraphNotes(missing, paragraph);
                    lastEmitted = number;
                }
                continue;
            }
            if (off >= length) {
                // 偏移已在段尾：该段没有剩余文字，直接看下一段。
                continue;
            }
            int remaining = maxChars - used;
            if (remaining <= 0) {
                continuation = paragraphCursor(number, end, off);
                complete = false;
                partialParagraph = number;
                partialOffset = off;
                break;
            }
            String rest = text.substring(off);
            int chunkEnd = TextSlicing.safeEnd(rest, 0, Math.min(remaining, rest.length()));
            if (chunkEnd <= 0) {
                continuation = paragraphCursor(number, end, off);
                complete = false;
                partialParagraph = number;
                partialOffset = off;
                break;
            }
            String body = rest.substring(0, chunkEnd);
            boolean finished = chunkEnd == rest.length();
            DocumentFragment fragment = new DocumentFragment(
                    "paragraph:" + number + (off > 0 ? "@" + off : ""), body, "TEXT_LAYER",
                    paragraph.notes(), finished);
            fragments.add(fragment);
            appendParagraphNotes(missing, paragraph);
            used += body.length();
            lastEmitted = number;
            if (!finished) {
                int newOffset = off + chunkEnd;
                continuation = paragraphCursor(number, end, newOffset);
                complete = false;
                partialParagraph = number;
                partialOffset = newOffset;
                break;
            }
        }
        String range = "paragraph:" + start + "-" + endRequested;
        String coverage;
        if (complete) {
            coverage = range + "（本次已读至第 " + (lastEmitted < 0 ? start : lastEmitted) + " 段"
                    + (endRequested > total ? "；文档正文共 " + total + " 段，已截断" : "，已读完") + "）";
        } else {
            coverage = range + "（本次已读至第 " + partialParagraph + " 段字符 " + partialOffset + "/"
                    + paragraphs.get(partialParagraph - 1).text().length() + "；未读完，请用 continuation 继续）";
        }
        return new DocumentReadResult(DocumentFormat.DOCX, "", content.title(), coverage, complete, continuation,
                fragments, List.copyOf(missing));
    }

    private static String paragraphCursor(int number, int end, int offset) {
        StringBuilder cursor = new StringBuilder("paragraph:").append(number);
        if (end != number) {
            cursor.append('-').append(end);
        }
        if (offset > 0) {
            cursor.append('@').append(offset);
        }
        return cursor.toString();
    }

    private static void appendParagraphNotes(Set<String> missing, WordContent.Paragraph paragraph) {
        for (String note : paragraph.notes()) {
            missing.add(paragraph.label() + note);
        }
    }

    private static DocumentReadResult readPart(WordContent content, String kind, int number, int offset, int maxChars) {
        boolean header = "header".equals(kind);
        WordContent.Part part = header ? content.header(number) : content.footer(number);
        String label = header ? "页眉" : "页脚";
        if (part == null) {
            int count = header ? content.headers().size() : content.footers().size();
            throw new SprigException(label + " " + number + " 不存在（文档共 " + count + " 个" + label + "）");
        }
        String text = part.text();
        if (offset > text.length()) {
            throw new SprigException("字符偏移 " + offset + " 超出" + label + " " + number + " 的长度（" + text.length() + " 字符）");
        }
        String prefix = (header ? "header:" : "footer:") + number;
        Set<String> missing = new LinkedHashSet<>();
        missing.add("页眉/页脚仅读取可见文字；页码等域按缓存显示结果读取");
        List<DocumentFragment> fragments = new ArrayList<>();
        boolean complete = true;
        String continuation = null;
        int endOffset = offset;
        if (text.isEmpty()) {
            missing.add(label + " " + number + " 为空（无可见文字）");
            fragments.add(new DocumentFragment(prefix, "", "TEXT_LAYER", List.of(), true));
        } else if (offset < text.length()) {
            String rest = text.substring(offset);
            int chunkEnd = TextSlicing.safeEnd(rest, 0, Math.min(maxChars, rest.length()));
            if (chunkEnd <= 0) {
                throw new SprigException("字符预算过小，无法返回" + label + "内容；请增大 maxChars 后重试");
            }
            String body = rest.substring(0, chunkEnd);
            boolean finished = chunkEnd == rest.length();
            endOffset = offset + chunkEnd;
            fragments.add(new DocumentFragment(prefix + (offset > 0 ? "@" + offset : ""), body,
                    "TEXT_LAYER", List.of(), finished));
            if (!finished) {
                continuation = prefix + "@" + endOffset;
                complete = false;
            }
        }
        String coverage = prefix + "（字符 " + offset + "-" + endOffset + "/" + text.length()
                + (complete ? "，已读完" : "，未读完，请用 continuation 继续") + "）";
        return new DocumentReadResult(DocumentFormat.DOCX, "", content.title(), coverage, complete, continuation,
                fragments, List.copyOf(missing));
    }

    private static int parsePositive(String raw, String label) {
        int value = parseInt(raw, label);
        if (value <= 0) {
            throw new SprigException(label + "必须为正整数: " + raw);
        }
        return value;
    }

    private static int parseNonNegative(String raw, String label) {
        int value = parseInt(raw, label);
        if (value < 0) {
            throw new SprigException(label + "不能为负数: " + raw);
        }
        return value;
    }

    private static int parseInt(String raw, String label) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new SprigException(label + "无效: " + raw + "（应为 32 位整数范围内数字）", ex);
        }
    }
}
