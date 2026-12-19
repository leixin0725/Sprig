package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旧版 PPT 的定向检索：形状文本、表格单元格、组合文本与备注；不解析旧版图表。大小写不敏感，
 * location 可限定 {@code slide:N} / {@code slides:N-M}，未返回完时给出不透明游标 {@code s:start-end:slide:unit:occ}。
 */
final class LegacySearchSupport {

    private static final Pattern CURSOR = Pattern.compile("^s:(\\d+)-(\\d+):(\\d+):(\\d+):(\\d+)$");

    private record SearchCursor(int start, int end, int slide, int unit, int occurrence) {
    }

    private LegacySearchSupport() {
    }

    static DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        if (request.keyword() == null || request.keyword().isBlank()) {
            throw new SprigException("检索关键词不能为空");
        }
        LegacyPptFile.validate(file);
        try (HSLFSlideShow show = LegacyPptFile.open(file)) {
            List<LegacySlideContent.Slide> slides = LegacyContentReader.read(show);
            if (slides.isEmpty()) {
                throw new SprigException("演示文稿不包含幻灯片，无法检索");
            }
            return searchSlides(format, slides, request);
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("关闭旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("检索旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        }
    }

    private static DocumentSearchResult searchSlides(DocumentFormat format, List<LegacySlideContent.Slide> slides,
                                                     DocumentSearchRequest request) {
        SearchCursor cursor = null;
        if (!request.cursor().isBlank()) {
            cursor = parseCursor(request.cursor(), slides.size());
            if (!request.location().isBlank()) {
                LegacySlideLocation.SlideRange location = LegacySlideLocation.range(request.location(), slides.size());
                if (location.start() != cursor.start() || location.end() != cursor.end()) {
                    throw new SprigException("续搜游标与 location 范围不一致，请仅传 cursor 或传一致的幻灯片范围");
                }
            }
        }
        LegacySlideLocation.SlideRange range = cursor == null
                ? LegacySlideLocation.range(request.location(), slides.size())
                : new LegacySlideLocation.SlideRange(cursor.start(), cursor.end());
        int startSlide = cursor == null ? range.start() : cursor.slide();
        int startUnit = cursor == null ? 0 : cursor.unit();
        int startOccurrence = cursor == null ? 0 : cursor.occurrence();
        if (startSlide < range.start() || startSlide > range.end()) {
            throw new SprigException("检索游标超出指定幻灯片范围: slide:" + startSlide + "（范围 " + range.text() + "）");
        }

        String keyword = request.keyword();
        int perHit = Math.max(40, Math.min(160, request.maxChars() / Math.max(1, request.maxHits())));
        int before = Math.min(30, perHit / 3);
        int after = Math.min(60, Math.max(0, perHit - before));
        List<DocumentSearchHit> hits = new ArrayList<>();
        Set<String> missing = new LinkedHashSet<>();
        int usedExcerptChars = 0;
        int lastSearched = startSlide - 1;
        String continuation = null;
        boolean stop = false;

        slideLoop:
        for (int slideNo = startSlide; slideNo <= range.end(); slideNo++) {
            LegacySlideContent.Slide slide = slides.get(slideNo - 1);
            lastSearched = slideNo;
            missing.addAll(slide.missing());
            List<LegacySlideFormatter.SearchUnit> units = LegacySlideFormatter.searchUnits(slide);
            int unitStart = slideNo == startSlide ? startUnit : 0;
            for (int unitIndex = Math.max(0, unitStart); unitIndex < units.size(); unitIndex++) {
                LegacySlideFormatter.SearchUnit unit = units.get(unitIndex);
                int occurrenceStart = slideNo == startSlide && unitIndex == startUnit ? Math.max(0, startOccurrence) : 0;
                String text = unit.text();
                int from = 0;
                int occurrence = 0;
                while (true) {
                    int match = indexOfIgnoreCase(text, keyword, from);
                    if (match < 0) {
                        break;
                    }
                    if (occurrence >= occurrenceStart) {
                        String excerpt = TextSlicing.clip(
                                TextSlicing.snippet(text, match, keyword.length(), before, after), perHit);
                        if (hits.size() >= request.maxHits()
                                || (!hits.isEmpty() && usedExcerptChars + excerpt.length() > request.maxChars())) {
                            continuation = cursor(range, slideNo, unitIndex, occurrence);
                            stop = true;
                            break slideLoop;
                        }
                        if (usedExcerptChars + excerpt.length() > request.maxChars()) {
                            excerpt = TextSlicing.clip(excerpt, request.maxChars() - usedExcerptChars);
                        }
                        hits.add(new DocumentSearchHit(unit.location(), unit.title(), excerpt, unit.kind()));
                        usedExcerptChars += excerpt.length();
                    }
                    occurrence++;
                    from = match + Math.max(1, keyword.length());
                }
            }
        }
        boolean complete = !stop && continuation == null;
        String searchedRange = rangeText(range.start(), lastSearched < range.start() ? range.start() : lastSearched);
        return new DocumentSearchResult(format, "", List.copyOf(hits), searchedRange, complete,
                continuation, List.copyOf(missing));
    }

    private static SearchCursor parseCursor(String raw, int slideCount) {
        Matcher matcher = CURSOR.matcher(raw.trim());
        if (!matcher.matches()) {
            throw new SprigException("检索续搜游标无效: " + raw + "（应为上一次返回的 continuation，不要自行构造）");
        }
        try {
            int start = Integer.parseInt(matcher.group(1));
            int end = Integer.parseInt(matcher.group(2));
            int slide = Integer.parseInt(matcher.group(3));
            int unit = Integer.parseInt(matcher.group(4));
            int occurrence = Integer.parseInt(matcher.group(5));
            if (start < 1 || end < start || end > slideCount) {
                throw new SprigException("检索续搜游标中的幻灯片范围无效: " + raw);
            }
            return new SearchCursor(start, end, slide, unit, occurrence);
        } catch (NumberFormatException ex) {
            throw new SprigException("检索续搜游标无效: " + raw, ex);
        }
    }

    private static String cursor(LegacySlideLocation.SlideRange range, int slide, int unitIndex, int occurrence) {
        return "s:" + range.start() + "-" + range.end() + ":" + slide + ":" + unitIndex + ":" + occurrence;
    }

    static String rangeText(int start, int end) {
        return start == end ? "slide:" + start : "slides:" + start + "-" + end;
    }

    static int indexOfIgnoreCase(String text, String keyword, int from) {
        if (text == null || keyword == null || keyword.isEmpty()) {
            return -1;
        }
        int limit = text.length() - keyword.length();
        for (int index = Math.max(0, from); index <= limit; index++) {
            if (text.regionMatches(true, index, keyword, 0, keyword.length())) {
                return index;
            }
        }
        return -1;
    }
}
