package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.document.support.TextSlicing;
import org.apache.pdfbox.pdmodel.PDDocument;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PDF 定向检索：书签标题命中（目录书签）优先，其后按物理页顺序给出正文命中（每页一条）。
 * 每次调用完整扫描请求范围后再按 maxHits / maxChars 切分，因此 searchedRange 是真实已查范围；
 * 还有未返回命中时 complete=false 并给出 continuation（search:first-last@nextHitIndex）。
 */
final class PdfSearcher {

    private static final String KIND_OUTLINE = "目录书签";
    private static final String KIND_BODY = "正文";
    private static final int EXCERPT_MIN = 80;
    private static final int EXCERPT_MAX = 160;
    private static final Pattern CURSOR = Pattern.compile("^search:(\\d+)-(\\d+)@(\\d+)$");

    private record SearchScope(PdfPageRanges.PageRange range, int nextIndex) {
    }

    DocumentSearchResult search(Path file, DocumentSearchRequest request) {
        if (request == null) {
            throw new SprigException("检索请求不能为空");
        }
        String keyword = request.keyword() == null ? "" : request.keyword().strip();
        if (keyword.isEmpty()) {
            throw new SprigException("检索关键词不能为空");
        }
        try (PDDocument document = PdfFiles.open(file)) {
            int pageCount = document.getNumberOfPages();
            SearchScope scope = resolveScope(request, pageCount);
            int cap = excerptCap(request);
            List<String> missing = new ArrayList<>();
            List<DocumentSearchHit> allHits = new ArrayList<>();
            PdfOutline.Result outline = PdfOutline.read(document);
            missing.addAll(outline.missing());
            PdfPageLabels.Labels labels = PdfPageLabels.read(document, pageCount);
            if (labels.error() != null) {
                missing.add("印刷页标签解析失败：" + labels.error());
            }
            String needle = keyword.toLowerCase(Locale.ROOT);
            collectOutlineHits(outline, scope.range(), needle, cap, allHits);
            List<Integer> failedPages = new ArrayList<>();
            List<Integer> blankPages = new ArrayList<>();
            List<Integer> garbledPages = new ArrayList<>();
            for (int page = scope.range().first(); page <= scope.range().last(); page++) {
                PdfText.PageText pageText = PdfText.extract(document, page);
                if (pageText.failed()) {
                    failedPages.add(page);
                    continue;
                }
                if (!pageText.hasText()) {
                    blankPages.add(page);
                    continue;
                }
                if (pageText.garbled()) {
                    garbledPages.add(page);
                }
                int index = pageText.text().toLowerCase(Locale.ROOT).indexOf(needle);
                if (index < 0) {
                    continue;
                }
                allHits.add(new DocumentSearchHit(PdfReader.pageLocation(page), pageTitle(page, labels.at(page)),
                        bodyExcerpt(pageText.text(), index, keyword, cap), KIND_BODY));
            }
            addMissing(missing, scope.range(), failedPages, blankPages, garbledPages);
            return slice(allHits, scope, pageCount, request, missing);
        } catch (java.io.IOException ex) {
            throw PdfFiles.closeFailure(ex, file);
        }
    }

    private static void collectOutlineHits(PdfOutline.Result outline, PdfPageRanges.PageRange range, String needle,
                                           int cap, List<DocumentSearchHit> hits) {
        for (PdfOutline.Bookmark bookmark : outline.bookmarks()) {
            if (!bookmark.resolved() || bookmark.page() < range.first() || bookmark.page() > range.last()) {
                continue;
            }
            if (!bookmark.title().toLowerCase(Locale.ROOT).contains(needle)) {
                continue;
            }
            String raw = bookmark.title() + " → page:" + bookmark.page() + "（目录书签）";
            String excerpt = raw.length() <= cap ? raw : TextSlicing.clip(raw, cap);
            hits.add(new DocumentSearchHit(PdfReader.pageLocation(bookmark.page()), bookmark.title(), excerpt,
                    KIND_OUTLINE));
        }
    }

    private static String pageTitle(int page, String label) {
        if (label == null || label.isBlank() || label.equals(Integer.toString(page))) {
            return "第 " + page + " 页";
        }
        return "第 " + page + " 页（印刷页 " + label + "）";
    }

    private static String bodyExcerpt(String text, int index, String keyword, int cap) {
        if (keyword.length() + 4 >= cap) {
            return TextSlicing.clip(keyword, cap);
        }
        int before = Math.min(40, Math.max(0, (cap - keyword.length()) / 3));
        int after = Math.max(12, cap - keyword.length() - before - 8);
        String snippet = TextSlicing.snippet(text, index, keyword.length(), before, after);
        return snippet.length() <= cap ? snippet : TextSlicing.clip(snippet, cap);
    }

    private static int excerptCap(DocumentSearchRequest request) {
        int maxChars = Math.max(500, request.maxChars());
        int cap = Math.max(EXCERPT_MIN, Math.min(EXCERPT_MAX, maxChars / Math.max(1, request.maxHits())));
        return Math.min(cap, maxChars);
    }

    private static SearchScope resolveScope(DocumentSearchRequest request, int pageCount) {
        String cursor = request.cursor() == null ? "" : request.cursor().strip();
        if (!cursor.isEmpty()) {
            Matcher matcher = CURSOR.matcher(cursor);
            if (!matcher.matches()) {
                throw new SprigException("无法识别的检索游标 \"" + cursor
                        + "\"；请原样传入上次检索结果返回的 continuation");
            }
            int first;
            int last;
            int next;
            try {
                first = Integer.parseInt(matcher.group(1));
                last = Integer.parseInt(matcher.group(2));
                next = Integer.parseInt(matcher.group(3));
            } catch (NumberFormatException ex) {
                throw new SprigException("检索游标数值过大: \"" + cursor + "\"", ex);
            }
            PdfPageRanges.PageRange range = new PdfPageRanges.PageRange(first, last);
            if (first < 1 || last < first || last > pageCount) {
                throw new SprigException("检索游标超出文档范围: \"" + cursor + "\"（文档共 " + pageCount
                        + " 页）；请重新检索");
            }
            if (!request.location().isBlank()) {
                PdfPageRanges.PageRange requested = PdfPageRanges.parseLocation(request.location());
                PdfPageRanges.requireWithin(requested, pageCount);
                if (!requested.equals(range)) {
                    throw new SprigException("检索游标与 location 范围不一致；请保持两者一致，或只传 cursor 继续检索");
                }
            }
            return new SearchScope(range, next);
        }
        if (!request.location().isBlank()) {
            PdfPageRanges.PageRange range = PdfPageRanges.parseLocation(request.location());
            PdfPageRanges.requireWithin(range, pageCount);
            return new SearchScope(range, 0);
        }
        return new SearchScope(new PdfPageRanges.PageRange(1, pageCount), 0);
    }

    private static DocumentSearchResult slice(List<DocumentSearchHit> allHits, SearchScope scope, int pageCount,
                                              DocumentSearchRequest request, List<String> missing) {
        int next = scope.nextIndex();
        if (next > allHits.size()) {
            throw new SprigException("检索游标已失效：文档内容可能已变化，请重新检索");
        }
        List<DocumentSearchHit> hits = new ArrayList<>();
        int chars = 0;
        int index = next;
        while (index < allHits.size() && hits.size() < request.maxHits()) {
            DocumentSearchHit candidate = allHits.get(index);
            if (!hits.isEmpty() && chars + candidate.excerpt().length() > request.maxChars()) {
                break;
            }
            hits.add(candidate);
            chars += candidate.excerpt().length();
            index++;
        }
        boolean complete = index >= allHits.size();
        String continuation = complete ? null
                : "search:" + scope.range().first() + "-" + scope.range().last() + "@" + index;
        String searchedRange = PdfPageRanges.physicalSpan(scope.range(), pageCount);
        return new DocumentSearchResult(DocumentFormat.PDF, "", List.copyOf(hits), searchedRange, complete,
                continuation, List.copyOf(missing));
    }

    private static void addMissing(List<String> missing, PdfPageRanges.PageRange range, List<Integer> failedPages,
                                   List<Integer> blankPages, List<Integer> garbledPages) {
        if (!failedPages.isEmpty()) {
            missing.add("第 " + joinLimited(failedPages, 5) + " 页文字抽取失败（可能乱码或字体缺少 Unicode 映射），未参与正文匹配；可用 mode=visual 识别");
        }
        if (!blankPages.isEmpty()) {
            if (blankPages.size() == range.count()) {
                missing.add("检索范围内共 " + range.count() + " 页无文字层（可能为扫描件），无法检索正文；可用 mode=visual 逐页识别");
            } else {
                missing.add("检索范围内第 " + joinLimited(blankPages, 8) + " 页无文字层，未参与正文匹配；可用 mode=visual, location=page:N 进一步识别");
            }
        }
        if (!garbledPages.isEmpty()) {
            missing.add("第 " + joinLimited(garbledPages, 6) + " 页抽取文本可能乱码，正文匹配可能不完整；可用 mode=visual 核对");
        }
    }

    private static String joinLimited(List<Integer> pages, int limit) {
        StringBuilder builder = new StringBuilder();
        int shown = Math.min(limit, pages.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                builder.append('、');
            }
            builder.append(pages.get(i));
        }
        if (pages.size() > shown) {
            builder.append(" 等共 ").append(pages.size()).append(' ');
        }
        return builder.toString();
    }
}
