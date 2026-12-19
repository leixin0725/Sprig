package com.sprig.document.odf;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODP 检索：搜索形状文本、表格单元格与备注；命中 location 可用 read 回读（slide:N / !frame:M / !title / !body / !notes）。 */
final class OdpSearch {

    private static final String SEARCH_CURSOR = "odp1s.";
    private static final List<String> SEARCH_MISSING = List.of(
            "检索范围为形状文本、表格单元格与备注；未检索图表数据、动画/切换效果与批注",
            "检索为不区分大小写的字面包含匹配，不是正则；无文字的形状/图片需通过视觉识别查看");
    private static final Pattern SLIDES_RANGE = Pattern.compile("^slides:([1-9]\\d{0,6})(?:-([1-9]\\d{0,6}))?$");
    private static final Pattern SLIDE_ONE = Pattern.compile("^slide:([1-9]\\d{0,6})(?:!(frame:([1-9]\\d{0,6})|title|body|notes))?$");

    private OdpSearch() {
    }

    private record RawMatch(String location, String title, String text, int matchIndex, String kind) {
    }

    private record SearchScope(boolean all, int start, int end, String target) {
        String description() {
            if (all) {
                return "全部幻灯片（形状/表格/备注）";
            }
            if (target.isEmpty()) {
                return "slides:" + start + (end != start ? "-" + end : "") + "（形状/表格/备注）";
            }
            return "slide:" + start + "!" + target;
        }
    }

    static DocumentSearchResult search(OdpModel model, DocumentSearchRequest request) {
        String keyword = request.keyword();
        String location = request.location();
        int skip = 0;
        if (!request.cursor().isBlank()) {
            JsonNode cursor = OdfCursor.decode(SEARCH_CURSOR, request.cursor(), "ODP 检索");
            String cursorKeyword = OdfCursor.textField(cursor, "kw", "ODP 检索");
            String cursorLocation = OdfCursor.textField(cursor, "loc", "ODP 检索");
            if (!keyword.equals(cursorKeyword) || !location.equals(cursorLocation)) {
                throw new SprigException("检索续搜游标与当前关键词或 location 不匹配，请使用相同关键词与范围重新检索");
            }
            skip = OdfCursor.intField(cursor, "skip", "ODP 检索");
        }
        SearchScope scope = parseSearchScope(model, location);
        List<RawMatch> matches = new ArrayList<>();
        int start = scope.all() ? 1 : scope.start();
        int end = scope.all() ? model.slideCount() : scope.end();
        for (int s = start; s <= end; s++) {
            OdpModel.Slide slide = model.slide(s);
            if (scope.target().isEmpty()) {
                for (OdpModel.Frame frame : slide.frames()) {
                    collectFrameMatches(slide, frame, keyword, OdpRenderer.frameLocation(slide, frame), matches);
                }
                collectNotesMatches(slide, keyword, matches);
            } else if ("notes".equals(scope.target())) {
                collectNotesMatches(slide, keyword, matches);
            } else {
                OdpModel.Frame frame = OdpRenderer.resolveFrame(slide, scope.target());
                String hitLocation = "slide:" + s + "!" + scope.target();
                collectFrameMatches(slide, frame, keyword, hitLocation, matches);
            }
        }
        if (skip > matches.size()) {
            throw new SprigException("ODP 检索续搜游标已失效（匹配数量已变化），请重新检索");
        }
        int hitEnd = Math.min(matches.size(), skip + request.maxHits());
        int perHit = Math.max(24, Math.min(160, request.maxChars() / Math.max(1, request.maxHits())));
        int before = perHit / 3;
        int after = Math.max(8, perHit - before);
        List<DocumentSearchHit> hits = new ArrayList<>();
        for (int i = skip; i < hitEnd; i++) {
            RawMatch match = matches.get(i);
            String excerpt = TextSlicing.snippet(match.text(), match.matchIndex(), keyword.length(), before, after);
            excerpt = TextSlicing.clip(excerpt, perHit + 8);
            hits.add(new DocumentSearchHit(match.location(), match.title(), excerpt, match.kind()));
        }
        boolean complete = hitEnd >= matches.size();
        String continuation = complete ? null
                : OdfCursor.encode(SEARCH_CURSOR, "kw", keyword, "loc", location, "skip", hitEnd);
        String searchedRange = scope.description() + "；匹配 " + matches.size() + " 处"
                + (matches.isEmpty() ? "" : "，本次返回第 " + (skip + 1) + "–" + hitEnd + " 处"
                + (complete ? "（已全部返回）" : "（仍有更多，请按 continuation 续搜）"));
        return new DocumentSearchResult(DocumentFormat.ODP, "", hits, searchedRange, complete, continuation,
                SEARCH_MISSING);
    }

    private static SearchScope parseSearchScope(OdpModel model, String location) {
        if (location.isBlank()) {
            return new SearchScope(true, 0, 0, "");
        }
        int count = model.slideCount();
        Matcher range = SLIDES_RANGE.matcher(location.trim());
        if (range.matches()) {
            int start = Integer.parseInt(range.group(1));
            int end = range.group(2) == null ? start : Integer.parseInt(range.group(2));
            if (end < start) {
                throw new SprigException("检索幻灯片范围起止颠倒: " + location);
            }
            if (start > count) {
                throw new SprigException("检索起始幻灯片 " + start + " 超出范围（共 " + count + " 页）");
            }
            return new SearchScope(false, start, Math.min(end, count), "");
        }
        Matcher one = SLIDE_ONE.matcher(location.trim());
        if (!one.matches()) {
            throw new SprigException("不支持的检索范围: " + location
                    + "（支持留空全部、slide:N、slides:N-M、slide:N!frame:M、slide:N!title、slide:N!body、slide:N!notes）");
        }
        int number = Integer.parseInt(one.group(1));
        if (number > count) {
            throw new SprigException("检索幻灯片序号 " + number + " 超出范围（共 " + count + " 页）");
        }
        String target = one.group(2) == null ? "" : one.group(2);
        if (!target.isEmpty() && !"notes".equals(target)) {
            OdpRenderer.resolveFrame(model.slide(number), target);
        }
        return new SearchScope(false, number, number, target);
    }

    private static void collectFrameMatches(OdpModel.Slide slide, OdpModel.Frame frame, String keyword,
                                            String hitLocation, List<RawMatch> matches) {
        String kind = frame.title() ? "标题" : frame.body() ? "正文" : "形状文本";
        String title = "第 " + slide.number() + " 页 · " + hitLocation;
        for (String paragraph : OdfDom.paragraphTexts(frame.element(), true, false)) {
            int index = OdfAdapterSearch.matchIndex(paragraph, keyword);
            if (index >= 0) {
                matches.add(new RawMatch(hitLocation, title, paragraph, index, kind));
            }
        }
        for (OdfTable.Grid grid : frame.tables()) {
            for (int r = 1; r <= grid.rows(); r++) {
                for (OdfTable.GridCell cell : grid.row(r)) {
                    if (cell.covered() || !cell.hasContent()) {
                        continue;
                    }
                    int index = OdfAdapterSearch.matchIndex(cell.text(), keyword);
                    if (index >= 0) {
                        String cellTitle = "第 " + slide.number() + " 页 · " + hitLocation + " · 表格「" + grid.name()
                                + "」" + OdfDom.coord(r, cell.col());
                        matches.add(new RawMatch(hitLocation, cellTitle, cell.text(), index, "表格"));
                    }
                }
            }
        }
    }

    private static void collectNotesMatches(OdpModel.Slide slide, String keyword, List<RawMatch> matches) {
        String hitLocation = "slide:" + slide.number() + "!notes";
        String title = "第 " + slide.number() + " 页 · 备注";
        for (Element notes : OdfDom.childElements(slide.page(), OdfDom.NS_PRESENTATION, "notes")) {
            for (String paragraph : OdfDom.paragraphTexts(notes, false, false)) {
                int index = OdfAdapterSearch.matchIndex(paragraph, keyword);
                if (index >= 0) {
                    matches.add(new RawMatch(hitLocation, title, paragraph, index, "备注"));
                }
            }
        }
    }

    /** ODP 检索用的字面匹配定位（与 ODT/ODS 相同语义，集中一处便于核对）。 */
    private static final class OdfAdapterSearch {
        static int matchIndex(String text, String keyword) {
            if (text == null || keyword == null || keyword.isEmpty()) {
                return -1;
            }
            int limit = text.length() - keyword.length();
            for (int i = 0; i <= limit; i++) {
                if (text.regionMatches(true, i, keyword, 0, keyword.length())) {
                    return i;
                }
            }
            return -1;
        }
    }

}
