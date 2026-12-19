package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 定向检索：正文段落、表格锚点单元格、页眉与页脚；大小写不敏感，命中上限或字符预算用尽时返回 continuation。
 *
 * <p>命中位置均可直接回读：paragraph:N / table:T!B2 / header:N / footer:N。
 * 续读游标携带检索范围与下一命中位置；范围未搜完时 complete=false，绝不把“尚未搜完”表现为“全文无命中”。</p>
 */
final class WordSearcher {

    private static final Pattern PARAGRAPH_SCOPE = Pattern.compile("^paragraph:(\\d+)(?:-(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_SCOPE = Pattern.compile("^table:(\\d+)(?:!([^@]+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PART_SCOPE = Pattern.compile("^(header|footer):(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern A1_REFERENCE = Pattern.compile("^([A-Za-z]{1,4})(\\d+)$");
    private static final Pattern RC_REFERENCE = Pattern.compile("^[Rr](\\d+)[Cc](\\d+)$");
    private static final String CURSOR_PREFIX = "search";
    private static final int EXCERPT_BEFORE = 32;
    private static final int EXCERPT_AFTER = 72;
    private static final int EXCERPT_MAX = 160;
    private static final int MIN_EXCERPT_BUDGET = 20;

    private WordSearcher() {
    }

    static DocumentSearchResult search(Path file, DocumentSearchRequest request) {
        String keyword = request.keyword() == null ? "" : request.keyword().trim();
        if (keyword.isEmpty()) {
            throw new SprigException("检索关键词不能为空");
        }
        WordContent content = WordContentReader.read(file);
        Cursor cursor = Cursor.parse(request.cursor());
        Scope scope = resolveScope(content, request.location(), cursor);
        List<Unit> units = buildUnits(content, scope);
        return run(content, scope, units, keyword, request.maxHits(), request.maxChars(), cursor);
    }

    private static DocumentSearchResult run(WordContent content, Scope scope, List<Unit> units, String keyword,
                                            int maxHits, int maxChars, Cursor cursor) {
        List<DocumentSearchHit> hits = new ArrayList<>();
        int usedChars = 0;
        boolean complete = true;
        String continuation = null;
        boolean started = cursor == null;
        scan:
        for (Unit unit : units) {
            if (!started) {
                if (!unit.key().equals(cursor.unitKey())) {
                    continue;
                }
                started = true;
            }
            int from = cursor != null && unit.key().equals(cursor.unitKey()) ? cursor.charIndex() : 0;
            String text = unit.text();
            if (from > text.length()) {
                throw new SprigException("检索续读游标无效：字符偏移 " + from + " 超出 " + unit.location()
                        + " 的长度（" + text.length() + "）；请重新发起不带 cursor 的检索");
            }
            int index = indexOfIgnoreCase(text, keyword, from);
            while (index >= 0) {
                String excerpt = TextSlicing.clip(
                        TextSlicing.snippet(text, index, keyword.length(), EXCERPT_BEFORE, EXCERPT_AFTER), EXCERPT_MAX);
                if (hits.size() >= maxHits) {
                    continuation = Cursor.format(scope.token(), unit.key(), index);
                    complete = false;
                    break scan;
                }
                int remaining = maxChars - usedChars;
                if (remaining <= 0 || (excerpt.length() > remaining && remaining < MIN_EXCERPT_BUDGET)) {
                    continuation = Cursor.format(scope.token(), unit.key(), index);
                    complete = false;
                    break scan;
                }
                if (excerpt.length() > remaining) {
                    excerpt = TextSlicing.clip(excerpt, remaining);
                }
                hits.add(new DocumentSearchHit(unit.location(), unit.title(), excerpt, unit.kind()));
                usedChars += excerpt.length();
                index = indexOfIgnoreCase(text, keyword, index + keyword.length());
            }
        }
        if (!started) {
            throw new SprigException("检索续读游标已失效：未找到续读位置 " + cursor.unitKey()
                    + "；请重新发起不带 cursor 的检索");
        }
        String base = describeScope(content, scope, units);
        String searchedRange;
        if (complete) {
            searchedRange = base + "；已搜索完请求范围，共命中 " + hits.size() + " 条"
                    + (hits.isEmpty() ? "（请求范围内未找到该关键词）" : "");
        } else {
            searchedRange = base + "；本次返回 " + hits.size() + " 条命中，请求范围尚未搜完，"
                    + "请用 continuation 继续（不可据此判断全文无命中）";
        }
        return new DocumentSearchResult(DocumentFormat.DOCX, "", List.copyOf(hits), searchedRange, complete,
                continuation, missing(content, scope, units));
    }

    private static List<Unit> buildUnits(WordContent content, Scope scope) {
        List<Unit> units = new ArrayList<>();
        switch (scope.kind()) {
            case ALL -> {
                addParagraphUnits(units, content, 1, content.paragraphs().size());
                for (WordTableGrid table : content.tables()) {
                    addTableUnits(units, table, 0, 0, 0, 0);
                }
                for (WordContent.Part header : content.headers()) {
                    addPartUnit(units, header);
                }
                for (WordContent.Part footer : content.footers()) {
                    addPartUnit(units, footer);
                }
            }
            case PARAGRAPH -> addParagraphUnits(units, content, scope.first(), scope.last());
            case TABLE -> {
                WordTableGrid table = content.table(scope.table());
                if (table == null) {
                    throw new SprigException("搜索范围 table:" + scope.table() + " 不存在（文档共 "
                            + content.tables().size() + " 个表格）");
                }
                addTableUnits(units, table, scope.row1(), scope.col1(), scope.row2(), scope.col2());
            }
            case HEADER -> {
                WordContent.Part part = content.header(scope.first());
                if (part == null) {
                    throw new SprigException("搜索范围 header:" + scope.first() + " 不存在（文档共 "
                            + content.headers().size() + " 个页眉）");
                }
                addPartUnit(units, part);
            }
            case FOOTER -> {
                WordContent.Part part = content.footer(scope.first());
                if (part == null) {
                    throw new SprigException("搜索范围 footer:" + scope.first() + " 不存在（文档共 "
                            + content.footers().size() + " 个页脚）");
                }
                addPartUnit(units, part);
            }
            default -> throw new SprigException("不支持的 DOCX 搜索范围");
        }
        return units;
    }

    private static void addParagraphUnits(List<Unit> units, WordContent content, int first, int last) {
        for (int number = first; number <= last; number++) {
            WordContent.Paragraph paragraph = content.paragraph(number);
            if (paragraph == null || paragraph.text().isBlank()) {
                continue;
            }
            String title = paragraph.heading()
                    ? "第 " + number + " 段 · " + (paragraph.headingPath().isBlank() ? "标题" : paragraph.headingPath())
                    : "第 " + number + " 段" + (paragraph.headingPath().isBlank() ? "" : " · " + paragraph.headingPath());
            units.add(new Unit("p:" + number, "paragraph:" + number, title,
                    paragraph.heading() ? "标题" : "段落", paragraph.text()));
        }
    }

    private static void addTableUnits(List<Unit> units, WordTableGrid table, int row1, int col1, int row2, int col2) {
        boolean bounded = row1 > 0;
        for (WordTableGrid.LogicalCell cell : table.anchors()) {
            if (bounded && (cell.row() < row1 || cell.row() > row2 || cell.col() < col1 || cell.col() > col2)) {
                continue;
            }
            if (cell.text() == null || cell.text().isBlank()) {
                continue;
            }
            String address = cell.address();
            units.add(new Unit("t:" + table.number() + "!" + address, "table:" + table.number() + "!" + address,
                    "表格 " + table.number() + "!" + address, "表格", cell.text()));
        }
    }

    private static void addPartUnit(List<Unit> units, WordContent.Part part) {
        if (part.empty()) {
            return;
        }
        boolean header = "header".equals(part.kind());
        String key = (header ? "h:" : "f:") + part.number();
        units.add(new Unit(key, part.kind() + ":" + part.number(), part.label(),
                header ? "页眉" : "页脚", part.text()));
    }

    private static List<String> missing(WordContent content, Scope scope, List<Unit> units) {
        Set<String> missing = new LinkedHashSet<>();
        missing.add("检索仅覆盖正文段落、表格锚点单元格、页眉与页脚可见文字；文本框、形状、公式、脚注/尾注、批注、"
                + "内容控件、修订内容及域代码未检索");
        if (content.activeContent()) {
            missing.add("文档含宏、ActiveX 或嵌入对象等活动内容：不执行其中任何指令，仅检索可见文字");
        }
        missing.addAll(content.revisions().warnings());
        for (WordTableGrid table : content.tables()) {
            if (table.merged()) {
                missing.add("表格 " + table.number() + " 含合并单元格：仅检索锚点单元格文字，覆盖位置不重复命中");
            }
            missing.addAll(table.notes());
        }
        if (units.isEmpty()) {
            missing.add("请求范围内没有可检索的非空文字（空段/空单元格不参与检索）");
        }
        return List.copyOf(missing);
    }

    private static String describeScope(WordContent content, Scope scope, List<Unit> units) {
        return switch (scope.kind()) {
            case ALL -> {
                int tableUnits = 0;
                for (WordTableGrid table : content.tables()) {
                    tableUnits += table.anchors().size();
                }
                long headers = content.nonEmptyParts(content.headers()).size();
                long footers = content.nonEmptyParts(content.footers()).size();
                yield "全文（正文段落 " + content.paragraphs().size() + " 段；表格 " + content.tables().size()
                        + " 个共 " + tableUnits + " 个锚点单元格；页眉 " + headers + " 个、页脚 " + footers + " 个）";
            }
            case PARAGRAPH -> "paragraph:" + scope.first() + "-" + scope.last() + "（正文段落，共 "
                    + (scope.last() - scope.first() + 1) + " 段）";
            case TABLE -> {
                boolean bounded = scope.row1() > 0;
                String range = bounded
                        ? WordTableGrid.address(scope.row1(), scope.col1()) + ":"
                        + WordTableGrid.address(scope.row2(), scope.col2())
                        : "";
                yield "table:" + scope.table() + (bounded ? "!" + range : "") + "（范围内 " + units.size() + " 个锚点单元格）";
            }
            case HEADER -> "header:" + scope.first() + "（页眉 " + scope.first() + "）";
            case FOOTER -> "footer:" + scope.first() + "（页脚 " + scope.first() + "）";
        };
    }

    private static Scope resolveScope(WordContent content, String location, Cursor cursor) {
        String raw = location == null ? "" : location.trim();
        if (cursor != null) {
            Scope cursorScope = parseScope(content, cursor.scopeToken(), true);
            if (!raw.isEmpty()) {
                Scope requested = parseScope(content, raw, false);
                if (!requested.token().equals(cursorScope.token())) {
                    throw new SprigException("检索续读游标与 location 不一致：cursor 属于 " + cursorScope.token()
                            + "，location 为 " + raw + "；续读请沿用上次 location 或留空");
                }
            }
            return cursorScope;
        }
        if (raw.isEmpty()) {
            return new Scope("all", Kind.ALL, 0, 0, 0, 0, 0, 0, 0);
        }
        return parseScope(content, raw, false);
    }

    private static Scope parseScope(WordContent content, String location, boolean fromCursor) {
        String lower = location.toLowerCase(Locale.ROOT);
        if (lower.equals("all")) {
            return new Scope("all", Kind.ALL, 0, 0, 0, 0, 0, 0, 0);
        }
        if (lower.startsWith("paragraph:")) {
            Matcher matcher = PARAGRAPH_SCOPE.matcher(location);
            if (!matcher.matches()) {
                throw new SprigException("搜索范围 paragraph 无效: " + location + "（示例 paragraph:1-10 或 paragraph:3）");
            }
            int first = parsePositive(matcher.group(1), "段落序号");
            int last = matcher.group(2) == null ? first : parsePositive(matcher.group(2), "段落序号");
            if (last < first) {
                throw new SprigException("搜索范围无效: " + location + "（结束段号不能小于起始段号）");
            }
            int total = content.paragraphs().size();
            if (first > total) {
                throw new SprigException("搜索范围 " + location + " 超出文档正文段数（共 " + total + " 段）");
            }
            last = Math.min(last, total);
            String token = "paragraph:" + first + (last == first ? "" : "-" + last);
            return new Scope(token, Kind.PARAGRAPH, first, last, 0, 0, 0, 0, 0);
        }
        if (lower.startsWith("table:")) {
            Matcher matcher = TABLE_SCOPE.matcher(location);
            if (!matcher.matches()) {
                throw new SprigException("搜索范围 table 无效: " + location + "（示例 table:1、table:1!A1:C4 或 table:1!B2）");
            }
            int table = parsePositive(matcher.group(1), "表格序号");
            String rest = matcher.group(2);
            if (rest == null || rest.isBlank()) {
                return new Scope("table:" + table, Kind.TABLE, 0, 0, table, 0, 0, 0, 0);
            }
            String[] parts = rest.split(":", -1);
            if (parts.length > 2 || parts[0].isBlank() || (parts.length == 2 && parts[1].isBlank())) {
                throw new SprigException("搜索范围表格区域无效: " + location + "（示例 table:1!A1:C4 或 table:1!B2）");
            }
            int[] start = parseCellReference(parts[0], location);
            int[] end = parts.length == 2 ? parseCellReference(parts[1], location) : start;
            if (end[0] < start[0] || end[1] < start[1]) {
                throw new SprigException("搜索范围表格区域起止顺序无效: " + location);
            }
            String range = parts.length == 1
                    ? WordTableGrid.address(start[0], start[1])
                    : WordTableGrid.address(start[0], start[1]) + ":" + WordTableGrid.address(end[0], end[1]);
            return new Scope("table:" + table + "!" + range, Kind.TABLE, 0, 0, table,
                    start[0], start[1], end[0], end[1]);
        }
        if (lower.startsWith("header:") || lower.startsWith("footer:")) {
            Matcher matcher = PART_SCOPE.matcher(location);
            if (!matcher.matches()) {
                throw new SprigException("搜索范围页眉/页脚无效: " + location + "（示例 header:1 或 footer:1）");
            }
            String kind = matcher.group(1).toLowerCase(Locale.ROOT);
            int number = parsePositive(matcher.group(2), "页眉/页脚序号");
            return new Scope(kind + ":" + number, "header".equals(kind) ? Kind.HEADER : Kind.FOOTER,
                    number, number, 0, 0, 0, 0, 0);
        }
        if (lower.startsWith("page:")) {
            throw new SprigException("DOCX 无排版引擎，不支持按 page:N 检索；请用 paragraph:N-M、table:T 或留空检索全文: " + location);
        }
        throw new SprigException("不支持的 DOCX 检索范围: " + location
                + "；支持 paragraph:N-M、table:T、table:T!A1:C4、header:N、footer:N 或留空检索全文"
                + (fromCursor ? "（或检索游标失效，请重新发起检索）" : ""));
    }

    private static int[] parseCellReference(String raw, String location) {
        String ref = raw.trim();
        Matcher rc = RC_REFERENCE.matcher(ref);
        if (rc.matches()) {
            return new int[]{parsePositive(rc.group(1), "行号"), parsePositive(rc.group(2), "列号")};
        }
        Matcher a1 = A1_REFERENCE.matcher(ref);
        if (a1.matches()) {
            try {
                return new int[]{parsePositive(a1.group(2), "行号"), WordTableGrid.columnIndex(a1.group(1))};
            } catch (IllegalArgumentException ex) {
                throw new SprigException("无法解析列字母 '" + a1.group(1) + "'（" + location + "）", ex);
            }
        }
        throw new SprigException("无法解析单元格引用 '" + raw + "'（" + location + "）；示例 A1、B2 或 A1:C4");
    }

    private static int indexOfIgnoreCase(String text, String keyword, int from) {
        int maximum = text.length() - keyword.length();
        for (int i = Math.max(0, from); i <= maximum; i++) {
            if (text.regionMatches(true, i, keyword, 0, keyword.length())) {
                return i;
            }
        }
        return -1;
    }

    private static int parsePositive(String raw, String label) {
        try {
            int value = Integer.parseInt(raw);
            if (value <= 0) {
                throw new SprigException(label + "必须为正整数: " + raw);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new SprigException(label + "无效: " + raw + "（应为正整数）", ex);
        }
    }

    private enum Kind { ALL, PARAGRAPH, TABLE, HEADER, FOOTER }

    private record Scope(String token, Kind kind, int first, int last, int table,
                         int row1, int col1, int row2, int col2) {
    }

    private record Unit(String key, String location, String title, String kind, String text) {
    }

    private record Cursor(String scopeToken, String unitKey, int charIndex) {
        static Cursor parse(String raw) {
            String value = raw == null ? "" : raw.trim();
            if (value.isEmpty()) {
                return null;
            }
            String[] parts = value.split("\\|", 3);
            if (parts.length != 3 || !CURSOR_PREFIX.equals(parts[0]) || parts[1].isBlank() || parts[2].isBlank()) {
                throw new SprigException("检索续读游标无效: " + raw + "；请重新发起不带 cursor 的检索");
            }
            int at = parts[2].lastIndexOf('@');
            if (at <= 0 || at == parts[2].length() - 1) {
                throw new SprigException("检索续读游标无效: " + raw + "；请重新发起不带 cursor 的检索");
            }
            String unitKey = parts[2].substring(0, at);
            int index;
            try {
                index = Integer.parseInt(parts[2].substring(at + 1));
            } catch (NumberFormatException ex) {
                throw new SprigException("检索续读游标中的字符偏移无效: " + raw, ex);
            }
            if (index < 0) {
                throw new SprigException("检索续读游标中的字符偏移不能为负数: " + raw);
            }
            return new Cursor(parts[1], unitKey, index);
        }

        static String format(String scopeToken, String unitKey, int charIndex) {
            return CURSOR_PREFIX + "|" + scopeToken + "|" + unitKey + "@" + charIndex;
        }
    }
}
