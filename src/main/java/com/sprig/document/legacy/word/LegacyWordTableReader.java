package com.sprig.document.legacy.word;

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
 * 旧版 DOC 基础表格读取：table:T / table:T!A1:C4，按 HWPF 物理单元格顺序输出；合并表格只按物理单元格尽力读取并在 missing 说明。
 */
final class LegacyWordTableReader {

    private static final Pattern TABLE_LOCATION = Pattern.compile("^table:(\\d+)(?:!(.*))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern A1_REFERENCE = Pattern.compile("^([A-Za-z]{1,4})(\\d+)$");
    private static final Pattern RC_REFERENCE = Pattern.compile("^[Rr](\\d+)[Cc](\\d+)$");

    private LegacyWordTableReader() {
    }

    record TableTarget(int table, boolean whole, int row1, int col1, int row2, int col2,
                       int offset, String refText) {
    }

    static DocumentReadResult read(LegacyWordContent content, String location, int maxChars) {
        TableTarget target = parseTableTarget(location);
        int tableNumber = target.table();
        LegacyWordContent.TableData table = content.table(tableNumber);
        if (table == null) {
            throw new SprigException("表格 " + tableNumber + " 不存在（HWPF 共识别 " + content.tables().size() + " 个表格）");
        }
        String prefix = "table:" + tableNumber + (target.whole() ? "" : "!" + target.refText());
        int rows = table.rowCount();
        int cols = table.colCount();
        if (rows == 0 || cols == 0) {
            return new DocumentReadResult(DocumentFormat.DOC, "", content.title(),
                    prefix + "（空表格，无单元格）", true, null, List.of(),
                    List.of("表格 " + tableNumber + " 为空表格（0 行或 0 列，无单元格可读）"));
        }
        int r1 = target.whole() ? 1 : target.row1();
        int c1 = target.whole() ? 1 : target.col1();
        int r2 = target.whole() ? rows : target.row2();
        int c2 = target.whole() ? cols : target.col2();
        if (!target.whole() && (r2 > rows || c2 > cols)) {
            throw new SprigException("单元格区域 " + target.refText() + " 超出表格 " + tableNumber
                    + " 的范围（" + rows + " 行 × " + cols + " 列，按 HWPF 物理单元格顺序）");
        }
        return new TableRead(content, target, table, prefix, r1, c1, r2, c2, maxChars).execute();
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
                ? LegacyWordCells.address(start[0], start[1])
                : LegacyWordCells.address(start[0], start[1]) + ":" + LegacyWordCells.address(end[0], end[1]);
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
            int col = LegacyWordCells.columnIndex(a1.group(1), location);
            return new int[]{row, col};
        }
        throw new SprigException("无法解析单元格引用 '" + raw + "'（" + location + "）；示例 A1、B2、A1:C4 或 R1C2");
    }

    private static final class TableRead {
        private final LegacyWordContent content;
        private final TableTarget target;
        private final LegacyWordContent.TableData table;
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

        TableRead(LegacyWordContent content, TableTarget target, LegacyWordContent.TableData table, String prefix,
                  int r1, int c1, int r2, int c2, int maxChars) {
            this.content = content;
            this.target = target;
            this.table = table;
            this.prefix = prefix;
            this.tableNumber = target.table();
            this.r1 = r1;
            this.c1 = c1;
            this.r2 = r2;
            this.c2 = c2;
            this.maxChars = maxChars;
            missing.addAll(table.notes());
            if (table.merged()) {
                missing.add("表格 " + tableNumber + " 含合并单元格：按 HWPF 物理单元格顺序输出，未做逻辑合并还原；合并区域可能为空或重复");
            }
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
                coverage = prefix + "（本次读取 " + readCount + " 个物理单元格，已读完）";
            } else {
                coverage = prefix + "（本次已读至 " + lastAddress + "，未读完，请用 continuation 继续）";
            }
            return new DocumentReadResult(DocumentFormat.DOC, "", content.title(), coverage, complete, continuation,
                    List.copyOf(fragments), List.copyOf(missing));
        }

        /** @return false 表示预算耗尽需要停止整表读取 */
        private boolean readCell(int r, int c) {
            String address = LegacyWordCells.address(r, c);
            String text = table.text(r, c);
            if (text == null) {
                text = "";
            }
            int off = r == r1 && c == c1 ? target.offset() : 0;
            if (off > text.length()) {
                throw new SprigException("字符偏移 " + off + " 超出单元格 table:" + tableNumber + "!" + address
                        + " 的长度（" + text.length() + " 字符）");
            }
            if (text.isEmpty()) {
                fragments.add(new DocumentFragment("table:" + tableNumber + "!" + address, "", "TEXT_LAYER",
                        List.of(), true));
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
            fragments.add(new DocumentFragment("table:" + tableNumber + "!" + address + (off > 0 ? "@" + off : ""),
                    body, "TEXT_LAYER", List.of(), finished));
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

    private static String tableCursor(int table, int row, int col, int endRow, int endCol, int offset) {
        return "table:" + table + "!" + LegacyWordCells.address(row, col) + ":"
                + LegacyWordCells.address(endRow, endCol) + (offset > 0 ? "@" + offset : "");
    }

    private static int parsePositive(String raw, String label) {
        int value = parseInt(raw, label);
        if (value <= 0) {
            throw new SprigException(label + "必须为正整数: " + raw);
        }
        return value;
    }

    private static int parseNonNegative(String raw, String label) {
        int value = parseInt(raw, label);
        if (value < 0) {
            throw new SprigException(label + "不能为负数: " + raw);
        }
        return value;
    }

    private static int parseInt(String raw, String label) {
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ex) {
            throw new SprigException(label + "无效: " + raw + "（应为 32 位整数范围内数字）", ex);
        }
    }
}
