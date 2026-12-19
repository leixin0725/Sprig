package com.sprig.document.legacy.word;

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
 * 旧版 DOC 有界读取：段落段落序号（1 起）、长段落 @offset 续读、基础表格 table:T[!A1:C4]、概览与游标。
 * 正文预算严格按 fragment.body() 字符数之和计算，不超过 maxChars；不编页码、不做整页渲染。
 */
final class LegacyWordReader {

    private static final Pattern PARAGRAPH_LOCATION = Pattern.compile(
            "^paragraph:(\\d+)(?:-(\\d+))?(?:@(\\d+))?$", Pattern.CASE_INSENSITIVE);

    private LegacyWordReader() {
    }

    static DocumentReadResult read(Path file, DocumentReadRequest request) {
        LegacyWordContent content = LegacyWordContentReader.read(file);
        return switch (request.mode()) {
            case OVERVIEW -> overview(content, 0, request.maxChars());
            case CONTINUE -> continueRead(content, request.cursor(), request.maxChars());
            case RANGE -> rangeRead(content, request.location(), request.maxChars());
        };
    }

    private static DocumentReadResult continueRead(LegacyWordContent content, String cursor, int maxChars) {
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

    private static DocumentReadResult rangeRead(LegacyWordContent content, String location, int maxChars) {
        String trimmed = location == null ? "" : location.trim();
        if (trimmed.isEmpty()) {
            throw new SprigException("RANGE 读取需要 location（如 paragraph:1-5、paragraph:6@1800、table:1 或 table:1!A1:C4）；整篇概览请用 OVERVIEW 模式");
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
                throw new SprigException("无法解析段落定位: " + trimmed + "（示例 paragraph:3、paragraph:1-10 或 paragraph:6@1800）");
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
            return LegacyWordTableReader.read(content, trimmed, maxChars);
        }
        if (lower.startsWith("page:")) {
            throw new SprigException("旧版 DOC 没有排版引擎，无法按 page:N 读取或恢复整页截图；"
                    + "请用 paragraph:N-M 读取段落文字，或用 renderVisual(location=image:N) 尝试提取内嵌图片: " + trimmed);
        }
        if (lower.startsWith("header:") || lower.startsWith("footer:")) {
            throw new SprigException("旧版 DOC 暂不读取页眉页脚（HWPF 提取会重复/不稳定）；" + trimmed + " 请用 Word/WPS 查看");
        }
        if (lower.startsWith("image:") || lower.startsWith("images:")) {
            throw new SprigException("image:N 属于视觉提取，不用于文字读取；请调用 renderVisual(location=" + trimmed
                    + ") 尝试提取内嵌图片");
        }
        throw new SprigException("不支持的旧版 DOC 读取定位: " + trimmed
                + "；支持 overview、paragraph:N[-M][@字符偏移]、table:T[!A1:C4]（不支持 page:N 页码与页眉页脚）");
    }

    private static DocumentReadResult overview(LegacyWordContent content, int offset, int maxChars) {
        String full = overviewText(content);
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
        List<String> missing = new ArrayList<>(content.generalMissing());
        long empty = content.paragraphs().stream().filter(LegacyWordContent.Paragraph::empty).count();
        if (empty > 0) {
            missing.add("有 " + empty + " 个空段（已计入正文段落数，无有效文字）");
        }
        return new DocumentReadResult(DocumentFormat.DOC, "", content.title(), coverage, complete, continuation,
                List.of(fragment), List.copyOf(new LinkedHashSet<>(missing)));
    }

    private static String overviewText(LegacyWordContent content) {
        StringBuilder text = new StringBuilder();
        text.append("旧版 DOC 概览：").append(content.fileName()).append('\n');
        long inTable = content.paragraphs().stream().filter(LegacyWordContent.Paragraph::inTable).count();
        long empty = content.paragraphs().stream().filter(LegacyWordContent.Paragraph::empty).count();
        text.append("正文段落：").append(content.paragraphs().size())
                .append(" 段（按 HWPF 段落顺序，含表格单元格内段落 ").append(inTable).append(" 段");
        if (empty > 0) {
            text.append("；空段 ").append(empty).append(" 个");
        }
        text.append("）\n");
        text.append("表格清单（").append(content.tables().size()).append(" 个）：");
        if (content.tables().isEmpty()) {
            text.append("无（或 HWPF 无法识别）\n");
        } else {
            text.append('\n');
            for (LegacyWordContent.TableData table : content.tables()) {
                text.append("  - table:").append(table.number()).append("：").append(table.rowCount()).append(" 行 × ")
                        .append(table.colCount()).append(" 列；首行：")
                        .append(table.firstRowPreview().isBlank() ? "（空）" : table.firstRowPreview());
                if (table.merged()) {
                    text.append("（含合并单元格，按物理单元格顺序尽力读取）");
                }
                text.append('\n');
            }
        }
        text.append("内嵌图片（").append(content.images().size()).append(" 张）：");
        if (content.images().isEmpty()) {
            text.append("无\n");
        } else {
            List<String> parts = new ArrayList<>();
            for (LegacyWordContent.ImageInfo image : content.images()) {
                if (!image.available()) {
                    parts.add("image:" + image.number() + "（不可用）");
                } else {
                    String format = image.extension().isBlank() ? "未知格式" : image.extension().toLowerCase(Locale.ROOT);
                    parts.add("image:" + image.number() + "（" + format + "，" + image.byteLength() + " 字节）");
                }
            }
            text.append(String.join("，", parts)).append('\n');
        }
        text.append("默认读取入口：").append(content.defaultLocation())
                .append("（按段落序号读取；长段落用 continuation 续读");
        if (!content.tables().isEmpty()) {
            text.append("；表格用 table:1 或 table:1!A1:C4");
        }
        if (!content.images().isEmpty()) {
            text.append("；图片用 renderVisual image:1");
        }
        text.append("）\n");
        if (content.activeContent()) {
            text.append("注意：检测到宏或活动内容；旧版 DOC 仅允许只读，不执行其中指令，写入一律拒绝。\n");
        }
        return text.toString().stripTrailing();
    }

    private static DocumentReadResult readParagraphs(LegacyWordContent content, int start, int endRequested,
                                                     int offset, int maxChars) {
        List<LegacyWordContent.Paragraph> paragraphs = content.paragraphs();
        int total = paragraphs.size();
        if (total == 0) {
            if (start > 1) {
                throw new SprigException("段落 " + start + " 超出文档范围（文档没有可读正文段落）");
            }
            return new DocumentReadResult(DocumentFormat.DOC, "", content.title(),
                    "paragraph:" + start + "-" + endRequested + "（文档没有可读正文段落）", true, null, List.of(),
                    List.of("文档没有可读正文段落（可能为空文档或内容全在未支持的复杂对象中）"));
        }
        if (start > total) {
            throw new SprigException("段落 " + start + " 超出文档范围（文档共 " + total + " 段，1 起编号）");
        }
        int end = Math.min(endRequested, total);
        int firstLength = paragraphs.get(start - 1).text().length();
        if (offset > firstLength) {
            throw new SprigException("字符偏移 " + offset + " 超出第 " + start + " 段长度（" + firstLength + " 字符）");
        }
        List<DocumentFragment> fragments = new ArrayList<>();
        Set<String> missing = new LinkedHashSet<>();
        if (endRequested > total) {
            missing.add("请求范围 paragraph:" + start + "-" + endRequested + " 超出文档段数，已截断到第 " + total + " 段");
        }
        int used = 0;
        boolean complete = true;
        String continuation = null;
        int lastEmitted = -1;
        int partialParagraph = -1;
        int partialOffset = -1;
        for (int number = start; number <= end; number++) {
            LegacyWordContent.Paragraph paragraph = paragraphs.get(number - 1);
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
            fragments.add(new DocumentFragment("paragraph:" + number + (off > 0 ? "@" + off : ""), body,
                    "TEXT_LAYER", paragraph.notes(), finished));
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
                    + (endRequested > total ? "；文档共 " + total + " 段，已截断" : "，已读完") + "）";
        } else {
            coverage = range + "（本次已读至第 " + partialParagraph + " 段字符 " + partialOffset + "/"
                    + paragraphs.get(partialParagraph - 1).text().length() + "；未读完，请用 continuation 继续）";
        }
        return new DocumentReadResult(DocumentFormat.DOC, "", content.title(), coverage, complete, continuation,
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

    private static void appendParagraphNotes(Set<String> missing, LegacyWordContent.Paragraph paragraph) {
        for (String note : paragraph.notes()) {
            missing.add(paragraph.label() + note);
        }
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
