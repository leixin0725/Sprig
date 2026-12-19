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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODT 检索：按正文顺序搜索段落/标题与表格单元格，location 限定范围，跳过已返回命中支持续搜。 */
final class OdtSearch {

    private static final String SEARCH_CURSOR = "odt1s.";
    private static final List<String> SEARCH_MISSING = List.of(
            "检索范围为正文段落、标题与表格单元格；未检索页眉页脚、脚注、批注与文本框文字",
            "检索为不区分大小写的字面包含匹配，不是正则；图片与复杂对象内文字不在检索范围");
    private static final Pattern PARAGRAPH_SCOPE = Pattern.compile("^paragraph:([1-9]\\d{0,6})(?:-([1-9]\\d{0,6}))?$");
    private static final Pattern TABLE_SCOPE = Pattern.compile("^table:([1-9]\\d{0,6})(?:!(.+))?$");

    private OdtSearch() {
    }

    private record RawMatch(String location, String title, String text, int matchIndex, String kind) {
    }

    private record SearchScope(int type, int start, int end, int tableIndex, int startRow, int startCol,
                               int endRow, int endCol, String description) {
        static final int ALL = 0;
        static final int PARAGRAPH = 1;
        static final int TABLE = 2;
    }

    static DocumentSearchResult search(OdtModel model, DocumentSearchRequest request) {
        String keyword = request.keyword();
        String location = request.location();
        int skip = 0;
        if (!request.cursor().isBlank()) {
            JsonNode cursor = OdfCursor.decode(SEARCH_CURSOR, request.cursor(), "ODT 检索");
            String cursorKeyword = OdfCursor.textField(cursor, "kw", "ODT 检索");
            String cursorLocation = OdfCursor.textField(cursor, "loc", "ODT 检索");
            if (!keyword.equals(cursorKeyword) || !location.equals(cursorLocation)) {
                throw new SprigException("检索续搜游标与当前关键词或 location 不匹配，请使用相同关键词与范围重新检索");
            }
            skip = OdfCursor.intField(cursor, "skip", "ODT 检索");
        }
        SearchScope scope = parseSearchScope(model, location);
        List<RawMatch> matches = collectMatches(model, scope, keyword);
        if (skip > matches.size()) {
            throw new SprigException("ODT 检索续搜游标已失效（匹配数量已变化），请重新检索");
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
        String searchedRange = scope.description() + "；匹配 " + matches.size() + " 处"
                + (matches.isEmpty() ? "" : "，本次返回第 " + (skip + 1) + "–" + end + " 处"
                + (complete ? "（已全部返回）" : "（仍有更多，请按 continuation 续搜）"));
        return new DocumentSearchResult(DocumentFormat.ODT, "", hits, searchedRange, complete, continuation,
                SEARCH_MISSING);
    }

    private static SearchScope parseSearchScope(OdtModel model, String location) {
        if (location.isBlank()) {
            return new SearchScope(SearchScope.ALL, 0, 0, 0, 0, 0, 0, 0, "全文（正文段落、标题与表格单元格）");
        }
        if (location.startsWith("paragraph:")) {
            Matcher matcher = PARAGRAPH_SCOPE.matcher(location.trim());
            if (!matcher.matches()) {
                throw new SprigException("不支持的检索范围: " + location + "（段落范围示例：paragraph:1-5；不支持 @offset）");
            }
            int start = Integer.parseInt(matcher.group(1));
            int end = matcher.group(2) == null ? start : Integer.parseInt(matcher.group(2));
            int count = model.paragraphs().size();
            if (end < start) {
                throw new SprigException("检索段落范围起止颠倒: " + location);
            }
            if (start > count) {
                throw new SprigException("检索起始段落 " + start + " 超出范围（共 " + count + " 段）");
            }
            end = Math.min(end, count);
            return new SearchScope(SearchScope.PARAGRAPH, start, end, 0, 0, 0, 0, 0,
                    "paragraph:" + start + (end != start ? "-" + end : ""));
        }
        if (location.startsWith("table:")) {
            Matcher matcher = TABLE_SCOPE.matcher(location.trim());
            if (!matcher.matches()) {
                throw new SprigException("不支持的检索范围: " + location + "（表格范围示例：table:1、table:1!A1:C4）");
            }
            if (location.contains("@")) {
                throw new SprigException("检索范围不支持 @offset: " + location);
            }
            int tableIndex = Integer.parseInt(matcher.group(1));
            OdfTable.Grid grid = model.table(tableIndex).grid();
            if (matcher.group(2) == null) {
                return new SearchScope(SearchScope.TABLE, 0, 0, tableIndex, 1, 1, Math.max(1, grid.rows()),
                        Math.max(1, grid.cols()), "table:" + tableIndex + "（整表）");
            }
            String cellPart = matcher.group(2);
            String[] bounds = cellPart.split(":", -1);
            if (bounds.length > 2 || cellPart.isBlank()) {
                throw new SprigException("检索单元格范围不合法: " + location + "（示例：table:1!A1:C4）");
            }
            OdfDom.CellRef start = OdfDom.parseCellRef(bounds[0]);
            OdfDom.CellRef end = bounds.length == 2 ? OdfDom.parseCellRef(bounds[1]) : start;
            if (start.row() > end.row() || start.col() > end.col()) {
                throw new SprigException("检索单元格范围起止颠倒: " + location);
            }
            if (grid.rows() == 0 || grid.cols() == 0) {
                return new SearchScope(SearchScope.TABLE, 0, 0, tableIndex, start.row(), start.col(), start.row(), start.col(),
                        "table:" + tableIndex + "!（空表）");
            }
            if (start.row() > grid.rows() || start.col() > grid.cols()) {
                throw new SprigException("检索起始单元格 " + bounds[0] + " 超出表格范围（" + grid.rows() + " 行 × " + grid.cols() + " 列）");
            }
            int er = Math.min(end.row(), grid.rows());
            int ec = Math.min(end.col(), grid.cols());
            return new SearchScope(SearchScope.TABLE, 0, 0, tableIndex, start.row(), start.col(), er, ec,
                    "table:" + tableIndex + "!" + OdfDom.coord(start.row(), start.col()) + ":"
                            + OdfDom.coord(er, ec) + (end.row() > grid.rows() || end.col() > grid.cols() ? "（已截断到表格范围）" : ""));
        }
        throw new SprigException("不支持的检索范围: " + location
                + "（支持留空全文、paragraph:N、paragraph:N-M、table:T、table:T!A1:C4）");
    }

    private static List<RawMatch> collectMatches(OdtModel model, SearchScope scope, String keyword) {
        List<RawMatch> matches = new ArrayList<>();
        for (OdtModel.BodyItem item : model.body()) {
            if (item.table()) {
                if (scope.type() == SearchScope.PARAGRAPH) {
                    continue;
                }
                if (scope.type() == SearchScope.TABLE && scope.tableIndex() != item.index()) {
                    continue;
                }
                OdfTable.Grid grid = model.table(item.index()).grid();
                int sr = scope.type() == SearchScope.TABLE ? scope.startRow() : 1;
                int sc = scope.type() == SearchScope.TABLE ? scope.startCol() : 1;
                int er = scope.type() == SearchScope.TABLE ? scope.endRow() : grid.rows();
                int ec = scope.type() == SearchScope.TABLE ? scope.endCol() : grid.cols();
                for (int r = sr; r <= Math.min(er, grid.rows()); r++) {
                    for (OdfTable.GridCell cell : grid.row(r)) {
                        if (cell.col() < sc || cell.col() > ec || cell.covered() || !cell.hasContent()) {
                            continue;
                        }
                        int index = matchIndex(cell.text(), keyword);
                        if (index >= 0) {
                            matches.add(new RawMatch("table:" + item.index() + "!" + OdfDom.coord(r, cell.col()),
                                    "表格 " + item.index() + "「" + grid.name() + "」· " + OdfDom.coord(r, cell.col()),
                                    cell.text(), index, "表格单元格"));
                        }
                    }
                }
                continue;
            }
            if (scope.type() == SearchScope.TABLE) {
                continue;
            }
            OdtModel.Paragraph paragraph = model.paragraph(item.index());
            if (scope.type() == SearchScope.PARAGRAPH
                    && (paragraph.index() < scope.start() || paragraph.index() > scope.end())) {
                continue;
            }
            int index = matchIndex(paragraph.text(), keyword);
            if (index >= 0) {
                String kind = paragraph.heading() ? "标题" : "正文";
                String title = "段落 " + paragraph.index()
                        + (paragraph.heading() ? "（标题 H" + paragraph.headingLevel() + "）" : "");
                matches.add(new RawMatch("paragraph:" + paragraph.index(), title, paragraph.text(), index, kind));
            }
        }
        return matches;
    }

    private static int matchIndex(String text, String keyword) {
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
