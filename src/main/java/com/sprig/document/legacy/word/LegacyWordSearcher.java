package com.sprig.document.legacy.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.document.support.TextSlicing;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旧版 DOC 定向检索：在清理后的段落文字（含表格单元格内段落）中大小写不敏感匹配。
 * 命中位置 paragraph:N 可回读；命中上限或字符预算用尽时返回 continuation，范围未搜完时 complete=false。
 */
final class LegacyWordSearcher {

    private static final Pattern PARAGRAPH_SCOPE = Pattern.compile("^paragraph:(\\d+)(?:-(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_SCOPE = Pattern.compile("^table:(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final String CURSOR_PREFIX = "search";
    private static final int EXCERPT_BEFORE = 32;
    private static final int EXCERPT_AFTER = 72;
    private static final int EXCERPT_MAX = 160;
    private static final int MIN_EXCERPT_BUDGET = 20;

    private LegacyWordSearcher() {
    }

    static DocumentSearchResult search(Path file, DocumentSearchRequest request) {
        String keyword = request.keyword() == null ? "" : request.keyword().trim();
        if (keyword.isEmpty()) {
            throw new SprigException("检索关键词不能为空");
        }
        LegacyWordContent content = LegacyWordContentReader.read(file);
        Cursor cursor = Cursor.parse(request.cursor());
        Scope scope = resolveScope(content, request.location(), cursor);
        List<Unit> units = buildUnits(content, scope);
        return run(content, scope, units, keyword, request.maxHits(), request.maxChars(), cursor);
    }

    private static DocumentSearchResult run(LegacyWordContent content, Scope scope, List<Unit> units, String keyword,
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
        String searchedRange = complete
                ? base + "；已搜索完请求范围，共命中 " + hits.size() + " 条"
                + (hits.isEmpty() ? "（请求范围内未找到该关键词）" : "")
                : base + "；本次返回 " + hits.size() + " 条命中，请求范围尚未搜完，"
                + "请用 continuation 继续（不可据此判断全文无命中）";
        return new DocumentSearchResult(DocumentFormat.DOC, "", List.copyOf(hits), searchedRange, complete,
                continuation, missing(content, scope, units));
    }

    private static List<Unit> buildUnits(LegacyWordContent content, Scope scope) {
        List<Unit> units = new ArrayList<>();
        switch (scope.kind()) {
            case ALL -> addParagraphUnits(units, content, 1, content.paragraphs().size(), 0);
            case PARAGRAPH -> addParagraphUnits(units, content, scope.first(), scope.last(), 0);
            case TABLE -> {
                LegacyWordContent.TableData table = content.table(scope.table());
                if (table == null) {
                    throw new SprigException("搜索范围 table:" + scope.table() + " 不存在（HWPF 共识别 "
                            + content.tables().size() + " 个表格）");
                }
                addParagraphUnits(units, content, 1, content.paragraphs().size(), scope.table());
            }
            default -> throw new SprigException("不支持的旧版 DOC 搜索范围");
        }
        return units;
    }

    private static void addParagraphUnits(List<Unit> units, LegacyWordContent content, int first, int last,
                                          int onlyTable) {
        for (int number = first; number <= last; number++) {
            LegacyWordContent.Paragraph paragraph = content.paragraph(number);
            if (paragraph == null || paragraph.text().isBlank()) {
                continue;
            }
            if (onlyTable > 0 && paragraph.tableNumber() != onlyTable) {
                continue;
            }
            String title = "第 " + number + " 段" + (paragraph.inTable() ? " · 表格内段落" : "");
            units.add(new Unit("p:" + number, "paragraph:" + number, title,
                    paragraph.inTable() ? "表格" : "段落", paragraph.text()));
        }
    }

    private static List<String> missing(LegacyWordContent content, Scope scope, List<Unit> units) {
        Set<String> missing = new LinkedHashSet<>();
        missing.add("旧版 DOC 检索仅覆盖清理后的段落文字（含表格单元格内段落，命中位置为 paragraph:N）；"
                + "未检索页眉页脚、脚注/尾注、批注、文本框、形状及域代码");
        missing.add("段落/单元格/行结束等 Word 控制符已清理；表格结构未单独展开为检索单位（表格文字按段落文字检索）");
        if (content.activeContent()) {
            missing.add("文档含宏或活动内容：仅只读检索可见文字，不执行其中任何指令，写入一律拒绝");
        }
        missing.addAll(content.extractionWarnings());
        for (LegacyWordContent.TableData table : content.tables()) {
            if (table.merged()) {
                missing.add("表格 " + table.number() + " 含合并单元格：按 HWPF 物理单元格顺序尽力读取，检索以清理后的段落文字为准");
            }
        }
        if (units.isEmpty()) {
            missing.add("请求范围内没有可检索的非空文字（空段不参与检索）");
        }
        return List.copyOf(missing);
    }

    private static String describeScope(LegacyWordContent content, Scope scope, List<Unit> units) {
        return switch (scope.kind()) {
            case ALL -> {
                long inTable = content.paragraphs().stream().filter(LegacyWordContent.Paragraph::inTable).count();
                yield "全文（清理后段落 " + content.paragraphs().size() + " 段，其中表格内段落 " + inTable + " 段）";
            }
            case PARAGRAPH -> "paragraph:" + scope.first() + "-" + scope.last() + "（正文段落，共 "
                    + (scope.last() - scope.first() + 1) + " 段）";
            case TABLE -> "table:" + scope.table() + "（表格内段落 " + units.size() + " 段，命中位置为 paragraph:N）";
        };
    }

    private static Scope resolveScope(LegacyWordContent content, String location, Cursor cursor) {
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
            return new Scope("all", Kind.ALL, 0, 0, 0);
        }
        return parseScope(content, raw, false);
    }

    private static Scope parseScope(LegacyWordContent content, String location, boolean fromCursor) {
        String lower = location.toLowerCase(Locale.ROOT);
        if (lower.equals("all")) {
            return new Scope("all", Kind.ALL, 0, 0, 0);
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
                throw new SprigException("搜索范围 " + location + " 超出文档段数（共 " + total + " 段）");
            }
            last = Math.min(last, total);
            String token = "paragraph:" + first + (last == first ? "" : "-" + last);
            return new Scope(token, Kind.PARAGRAPH, first, last, 0);
        }
        if (lower.startsWith("table:")) {
            Matcher matcher = TABLE_SCOPE.matcher(location);
            if (!matcher.matches()) {
                throw new SprigException("搜索范围 table 无效: " + location
                        + "（旧版 DOC 仅支持把整张基础表格 table:T 的单元格文字按段落检索）");
            }
            int table = parsePositive(matcher.group(1), "表格序号");
            return new Scope("table:" + table, Kind.TABLE, 0, 0, table);
        }
        if (lower.startsWith("page:")) {
            throw new SprigException("旧版 DOC 无排版引擎，不支持按 page:N 检索；请用 paragraph:N-M 或留空检索全文: " + location);
        }
        if (lower.startsWith("header:") || lower.startsWith("footer:")) {
            throw new SprigException("旧版 DOC 暂不支持检索页眉页脚；请用段落检索或 Word 查看: " + location);
        }
        throw new SprigException("不支持的旧版 DOC 检索范围: " + location
                + "；支持 paragraph:N-M、table:T 或留空检索全文"
                + (fromCursor ? "（或检索游标失效，请重新发起检索）" : ""));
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

    private enum Kind { ALL, PARAGRAPH, TABLE }

    private record Scope(String token, Kind kind, int first, int last, int table) {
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
