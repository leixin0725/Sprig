package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchResult;

import java.util.ArrayList;
import java.util.List;

/**
 * 表格定向检索的公共引擎：按工作表与行流式扫描，大小写不敏感匹配工作表名、单元格显示值与公式原文。
 * 命中上限或字符预算用尽时停在“下一个尚未产出的命中候选单元格”，把位置写入 continuation；
 * 只有整段检索范围确实扫描完毕才返回 complete=true，未扫完时 missing 明确提示不能据此断言不存在。
 */
public final class SheetSearchEngine {

    private static final CellRefs.Range FULL = new CellRefs.Range(0, 0, CellRefs.MAX_ROWS - 1, CellRefs.MAX_COLS - 1);
    private static final int MAX_EXCERPT_CHARS = 240;
    private static final int MIN_EXCERPT_BUDGET = 24;

    private SheetSearchEngine() {
    }

    /** 检索所需的工作簿能力；XLSX 由事件解析实现，旧版 XLS 由 HSSF 行迭代实现。 */
    public interface SearchSource {
        List<String> sheetNames();

        /** 扫描 [fromRow, toRow] × [fromCol, toCol] 内的非空单元格；handler 返回 false 时尽快停止。 */
        RangeReadAssembler.ScanSummary scan(String sheetName, int fromRow, int toRow, int fromCol, int toCol,
                                            RangeReadAssembler.RowHandler handler);

        /** 仅用于命中说明的工作表使用范围（例如 A1:D2000）；无法快速得知时返回 null。 */
        String usedRangeText(String sheetName);
    }

    private record Touched(String name, int fromRow, int toRow, boolean done, boolean nameOnly) {
    }

    public static DocumentSearchResult search(SearchSource source, DocumentFormat format, String title,
                                              String keyword, SheetLocation location, String cursor,
                                              int maxHits, int maxChars) {
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            throw new SprigException("检索关键词不能为空");
        }
        int hitLimit = maxHits <= 0 ? 8 : Math.min(maxHits, 20);
        int budgetLimit = maxChars < 500 ? 500 : maxChars;
        List<String> names = source.sheetNames();
        if (names == null || names.isEmpty()) {
            throw new SprigException("工作簿没有可检索的工作表");
        }

        boolean allSheets;
        String scopeSheet;
        CellRefs.Range scopeRange;
        String sheet;
        int row;
        int col;
        if (cursor != null && !cursor.isBlank()) {
            SheetCursor.SearchState state = SheetCursor.decodeSearch(cursor);
            if (!state.keyword().equalsIgnoreCase(kw)) {
                throw new SprigException("检索 cursor 对应的关键词与当前请求不一致，请重新发起检索（不要混用不同关键词的 continuation）");
            }
            if (!names.contains(state.sheet())) {
                throw new SprigException("检索 cursor 对应的工作表不存在（文件可能已变化），请重新发起检索: " + state.sheet());
            }
            allSheets = state.allSheets();
            scopeSheet = state.scopeSheet();
            scopeRange = state.scopeRange();
            sheet = state.sheet();
            row = state.row();
            col = state.col();
            if (!allSheets) {
                scopeSheet = resolveSheet(names, scopeSheet);
                sheet = scopeSheet;
            }
        } else {
            SheetLocation scope = location == null ? SheetLocation.all() : location;
            if (scope.allSheets()) {
                allSheets = true;
                scopeSheet = null;
                scopeRange = null;
                sheet = names.get(0);
                row = 0;
                col = -1;
            } else {
                allSheets = false;
                scopeSheet = resolveSheet(names, scope.sheetName());
                scopeRange = scope.range();
                sheet = scopeSheet;
                row = scopeRange == null ? 0 : scopeRange.r1();
                col = -1;
            }
        }

        List<DocumentSearchHit> hits = new ArrayList<>();
        List<Touched> touched = new ArrayList<>();
        int budget = budgetLimit;
        SheetCursor.SearchState next = null;
        int sheetIndex = names.indexOf(sheet);

        while (sheetIndex < names.size()) {
            String current = names.get(sheetIndex);
            boolean single = !allSheets;
            CellRefs.Range bounds = single && scopeRange != null ? scopeRange : FULL;
            int baseRow = scopeRange != null && single ? scopeRange.r1() : 0;
            int baseCol = scopeRange != null && single ? scopeRange.c1() : 0;

            if (col == -1) {
                boolean nameEligible = !single || scopeRange == null;
                if (nameEligible && TextSlicing.containsIgnoreCase(current, kw)) {
                    String used = source.usedRangeText(current);
                    String excerpt = "工作表「" + current + "」" + (used != null ? "使用范围 " + used : "使用范围未统计");
                    hits.add(new DocumentSearchHit("sheet:" + current, "工作表 " + current, excerpt, "工作表"));
                    if (hits.size() >= hitLimit) {
                        next = new SheetCursor.SearchState(kw, allSheets, scopeSheet, scopeRange, current, baseRow, baseCol);
                        touched.add(new Touched(current, baseRow, baseRow, false, true));
                        break;
                    }
                }
                row = baseRow;
                col = baseCol;
            }

            int firstRow = row;
            int firstCol = col;
            int[] stop = {-1, -1};
            int[] lastSeen = {-1};
            int[] budgetRef = {budget};
            String currentSheet = current;
            RangeReadAssembler.ScanSummary ignored = source.scan(current, firstRow, bounds.r2(), bounds.c1(), bounds.c2(),
                    (rowIndex, cells) -> {
                        for (CellView cell : cells) {
                            if (cell.col() < bounds.c1() || cell.col() > bounds.c2()) {
                                continue;
                            }
                            if (rowIndex == firstRow && cell.col() < firstCol) {
                                continue;
                            }
                            lastSeen[0] = rowIndex;
                            boolean formulaMatch = cell.formula() != null
                                    && TextSlicing.containsIgnoreCase("=" + cell.formula(), kw);
                            boolean displayMatch = TextSlicing.containsIgnoreCase(cell.display(), kw);
                            if (!formulaMatch && !displayMatch) {
                                continue;
                            }
                            if (hits.size() >= hitLimit || budgetRef[0] < MIN_EXCERPT_BUDGET) {
                                stop[0] = rowIndex;
                                stop[1] = cell.col();
                                return false;
                            }
                            String excerpt = CellText.excerpt(cell, kw, Math.min(MAX_EXCERPT_CHARS, budgetRef[0]));
                            String ref = CellRefs.cellRef(rowIndex, cell.col());
                            hits.add(new DocumentSearchHit("sheet:" + currentSheet + "!" + ref,
                                    currentSheet + "!" + ref, excerpt, formulaMatch ? "公式" : "单元格"));
                            budgetRef[0] -= excerpt.length();
                        }
                        return true;
                    });
            budget = budgetRef[0];

            if (stop[0] >= 0) {
                next = new SheetCursor.SearchState(kw, allSheets, scopeSheet, scopeRange, current, stop[0], stop[1]);
                touched.add(new Touched(current, firstRow, stop[0], false, false));
                break;
            }
            touched.add(new Touched(current, firstRow, lastSeen[0] >= 0 ? lastSeen[0] : firstRow, true, false));
            if (single) {
                break;
            }
            sheetIndex++;
            if (sheetIndex >= names.size()) {
                break;
            }
            row = 0;
            col = -1;
        }

        boolean complete = next == null;
        String searchedRange = searchedRange(names, allSheets, scopeSheet, scopeRange, touched, complete);
        List<String> missing = new ArrayList<>();
        if (!complete) {
            missing.add("检索尚未完成：尚有范围未扫描，不能据此断定不存在匹配项；请使用 continuation 继续检索");
        }
        missing.add("检索基于上次保存的公式缓存值与公式原文，未重新计算公式；不检索批注、图表、嵌入对象或外部链接内容");
        return new DocumentSearchResult(format, "", hits, searchedRange, complete,
                complete ? null : SheetCursor.encodeSearch(next), missing);
    }

    private static String resolveSheet(List<String> names, String wanted) {
        for (String name : names) {
            if (name.equals(wanted)) {
                return name;
            }
        }
        for (String name : names) {
            if (name.equalsIgnoreCase(wanted)) {
                return name;
            }
        }
        throw new SprigException("工作表不存在：「" + wanted + "」；可用工作表：" + describeNames(names));
    }

    public static String describeNames(List<String> names) {
        int shown = Math.min(names.size(), 12);
        String joined = String.join("、", names.subList(0, shown));
        return names.size() > shown ? joined + " 等 " + names.size() + " 张" : joined;
    }

    private static String searchedRange(List<String> names, boolean allSheets, String scopeSheet,
                                        CellRefs.Range scopeRange, List<Touched> touched, boolean complete) {
        if (complete) {
            if (allSheets) {
                return "已搜索全部 " + names.size() + " 张工作表：" + describeNames(names);
            }
            if (scopeRange != null) {
                return "已搜索 " + scopeSheet + "!" + scopeRange.ref() + "（全部范围）";
            }
            return "已搜索工作表 " + scopeSheet + "（全部非空行）";
        }
        List<String> parts = new ArrayList<>();
        for (Touched t : touched) {
            parts.add(describeTouched(t, scopeRange));
        }
        StringBuilder sb = new StringBuilder("已搜索 ").append(String.join("；", parts));
        Touched last = touched.isEmpty() ? null : touched.get(touched.size() - 1);
        if (last == null) {
            sb.append("；范围尚未扫描");
        } else if (allSheets) {
            int lastIndex = names.indexOf(last.name());
            if (!last.done() || last.nameOnly() || lastIndex < names.size() - 1) {
                sb.append("；其余范围未搜索");
            } else {
                sb.append("；本次范围尚未扫完");
            }
        } else if (last.nameOnly()) {
            sb.append("；单元格范围尚未扫描");
        } else if (!last.done()) {
            sb.append("；该范围尚未扫完");
        } else {
            sb.append("；本次范围尚未扫完");
        }
        return sb.toString();
    }

    private static String describeTouched(Touched t, CellRefs.Range scopeRange) {
        if (t.nameOnly()) {
            return t.name() + " 的工作表名（单元格尚未扫描）";
        }
        String subject = scopeRange != null ? t.name() + "!" + scopeRange.ref() : t.name();
        if (t.done()) {
            if (scopeRange == null && t.fromRow() == 0) {
                return t.name() + "（全部非空行）";
            }
            if (scopeRange != null && t.fromRow() == scopeRange.r1()) {
                return subject + "（全部范围）";
            }
            return subject + " 第 " + (t.fromRow() + 1) + " 行至末尾";
        }
        if (t.fromRow() == t.toRow()) {
            return subject + " 第 " + (t.fromRow() + 1) + " 行";
        }
        return subject + " 第 " + (t.fromRow() + 1) + "–" + (t.toRow() + 1) + " 行";
    }
}
