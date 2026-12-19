package com.sprig.document.odf;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;

import java.util.ArrayList;
import java.util.List;

/** ODS 检索：按工作表名、单元格显示值与公式原文匹配，location 限定范围，跳过已返回命中支持续搜。 */
final class OdsSearch {

    private static final String SEARCH_CURSOR = "ods1s.";
    private static final List<String> SEARCH_MISSING = List.of(
            "检索范围为工作表名、单元格显示值与公式原文；未检索批注、绘图对象、图表与公式缓存来源",
            "检索为不区分大小写的字面包含匹配，不是正则；公式缓存值可能已失效，所示显示值不代表重新计算结果");

    private OdsSearch() {
    }

    private record RawMatch(String location, String title, String text, int matchIndex, String kind) {
    }

    static DocumentSearchResult search(OdsBook book, DocumentSearchRequest request) {
        String keyword = request.keyword();
        String location = request.location();
        int skip = 0;
        if (!request.cursor().isBlank()) {
            JsonNode cursor = OdfCursor.decode(SEARCH_CURSOR, request.cursor(), "ODS 检索");
            String cursorKeyword = OdfCursor.textField(cursor, "kw", "ODS 检索");
            String cursorLocation = OdfCursor.textField(cursor, "loc", "ODS 检索");
            if (!keyword.equals(cursorKeyword) || !location.equals(cursorLocation)) {
                throw new SprigException("检索续搜游标与当前关键词或 location 不匹配，请使用相同关键词与范围重新检索");
            }
            skip = OdfCursor.intField(cursor, "skip", "ODS 检索");
        }
            List<RawMatch> matches = new ArrayList<>();
            String scopeDescription;
            if (location.isBlank()) {
                scopeDescription = "全部工作表（" + book.size() + " 个："
                        + (book.size() == 0 ? "无" : String.join("、", book.names())) + "）";
                for (OdsSheet sheet : book.sheets()) {
                    collectSheetMatches(sheet, null, keyword, true, matches);
                }
            } else {
                OdsLocations.Parsed parsed = OdsLocations.parse(location);
                OdsSheet sheet = book.require(parsed.sheetName());
                OdsSheet.Layout layout = sheet.layout();
                if (parsed.refPart() == null) {
                    scopeDescription = "sheet:" + sheet.name() + "（整表使用范围 " + layout.usedRange() + "）";
                    collectSheetMatches(sheet, null, keyword, false, matches);
                } else {
                    if (parsed.refPart().contains("@")) {
                        throw new SprigException("检索范围不支持 @offset: " + location);
                    }
                    OdsLocations.Range range = OdsLocations.parseRange(parsed.refPart(), layout, location);
                    scopeDescription = "sheet:" + sheet.name() + "!" + OdfDom.coord(range.startRow(), range.startCol())
                            + (range.startRow() == range.endRow() && range.startCol() == range.endCol() ? ""
                            : ":" + OdfDom.coord(range.endRow(), range.endCol()))
                            + "（整表使用范围 " + layout.usedRange() + "）";
                    collectSheetMatches(sheet, range, keyword, false, matches);
                }
            }
            if (skip > matches.size()) {
                throw new SprigException("ODS 检索续搜游标已失效（匹配数量已变化），请重新检索");
            }
            int end = Math.min(matches.size(), skip + request.maxHits());
            int perHit = Math.max(24, Math.min(160, request.maxChars() / Math.max(1, request.maxHits())));
            int before = perHit / 3;
            int after = Math.max(8, perHit - before);
            List<DocumentSearchHit> hits = new ArrayList<>();
            for (int i = skip; i < end; i++) {
                RawMatch match = matches.get(i);
                String excerpt = TextSlicing.snippet(match.text(), match.matchIndex(), keyword.length(), before, after);
                excerpt = TextSlicing.clip(excerpt, perHit + 8);
                hits.add(new DocumentSearchHit(match.location(), match.title(), excerpt, match.kind()));
            }
            boolean complete = end >= matches.size();
            String continuation = complete ? null
                    : OdfCursor.encode(SEARCH_CURSOR, "kw", keyword, "loc", location, "skip", end);
            String searchedRange = scopeDescription + "；匹配 " + matches.size() + " 处"
                    + (matches.isEmpty() ? "" : "，本次返回第 " + (skip + 1) + "–" + end + " 处"
                    + (complete ? "（已全部返回）" : "（仍有更多，请按 continuation 续搜）"));
            return new DocumentSearchResult(DocumentFormat.ODS, "", hits, searchedRange, complete, continuation,
                    SEARCH_MISSING);
    }

    private static void collectSheetMatches(OdsSheet sheet, OdsLocations.Range range, String keyword,
                                            boolean includeName, List<RawMatch> matches) {
        if (includeName) {
            String text = "工作表「" + sheet.name() + "」；使用范围 " + sheet.layout().usedRange();
            int index = matchIndex(text, keyword);
            if (index >= 0) {
                matches.add(new RawMatch("sheet:" + sheet.name(), "工作表 " + sheet.name(), text, index, "工作表名"));
            }
        }
        OdsSheet.Layout layout = sheet.layout();
        int sr;
        int sc;
        int er;
        int ec;
        if (range == null) {
            if (layout.empty()) {
                return;
            }
            sr = 1;
            sc = 1;
            er = layout.usedRows();
            ec = layout.usedCols();
        } else {
            if (range.emptySheet()) {
                return;
            }
            sr = range.startRow();
            sc = range.startCol();
            er = range.endRow();
            ec = range.endCol();
        }
        for (OdsSheet.RowContent row : sheet.contentRows(sr, sc, er, ec)) {
            for (OdsSheet.ContentCell cell : row.cells()) {
                String location = "sheet:" + sheet.name() + "!" + cell.label();
                String title = "工作表 " + sheet.name() + " · " + cell.label();
                int displayIndex = matchIndex(cell.display(), keyword);
                if (displayIndex >= 0) {
                    matches.add(new RawMatch(location, title, cell.display(), displayIndex, "单元格"));
                }
                if (cell.formula() != null) {
                    int formulaIndex = matchIndex(cell.formula(), keyword);
                    if (formulaIndex >= 0) {
                        matches.add(new RawMatch(location, title, cell.formula(), formulaIndex, "公式"));
                    }
                }
            }
        }
    }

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
