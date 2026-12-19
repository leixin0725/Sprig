package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * 表格续读/续搜 cursor 的编解码；cursor 对调用方不透明，携带定位范围、下一未处理位置与（检索时的）关键词。
 * 结构固定、带版本前缀，损坏或错用（例如把检索 cursor 传给续读）都会报可执行的中文错误，不静默从头开始。
 */
public final class SheetCursor {

    private static final String READ = "r1";
    private static final String OVERVIEW = "o1";
    private static final String SEARCH = "s1";

    private SheetCursor() {
    }

    /** 范围续读位置：nextCol = -1 表示从 nextRow 的第一个非空单元格开始；charOffset 为完整渲染文本内的字符偏移。 */
    public record ReadState(String sheetName, CellRefs.Range range, int nextRow, int nextCol, int charOffset) {
    }

    /**
     * 检索位置：allSheets 表示范围为全部工作表；scopeRange 非空表示限定了单元格范围（此时不产出工作表名命中）。
     * col = -1 表示位于工作表开头、尚无单元格被扫描；(row, col) 否则指向下一个尚未处理的单元格。
     */
    public record SearchState(String keyword, boolean allSheets, String scopeSheet, CellRefs.Range scopeRange,
                              String sheet, int row, int col) {
    }

    public static String encodeOverview(int nextSheetIndex) {
        if (nextSheetIndex < 0) {
            throw new SprigException("工作表续读位置无效: " + nextSheetIndex);
        }
        return OVERVIEW + "|" + nextSheetIndex;
    }

    public static String encodeRead(ReadState state) {
        CellRefs.Range range = state.range();
        return READ + "|" + b64(state.sheetName()) + "|" + range.r1() + "|" + range.c1() + "|" + range.r2() + "|"
                + range.c2() + "|" + state.nextRow() + "|" + state.nextCol() + "|" + state.charOffset();
    }

    public static String encodeSearch(SearchState state) {
        String scope = state.scopeRange() == null ? "-"
                : state.scopeRange().r1() + "," + state.scopeRange().c1() + ","
                + state.scopeRange().r2() + "," + state.scopeRange().c2();
        return SEARCH + "|" + b64(state.keyword()) + "|" + (state.allSheets() ? "1" : "0") + "|"
                + b64(state.scopeSheet() == null ? "" : state.scopeSheet()) + "|" + scope + "|"
                + b64(state.sheet()) + "|" + state.row() + "|" + state.col();
    }

    /** 返回 cursor 类别：overview / read / search；空或非法 cursor 直接报错。 */
    public static String tagOf(String cursor) {
        String raw = requireCursor(cursor);
        String tag = raw.substring(0, Math.min(raw.length(), raw.indexOf('|') < 0 ? raw.length() : raw.indexOf('|')));
        return switch (tag) {
            case OVERVIEW -> "overview";
            case READ -> "read";
            case SEARCH -> "search";
            default -> throw invalid(cursor);
        };
    }

    /** 仅当 cursor 是工作表概览 cursor 时返回下一工作表下标，否则返回 null。 */
    public static Integer decodeOverview(String cursor) {
        String raw = cursor == null ? "" : cursor.trim();
        if (!raw.startsWith(OVERVIEW + "|")) {
            return null;
        }
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 2) {
            throw invalid(cursor);
        }
        int next = parseInt(parts[1], cursor);
        if (next < 0) {
            throw invalid(cursor);
        }
        return next;
    }

    /** 仅当 cursor 是范围续读 cursor 时返回状态，否则返回 null。 */
    public static ReadState decodeRead(String cursor) {
        String raw = cursor == null ? "" : cursor.trim();
        if (!raw.startsWith(READ + "|")) {
            return null;
        }
        String[] parts = raw.split("\\|", -1);
        if (parts.length != 9) {
            throw invalid(cursor);
        }
        String sheet = unb64(parts[1], cursor);
        if (sheet.isBlank()) {
            throw invalid(cursor);
        }
        int r1 = parseInt(parts[2], cursor);
        int c1 = parseInt(parts[3], cursor);
        int r2 = parseInt(parts[4], cursor);
        int c2 = parseInt(parts[5], cursor);
        int nextRow = parseInt(parts[6], cursor);
        int nextCol = parseInt(parts[7], cursor);
        int offset = parseInt(parts[8], cursor);
        CellRefs.Range range;
        try {
            range = new CellRefs.Range(r1, c1, r2, c2);
        } catch (SprigException ex) {
            throw invalid(cursor);
        }
        if (nextRow < range.r1() || nextRow > range.r2() || offset < 0
                || (nextCol != -1 && (nextCol < range.c1() || nextCol > range.c2()))) {
            throw invalid(cursor);
        }
        return new ReadState(sheet, range, nextRow, nextCol, offset);
    }

    public static SearchState decodeSearch(String cursor) {
        String raw = requireCursor(cursor);
        String[] parts = raw.split("\\|", -1);
        if (!SEARCH.equals(parts[0]) || parts.length != 8) {
            throw invalid(cursor);
        }
        String keyword = unb64(parts[1], cursor);
        if (keyword.isBlank()) {
            throw invalid(cursor);
        }
        boolean allSheets = switch (parts[2]) {
            case "1" -> true;
            case "0" -> false;
            default -> throw invalid(cursor);
        };
        String scopeSheet = unb64(parts[3], cursor);
        CellRefs.Range scopeRange = parseScopeRange(parts[4], cursor);
        String sheet = unb64(parts[5], cursor);
        int row = parseInt(parts[6], cursor);
        int col = parseInt(parts[7], cursor);
        if (sheet.isBlank() || row < 0 || row >= CellRefs.MAX_ROWS || col < -1 || col >= CellRefs.MAX_COLS) {
            throw invalid(cursor);
        }
        if (allSheets) {
            if (!scopeSheet.isEmpty() || scopeRange != null) {
                throw invalid(cursor);
            }
            return new SearchState(keyword, true, null, null, sheet, row, col);
        }
        if (scopeSheet.isBlank() || !scopeSheet.equals(sheet)) {
            throw invalid(cursor);
        }
        if (scopeRange != null) {
            if (row < scopeRange.r1() || row > scopeRange.r2()) {
                throw invalid(cursor);
            }
            if (col > -1 && (col < scopeRange.c1() || col > scopeRange.c2())) {
                throw invalid(cursor);
            }
        }
        return new SearchState(keyword, false, scopeSheet, scopeRange, sheet, row, col);
    }

    private static CellRefs.Range parseScopeRange(String text, String cursor) {
        if ("-".equals(text)) {
            return null;
        }
        String[] nums = text.split(",", -1);
        if (nums.length != 4) {
            throw invalid(cursor);
        }
        try {
            return new CellRefs.Range(parseInt(nums[0], cursor), parseInt(nums[1], cursor),
                    parseInt(nums[2], cursor), parseInt(nums[3], cursor));
        } catch (SprigException ex) {
            throw invalid(cursor);
        }
    }

    private static String requireCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            throw new SprigException("续读需要 cursor（上一次读取或检索结果中的 continuation）");
        }
        return cursor.trim();
    }

    private static int parseInt(String text, String cursor) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ex) {
            throw invalid(cursor);
        }
    }

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String unb64(String text, String cursor) {
        try {
            return new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw invalid(cursor);
        }
    }

    private static SprigException invalid(String cursor) {
        String shown = cursor == null ? "" : cursor.length() > 80 ? cursor.substring(0, 80) + "…" : cursor;
        return new SprigException("续读 cursor 无效（可能已过期、被截断或不是本适配器生成），请重新发起读取或检索: " + shown);
    }
}
