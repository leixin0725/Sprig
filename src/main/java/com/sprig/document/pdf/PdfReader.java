package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.document.support.TextSlicing;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PDF 检查与读取：概览（元数据、书签、印刷页标签、首几页预览）、范围读取与按字符偏移续读。
 * 正文预算只统计片段 body；续读游标 page:N@offset（跨页时附带 -end）不透明，调用方原样回传即可。
 */
final class PdfReader {

    static final String TEXT_LAYER = "TEXT_LAYER";
    static final String OUTLINE = "OUTLINE";

    private static final int INSPECT_FIRST_PAGES = 3;
    private static final int OVERVIEW_PREVIEW_PAGES = 3;
    private static final int MIN_SLICE = 160;
    private static final int SUMMARY_CAP = 360;
    private static final int BOOKMARK_CAP = 1400;
    private static final int EXCERPT_CHARS = 80;
    private static final Pattern CURSOR = Pattern.compile("^page:(\\d+)@(\\d+)(?:-(\\d+))?$");
    private static final Pattern RANGE_WITH_OFFSET = Pattern.compile("(?i)^page\\s*:\\s*(\\d+)\\s*@\\s*(\\d+)$");

    private record Cursor(int page, int offset, int endPage) {
    }

    private record Chunk(List<DocumentFragment> fragments, List<String> missing, boolean complete,
                         String continuation, int lastCoveredPage, boolean partialLastPage) {
    }

    DocumentInspection inspect(Path file) {
        try (PDDocument document = PdfFiles.open(file)) {
            int pageCount = document.getNumberOfPages();
            List<String> warnings = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            PdfSecurity.Report security = PdfSecurity.inspect(document);
            addSecurityNotes(security, warnings);
            PdfPageLabels.Labels labels = PdfPageLabels.read(document, pageCount);
            if (labels.error() != null) {
                missing.add("印刷页标签解析失败：" + labels.error());
            } else if (labels.present()) {
                warnings.add("含印刷页标签（如 " + PdfPageLabels.firstLabel(labels)
                        + "）；读取结果会同时标注物理页码与印刷页标签");
            }
            List<PdfText.PageText> samples = new ArrayList<>();
            for (int page : inspectSamplePages(pageCount)) {
                PdfText.PageText text = PdfText.read(document, page);
                samples.add(text);
                if (text.hasText() && !text.caution().isEmpty()) warnings.add("第 " + page + " 页" + text.caution());
                if (text.failed()) {
                    missing.add(PdfText.extractFailedMessage(page));
                } else if (!text.hasText()) {
                    missing.add(PdfText.noTextMessage(page));
                } else if (text.garbled()) {
                    warnings.add("第 " + page + " 页抽取文本可能乱码；可用 mode=visual 视觉识别核对");
                    missing.add(PdfText.garbledMessage(page));
                }
            }
            boolean hasTextLayer = samples.stream().anyMatch(PdfText.PageText::hasText);
            if (!hasTextLayer) {
                warnings.add("未检测到文字层，可能为扫描件或纯图片 PDF；可对页面使用 mode=visual 视觉识别（仅作为模型输入）");
                missing.add("文档未检测到文字层，可能为扫描件；可对页面使用 mode=visual 逐页识别（仅作为模型输入）");
            } else if (samples.stream().anyMatch(text -> text.failed() || !text.hasText())) {
                warnings.add("部分页面无文字层或抽取失败，可能是扫描页；可对对应页使用 mode=visual 视觉识别（仅作为模型输入）");
            }
            String excerpt = samples.isEmpty() ? "" : excerptOf(samples.get(0));
            return new DocumentInspection(DocumentFormat.PDF, PdfFiles.name(file), sizeOf(file), pageCount,
                    security.javaScript(), hasTextLayer, "page:1", excerpt, warnings, missing);
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, file);
        }
    }

    DocumentReadResult read(Path file, DocumentReadRequest request) {
        if (request == null) {
            throw new SprigException("读取请求不能为空");
        }
        try (PDDocument document = PdfFiles.open(file)) {
            int pageCount = document.getNumberOfPages();
            int maxChars = Math.max(500, request.maxChars());
            return switch (request.mode()) {
                case OVERVIEW -> overview(document, pageCount, maxChars);
                case RANGE -> readRange(document, pageCount, request, maxChars);
                case CONTINUE -> continueRead(document, pageCount, request, maxChars);
            };
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, file);
        }
    }

    private DocumentReadResult readRange(PDDocument document, int pageCount, DocumentReadRequest request, int maxChars) {
        String location = request.location() == null ? "" : request.location().strip();
        PdfPageRanges.PageRange range;
        int offset = 0;
        Matcher offsetMatcher = RANGE_WITH_OFFSET.matcher(location);
        if (offsetMatcher.matches()) {
            // 允许从 page:N@offset 直接开始读某页后半段；后续仍用返回的 continuation 续读。
            int page;
            try {
                page = Integer.parseInt(offsetMatcher.group(1));
                offset = Integer.parseInt(offsetMatcher.group(2));
            } catch (NumberFormatException ex) {
                throw new SprigException("页码范围数值过大: \"" + location + "\"", ex);
            }
            range = new PdfPageRanges.PageRange(page, page);
        } else {
            range = PdfPageRanges.parseLocation(location);
        }
        PdfPageRanges.requireWithin(range, pageCount);
        PdfPageLabels.Labels labels = PdfPageLabels.read(document, pageCount);
        Chunk chunk = readPages(document, range.first(), range.last(), offset, maxChars);
        String coverage = coverageFor(range, pageCount, labels, chunk);
        return result(document, coverage, chunk);
    }

    private DocumentReadResult continueRead(PDDocument document, int pageCount, DocumentReadRequest request,
                                            int maxChars) {
        if (request.cursor() == null || request.cursor().isBlank()) {
            throw new SprigException("CONTINUE 模式需要提供 continuation 游标（上次读取结果返回的 continuation）");
        }
        Cursor cursor = parseCursor(request.cursor(), pageCount);
        PdfPageRanges.PageRange range = new PdfPageRanges.PageRange(cursor.page(), cursor.endPage());
        PdfPageLabels.Labels labels = PdfPageLabels.read(document, pageCount);
        Chunk chunk = readPages(document, cursor.page(), cursor.endPage(), cursor.offset(), maxChars);
        String coverage = coverageFor(range, pageCount, labels, chunk);
        return result(document, coverage, chunk);
    }

    private DocumentReadResult result(PDDocument document, String coverage, Chunk chunk) {
        return new DocumentReadResult(DocumentFormat.PDF, "", titleOf(document), coverage, chunk.complete(),
                chunk.continuation(), chunk.fragments(), chunk.missing());
    }

    private DocumentReadResult overview(PDDocument document, int pageCount, int maxChars) {
        String title = titleOf(document);
        PdfPageLabels.Labels labels = PdfPageLabels.read(document, pageCount);
        PdfOutline.Result outline = PdfOutline.read(document);
        List<DocumentFragment> fragments = new ArrayList<>();
        List<String> missing = new ArrayList<>(outline.missing());
        if (labels.error() != null) {
            missing.add("印刷页标签解析失败：" + labels.error());
        }
        boolean complete = true;
        int used = 0;
        String summary = summaryText(title, pageCount, labels, outline.bookmarks().size());
        int summaryCap = Math.min(maxChars, Math.min(SUMMARY_CAP, Math.max(160, maxChars / 4)));
        boolean summaryClipped = summary.length() > summaryCap;
        String summaryBody = summaryClipped
                ? TextSlicing.clip(summary, Math.max(1, summaryCap - 1)) + "…" : summary;
        fragments.add(new DocumentFragment("page:1", summaryBody, OUTLINE, List.of(), !summaryClipped));
        used += summaryBody.length();
        if (summaryClipped) {
            missing.add("概览头部信息过长，已截断；完整标题见读取结果 title 字段，物理页数与标签见 coverage");
            complete = false;
        }
        used += appendBookmarks(outline.bookmarks(), fragments, missing, maxChars - used);
        if (!bookmarksListed(outline, fragments)) {
            complete = false;
        }
        int previewEnd = Math.min(OVERVIEW_PREVIEW_PAGES, pageCount);
        Chunk preview = readPages(document, 1, previewEnd, 0, maxChars - used);
        fragments.addAll(preview.fragments());
        missing.addAll(preview.missing());
        if (preview.continuation() != null) {
            complete = false;
        }
        if (preview.fragments().isEmpty()) {
            missing.add("前 " + previewEnd + " 页均无文字层，文档可能为扫描件；可对页面使用 mode=visual 视觉识别");
        }
        int shownEnd = preview.continuation() == null
                ? previewEnd
                : Math.max(1, Math.min(previewEnd, preview.lastCoveredPage() >= 1 ? preview.lastCoveredPage() : 1));
        PdfPageRanges.PageRange previewRange = new PdfPageRanges.PageRange(1, shownEnd);
        String coverage = PdfPageRanges.coverage(previewRange, pageCount, labels.values());
        if (preview.continuation() != null) {
            coverage += "；本次读至" + PdfPageRanges.describe(1, shownEnd)
                    + (preview.partialLastPage() ? "（末页未读完）" : "") + "；续读见 continuation";
        }
        return new DocumentReadResult(DocumentFormat.PDF, "", title, coverage, complete,
                preview.continuation(), List.copyOf(fragments), List.copyOf(missing));
    }

    private int appendBookmarks(List<PdfOutline.Bookmark> bookmarks, List<DocumentFragment> fragments,
                                List<String> missing, int remainingChars) {
        int budget = Math.min(BOOKMARK_CAP, Math.max(0, remainingChars * 3 / 10));
        int used = 0;
        int listed = 0;
        for (PdfOutline.Bookmark bookmark : bookmarks) {
            String body = bookmarkBody(bookmark);
            if (used + body.length() > budget) {
                break;
            }
            String location = bookmark.resolved() ? pageLocation(bookmark.page()) : "outline";
            fragments.add(new DocumentFragment(location, body, OUTLINE, List.of(), true));
            used += body.length();
            listed++;
        }
        if (listed < bookmarks.size()) {
            missing.add("书签目录共 " + bookmarks.size() + " 条，概览仅列出前 " + listed
                    + " 条；可用 search 按书签标题检索或直接读取目标页");
        }
        return used;
    }

    private static boolean bookmarksListed(PdfOutline.Result outline, List<DocumentFragment> fragments) {
        long listed = fragments.stream().filter(fragment -> OUTLINE.equals(fragment.extraction())).count() - 1;
        return listed >= outline.bookmarks().size();
    }

    private static String summaryText(String title, int pageCount, PdfPageLabels.Labels labels, int bookmarkCount) {
        String displayTitle = title.isBlank() ? "（未设置）"
                : (title.length() > 80 ? TextSlicing.clip(title, 79) + "…" : title);
        return "PDF 文档概览\n"
                + "文档标题：" + displayTitle + "\n"
                + "物理页数：" + pageCount + " 页\n"
                + "印刷页标签：" + PdfPageLabels.summary(labels, pageCount) + "\n"
                + "书签目录：" + (bookmarkCount > 0 ? bookmarkCount + " 条（见 OUTLINE 片段）" : "无");
    }

    private static String bookmarkBody(PdfOutline.Bookmark bookmark) {
        String indent = "  ".repeat(Math.max(0, Math.min(bookmark.depth() - 1, 6)));
        if (bookmark.resolved()) {
            return "目录书签：" + indent + bookmark.title() + " → page:" + bookmark.page();
        }
        return "目录书签：" + indent + bookmark.title() + " → 目标页无法解析";
    }

    /**
     * 从 startPage..endPage 顺序取正文，最多消耗 maxChars 个字符。整页能放下就整页给；长页优先在换行或句读处切，
     * 避免切断代理对；切点写入 continuation，下一次从该页该偏移继续，因此所有片段拼接后与原文完全一致。
     */
    private Chunk readPages(PDDocument document, int startPage, int endPage, int startOffset, int maxChars) {
        List<DocumentFragment> fragments = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        PdfPageHints hints = new PdfPageHints();
        int remaining = maxChars;
        int page = startPage;
        int offset = startOffset;
        int lastCoveredPage = startPage - 1;
        boolean partialLastPage = false;
        String continuation = null;
        while (page <= endPage) {
            PdfText.PageText pageText = PdfText.read(document, page);
            if (pageText.failed()) {
                if (offset > 0) {
                    throw new SprigException("续读游标已失效：第 " + page + " 页无法抽取文字，请重新读取该页");
                }
                missing.add(PdfText.extractFailedMessage(page));
                lastCoveredPage = page;
                page++;
                continue;
            }
            String text = pageText.text();
            if (offset > text.length()) {
                throw new SprigException("续读游标已失效：第 " + page + " 页的文字长度小于游标偏移 " + offset + "，请重新读取");
            }
            if (text.isEmpty()) {
                if (offset > 0) {
                    throw new SprigException("续读游标已失效：第 " + page + " 页没有文字层，请重新读取该页");
                }
                missing.add(pageText.drawing() ? PdfText.noTextMessage(page)
                        : "第 " + page + " 页无文字层，未发现可见内容");
                lastCoveredPage = page;
                page++;
                continue;
            }

            if (offset >= text.length()) {
                lastCoveredPage = page;
                page++;
                offset = 0;
                continue;
            }
            int available = text.length() - offset;
            if (available <= remaining) {
                String body = text.substring(offset);
                hints.add(pageText);
                fragments.add(new DocumentFragment(pageLocation(page), body, TEXT_LAYER, List.of(), true));
                remaining -= body.length();
                lastCoveredPage = page;
                page++;
                offset = 0;
                continue;
            }
            if (offset == 0 && !fragments.isEmpty() && remaining < MIN_SLICE) {
                continuation = cursor(page, 0, endPage);
                break;
            }
            if (remaining <= 0) {
                continuation = cursor(page, offset, endPage);
                break;
            }
            int cut = smartCut(text, offset, remaining);
            String body = text.substring(offset, cut);
            hints.add(pageText);
            fragments.add(new DocumentFragment(pageLocation(page), body, TEXT_LAYER, List.of(), false));
            remaining -= body.length();
            lastCoveredPage = page;
            continuation = cursor(page, cut, endPage);
            partialLastPage = true;
            break;
        }
        missing.addAll(hints.messages());
        return new Chunk(List.copyOf(fragments), List.copyOf(missing), continuation == null, continuation,
                lastCoveredPage, partialLastPage);
    }

    /** 在 hardEnd 之前的后 30% 内优先找换行或句读/空格断点；找不到才硬切，并保证不拆代理对、始终有进展。 */
    static int smartCut(String text, int start, int budget) {
        int hardEnd = TextSlicing.safeEnd(text, start, budget);
        if (hardEnd <= start || hardEnd >= text.length()) {
            return hardEnd;
        }
        int length = hardEnd - start;
        int minBreak = start + Math.max(1, length * 7 / 10);
        for (int index = hardEnd - 1; index >= minBreak; index--) {
            if (text.charAt(index) == '\n') {
                return index + 1;
            }
        }
        int window = Math.max(minBreak, hardEnd - 24);
        for (int index = hardEnd - 1; index >= window; index--) {
            char ch = text.charAt(index);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '，' || ch == '、' || ch == ' '
                    || ch == ';' || ch == ',') {
                return index + 1;
            }
        }
        return hardEnd;
    }

    private static String coverageFor(PdfPageRanges.PageRange range, int pageCount, PdfPageLabels.Labels labels,
                                      Chunk chunk) {
        String base = PdfPageRanges.coverage(range, pageCount, labels.values());
        if (chunk.continuation() == null) {
            return base;
        }
        if (chunk.lastCoveredPage() >= range.first()) {
            base += "；本次读至第 " + chunk.lastCoveredPage() + " 页"
                    + (chunk.partialLastPage() ? "（未读完）" : "");
        }
        return base + "；续读见 continuation";
    }

    private static Cursor parseCursor(String raw, int pageCount) {
        String value = raw == null ? "" : raw.strip();
        Matcher matcher = CURSOR.matcher(value);
        if (!matcher.matches()) {
            throw new SprigException("无法识别的续读游标 \"" + value
                    + "\"；请原样传入上次读取结果返回的 continuation（格式如 page:12@2400）");
        }
        int page;
        int offset;
        int endPage;
        try {
            page = Integer.parseInt(matcher.group(1));
            offset = Integer.parseInt(matcher.group(2));
            endPage = matcher.group(3) == null ? page : Integer.parseInt(matcher.group(3));
        } catch (NumberFormatException ex) {
            throw new SprigException("续读游标数值过大: \"" + value + "\"", ex);
        }
        if (page < 1 || endPage < page || endPage > pageCount) {
            throw new SprigException("续读游标超出文档范围: \"" + value + "\"（文档共 " + pageCount + " 页）；请重新读取");
        }
        return new Cursor(page, offset, endPage);
    }

    private static String cursor(int page, int offset, int endPage) {
        return "page:" + page + "@" + offset + (page == endPage ? "" : "-" + endPage);
    }

    static String pageLocation(int page) {
        return "page:" + page;
    }

    private static String titleOf(PDDocument document) {
        try {
            String title = document.getDocumentInformation().getTitle();
            return title == null ? "" : title.replace('\r', ' ').replace('\n', ' ').strip();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static String excerptOf(PdfText.PageText text) {
        if (text == null || !text.hasText()) {
            return "";
        }
        return TextSlicing.singleLine(text.text(), EXCERPT_CHARS);
    }

    private static List<Integer> inspectSamplePages(int pageCount) {
        LinkedHashSet<Integer> pages = new LinkedHashSet<>();
        for (int page = 1; page <= Math.min(INSPECT_FIRST_PAGES, pageCount); page++) {
            pages.add(page);
        }
        if (pageCount > INSPECT_FIRST_PAGES) {
            pages.add(Math.max(1, pageCount / 2));
            pages.add(pageCount);
        }
        return List.copyOf(pages);
    }

    private static void addSecurityNotes(PdfSecurity.Report security, List<String> warnings) {
        if (security.error() != null) {
            warnings.add("无法确认 PDF 签名状态（" + security.error() + "）；写入操作将被拒绝");
        } else if (security.signed()) {
            warnings.add("PDF 已包含数字签名；任何修改或表单填写都会破坏签名并被拒绝，只读读取不受影响");
        } else if (security.signatureField()) {
            warnings.add("PDF 含签名域（尚未签名）；修改或表单填写会被拒绝，以免破坏签名结构");
        }
        if (security.javaScript()) {
            warnings.add("检测到 PDF 内含 JavaScript 脚本动作；不会执行脚本，已标记为活动内容，写入将被拒绝");
        }
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            return 0L;
        }
    }
}
