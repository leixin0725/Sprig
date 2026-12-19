package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadResult;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 表格有界读取：table:T / table:T!A1:C4（或 R1C1 单格），按逻辑网格逐单元格输出，单元格内超预算时以 @offset 续读。
 * 合并区域只输出锚点；范围中的覆盖位置跳过并说明归属；单独读取覆盖位置时返回锚点文字并标注。
 */
final class WordTableReader {

    private static final Pattern TABLE_LOCATION = Pattern.compile("^table:(\\d+)(?:!(.*))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern A1_REFERENCE = Pattern.compile("^([A-Za-z]{1,4})(\\d+)$");
    private static final Pattern RC_REFERENCE = Pattern.compile("^[Rr](\\d+)[Cc](\\d+)$", Pattern.CASE_INSENSITIVE);

    private WordTableReader() {
    }

    record TableTarget(int table, boolean whole, int row1, int col1, int row2, int col2,
                       int offset, String refText) {
    }

    static DocumentReadResult read(WordContent content, String location, int maxChars) {
        return read(content, parseTableTarget(location), maxChars);
    }

    static DocumentReadResult read(WordContent content, TableTarget target, int maxChars) {
        int tableNumber = target.table();
        WordTableGrid grid = content.table(tableNumber);
        if (grid == null) {
            throw new SprigException("表格 " + tableNumber + " 不存在（文档共 " + content.tables().size() + " 个表格）");
        }
        String prefix = "table:" + tableNumber + (target.whole() ? "" : "!" + target.refText());
        if (grid.rows() == 0 || grid.cols() == 0) {
            return new DocumentReadResult(DocumentFormat.DOCX, "", content.title(),
                    prefix + "（空表格，无单元格）", true, null, List.of(),
                    List.of("表格 " + tableNumber + " 为空表格（0 行或 0 列，无单元格可读）"));
        }
        int r1 = target.whole() ? 1 : target.row1();
        int c1 = target.whole() ? 1 : target.col1();
        int r2 = target.whole() ? grid.rows() : target.row2();
        int c2 = target.whole() ? grid.cols() : target.col2();
        if (!target.whole() && (r2 > grid.rows() || c2 > grid.cols())) {
            throw new SprigException("单元格区域 " + target.refText() + " 超出表格 " + tableNumber
                    + " 的范围（" + grid.rows() + " 行 × " + grid.cols() + " 列）");
        }
        return new TableRead(content, target, grid, prefix, r1, c1, r2, c2, maxChars).execute();
    }

    private static TableTarget parseTableTarget(String location) {
        Matcher matcher = TABLE_LOCATION.matcher(location);
        if (!matcher.matches()) {
            throw new SprigException("无法解析表格定位: " + location + "（示例 table:1、table:1!A1:C4、table:1!B2 或 table:1!R1C2）");
        }
        int table = parsePositive(matcher.group(1), "表格序号");
        String rest = matcher.group(2);
        if (rest == null) {
            return new TableTarget(table, true, 1, 1, 0, 0, 0, "");
        }
        if (rest.isBlank()) {
            throw new SprigException("表格定位缺少单元格引用: " + location + "（示例 table:1!A1:C4；整表读取用 table:1）");
        }
        int offset = 0;
        int at = rest.indexOf('@');
        if (at >= 0) {
            offset = parseNonNegative(rest.substring(at + 1), "表格字符偏移");
            rest = rest.substring(0, at);
        }
        String[] parts = rest.split(":", -1);
        if (parts.length > 2 || parts[0].isBlank() || (parts.length == 2 && parts[1].isBlank())) {
            throw new SprigException("无法解析表格区域: " + location + "（示例 table:1!A1:C4 或单格 table:1!B2）");
        }
        int[] start = parseCellReference(parts[0], location);
        int[] end = parts.length == 2 ? parseCellReference(parts[1], location) : start;
        if (end[0] < start[0] || end[1] < start[1]) {
            throw new SprigException("表格区域起止顺序无效: " + location + "（结束单元格应在起始单元格的右下方）");
        }
        String refText = parts.length == 1
                ? WordTableGrid.address(start[0], start[1])
                : WordTableGrid.address(start[0], start[1]) + ":" + WordTableGrid.address(end[0], end[1]);
        return new TableTarget(table, false, start[0], start[1], end[0], end[1], offset, refText);
    }

    private static int[] parseCellReference(String raw, String location) {
        String ref = raw.trim();
        Matcher rc = RC_REFERENCE.matcher(ref);
        if (rc.matches()) {
            return new int[]{parsePositive(rc.group(1), "行号"), parsePositive(rc.group(2), "列号")};
        }
        Matcher a1 = A1_REFERENCE.matcher(ref);
        if (a1.matches()) {
            int row = parsePositive(a1.group(2), "行号");
            int col;
            try {
                col = WordTableGrid.columnIndex(a1.group(1));
            } catch (IllegalArgumentException ex) {
                throw new SprigException("无法解析列字母 '" + a1.group(1) + "'（" + location + "）；列字母仅支持 A-Z，如 B2、AA10", ex);
            }
            return new int[]{row, col};
        }
        throw new SprigException("无法解析单元格引用 '" + raw + "'（" + location + "）；示例 A1、B2、A1:C4 或 R1C2");
    }

    /** 状态对象：把跨行/跨列的预算与游标状态集中在一处，避免单个方法过长。 */
    private static final class TableRead {
        private final WordContent content;
        private final TableTarget target;
        private final WordTableGrid grid;
        private final String prefix;
        private final int tableNumber;
        private final int r1;
        private final int c1;
        private final int r2;
        private final int c2;
        private final int maxChars;
        private final List<DocumentFragment> fragments = new ArrayList<>();
        private final Set<String> missing = new LinkedHashSet<>();
        private int used;
        private boolean complete = true;
        private String continuation;
        private int readCount;
        private String lastAddress;
        private boolean stopped;

        TableRead(WordContent content, TableTarget target, WordTableGrid grid, String prefix,
                  int r1, int c1, int r2, int c2, int maxChars) {
            this.content = content;
            this.target = target;
            this.grid = grid;
            this.prefix = prefix;
            this.tableNumber = target.table();
            this.r1 = r1;
            this.c1 = c1;
            this.r2 = r2;
            this.c2 = c2;
            this.maxChars = maxChars;
            if (grid.merged()) {
                missing.add("表格 " + tableNumber + " 含合并单元格：合并区域按锚点单元格输出，覆盖位置跳过；合并单元格不支持写入");
            }
            missing.addAll(grid.notes());
        }

        DocumentReadResult execute() {
            for (int r = r1; r <= r2 && !stopped; r++) {
                for (int c = c1; c <= c2; c++) {
                    if (!readCell(r, c)) {
                        break;
                    }
                }
            }
            String coverage;
            if (complete) {
                coverage = prefix + "（本次读取 " + readCount + " 个单元格"
                        + (grid.merged() ? "（合并区域仅计锚点，覆盖位置已跳过）" : "") + "，已读完）";
            } else {
                coverage = prefix + "（本次已读至 " + lastAddress + "，未读完，请用 continuation 继续）";
            }
            return new DocumentReadResult(DocumentFormat.DOCX, "", content.title(), coverage, complete, continuation,
                    List.copyOf(fragments), List.copyOf(missing));
        }

        /** @return false 表示预算耗尽需要停止整表读取 */
        private boolean readCell(int r, int c) {
            WordTableGrid.LogicalCell cell = grid.logical(r, c);
            String address = cell.address();
            boolean singleCell = r1 == r2 && c1 == c2;
            String coveredNote = null;
            if (cell.physicalRow() < 0) {
                fragments.add(new DocumentFragment("table:" + tableNumber + "!" + address, "", "TEXT_LAYER", List.of(), true));
                missing.add("单元格 table:" + tableNumber + "!" + address + " 在文档中没有对应物理单元格（表格行长度不一致），按空单元格处理");
                readCount++;
                lastAddress = address;
                return true;
            }
            if (cell.covered()) {
                if (!singleCell) {
                    missing.add("table:" + tableNumber + "!" + address + " 为合并单元格的覆盖位置（锚点 table:"
                            + tableNumber + "!" + cell.anchorAddress() + "），已跳过，未重复输出");
                    return true;
                }
                coveredNote = "table:" + tableNumber + "!" + address + " 为合并单元格的覆盖位置，返回锚点 table:"
                        + tableNumber + "!" + cell.anchorAddress() + " 的文字";
                missing.add(coveredNote);
            }
            String text = cell.text() == null ? "" : cell.text();
            int off = r == r1 && c == c1 ? target.offset() : 0;
            if (off > text.length()) {
                throw new SprigException("字符偏移 " + off + " 超出单元格 table:" + tableNumber + "!" + address
                        + " 的长度（" + text.length() + " 字符）");
            }
            List<String> cellNotes = coveredNote == null ? List.of() : List.of(coveredNote);
            if (text.isEmpty()) {
                fragments.add(new DocumentFragment("table:" + tableNumber + "!" + address, "", "TEXT_LAYER",
                        cellNotes, true));
                missing.add("单元格 table:" + tableNumber + "!" + address + " 为空");
                readCount++;
                lastAddress = address;
                return true;
            }
            if (off == text.length()) {
                return true;
            }
            String rest = text.substring(off);
            int remaining = maxChars - used;
            int chunkEnd = remaining <= 0 ? 0 : TextSlicing.safeEnd(rest, 0, Math.min(remaining, rest.length()));
            if (chunkEnd <= 0) {
                continuation = tableCursor(tableNumber, r, c, r2, c2, off);
                complete = false;
                stopped = true;
                return false;
            }
            String body = rest.substring(0, chunkEnd);
            boolean finished = chunkEnd == rest.length();
            fragments.add(new DocumentFragment(
                    "table:" + tableNumber + "!" + address + (off > 0 ? "@" + off : ""),
                    body, "TEXT_LAYER", cellNotes, finished));
            used += body.length();
            readCount++;
            lastAddress = address;
            if (!finished) {
                continuation = tableCursor(tableNumber, r, c, r2, c2, off + chunkEnd);
                complete = false;
                stopped = true;
                return false;
            }
            return true;
        }
    }

    /** 表格续读游标显式携带起止单元格与当前单元格内偏移：table:1!B2:C4@1800。 */
    private static String tableCursor(int table, int row, int col, int endRow, int endCol, int offset) {
        return "table:" + table + "!" + WordTableGrid.address(row, col) + ":" + WordTableGrid.address(endRow, endCol)
                + (offset > 0 ? "@" + offset : "");
    }

    private static int parsePositive(String raw, String label) {
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new SprigException(label + "无效: " + raw + "（应为 32 位整数范围内数字）", ex);
        }
        if (value <= 0) {
            throw new SprigException(label + "必须为正整数: " + raw);
        }
        return value;
    }

    private static int parseNonNegative(String raw, String label) {
        int value;
        try {
            value = Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new SprigException(label + "无效: " + raw + "（应为 32 位整数范围内数字）", ex);
        }
        if (value < 0) {
            throw new SprigException(label + "不能为负数: " + raw);
        }
        return value;
    }
}
