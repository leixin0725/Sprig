package com.sprig.document.odf;

import com.sprig.domain.document.DocumentFragment;

import java.util.ArrayList;
import java.util.List;

/**
 * 有界分页：概览按行切分，表格按完整行/单元格切分；超长单格按字符切分并记录 value 内偏移。
 * 所有返回正文长度都不超过 maxChars；续读位置由适配器负责编码为不透明游标。
 */
final class OdfPaging {

    private OdfPaging() {
    }

    record LinePage(String body, int nextLine, int nextOffset, boolean complete) {
    }

    static LinePage pageLines(List<String> lines, int fromLine, int fromOffset, int maxChars) {
        if (fromLine < 0 || fromLine > lines.size() || fromOffset < 0) {
            throw new IllegalArgumentException("行游标非法");
        }
        if (fromLine == lines.size()) {
            return new LinePage("", lines.size(), 0, true);
        }
        StringBuilder body = new StringBuilder();
        for (int i = fromLine; i < lines.size(); i++) {
            String line = lines.get(i);
            int start = i == fromLine ? Math.min(fromOffset, line.length()) : 0;
            int separator = body.length() == 0 ? 0 : 1;
            int available = maxChars - body.length() - separator;
            String remaining = line.substring(start);
            if (remaining.length() <= available) {
                if (separator > 0) {
                    body.append('\n');
                }
                body.append(remaining);
                continue;
            }
            if (available <= 0) {
                return new LinePage(body.toString(), i, start, false);
            }
            if (separator > 0) {
                body.append('\n');
            }
            body.append(remaining, 0, available);
            return new LinePage(body.toString(), i, start + available, false);
        }
        return new LinePage(body.toString(), lines.size(), 0, true);
    }

    /** 一个待输出的表格内容单元格；label 为 A1 坐标，value 为显示值（ODS 公式格含公式/缓存说明）。 */
    record CellUnit(int row, int col, String label, String value) {
    }

    record RowUnits(int row, List<CellUnit> cells) {
    }

    record TablePage(
            List<DocumentFragment> fragments,
            boolean complete,
            int nextRow,
            int nextCol,
            int nextOffset,
            int firstRow,
            int firstCol,
            int lastRow,
            int lastCol,
            int unitsEmitted
    ) {
    }

    static List<CellUnit> flatten(List<RowUnits> rows) {
        List<CellUnit> units = new ArrayList<>();
        for (RowUnits row : rows) {
            units.addAll(row.cells());
        }
        return units;
    }

    /** 分页过程中的可变状态：当前行缓冲、累计字符数、首末坐标与已输出片段数。 */
    private static final class PageState {
        final List<DocumentFragment> fragments = new ArrayList<>();
        final StringBuilder line = new StringBuilder();
        int lineRow = -1;
        int lineStartCol = -1;
        int lineEndCol = -1;
        int used;
        int firstRow;
        int firstCol;
        int lastRow;
        int lastCol;
        int emitted;
    }

    /** 长单元格切片结果：stop=true 时调用方以 nextOffset 立即返回续读游标；stop=false 表示该格已写完。 */
    private record SliceResult(boolean stop, int nextOffset) {
    }

    /**
     * 从 fromRow/fromCol（单元格 value 内 fromOffset 字符处）开始分页。
     * 行内多个单元格以 " | " 连接为一行一个片段；超长单格若一行放不下则单独切片并记录续读偏移。
     */
    static TablePage pageTable(List<CellUnit> units, int fromRow, int fromCol, int fromOffset,
                               int maxChars, String locPrefix) {
        int start = -1;
        for (int i = 0; i < units.size(); i++) {
            CellUnit unit = units.get(i);
            if (unit.row() > fromRow || (unit.row() == fromRow && unit.col() >= fromCol)) {
                start = i;
                break;
            }
        }
        if (start < 0) {
            return new TablePage(List.of(), true, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        int offset = 0;
        CellUnit firstUnit = units.get(start);
        if (firstUnit.row() == fromRow && firstUnit.col() == fromCol) {
            offset = Math.min(fromOffset, firstUnit.value().length());
        }
        PageState st = new PageState();
        for (int i = start; i < units.size(); i++) {
            CellUnit unit = units.get(i);
            String value = unit.value() == null ? "" : unit.value();
            String label = unit.label() + "=";
            if (st.lineRow != -1 && unit.row() != st.lineRow) {
                flushCurrentLine(st, locPrefix);
            }
            boolean newLine = st.lineRow == -1;
            int separator = newLine ? 0 : 3;
            int remainingValue = value.length() - offset;
            int needed = separator + label.length() + remainingValue;
            if (st.used + st.line.length() + needed > maxChars) {
                if (!newLine) {
                    flushCurrentLine(st, locPrefix);
                    return new TablePage(st.fragments, false, unit.row(), unit.col(), offset, st.firstRow, st.firstCol,
                            st.lastRow, st.lastCol, st.emitted);
                }
                if (offset == 0 && label.length() + remainingValue <= maxChars) {
                    // 完整单元格/整行在空页可容纳时优先整格返回，避免把短内容切到下一页产生碎片。
                    if (st.used == 0) {
                        throw new IllegalStateException("maxChars 过小，无法容纳单元格标签");
                    }
                    return new TablePage(st.fragments, false, unit.row(), unit.col(), 0, st.firstRow, st.firstCol,
                            st.lastRow, st.lastCol, st.emitted);
                }
                SliceResult slice = sliceLongCell(st, unit, value, label, offset, maxChars, locPrefix);
                if (slice.stop()) {
                    return new TablePage(st.fragments, false, unit.row(), unit.col(), slice.nextOffset(),
                            st.firstRow, st.firstCol, st.lastRow, st.lastCol, st.emitted);
                }
                offset = 0;
                continue;
            }
            if (newLine) {
                st.lineRow = unit.row();
                st.lineStartCol = unit.col();
            } else {
                st.line.append(" | ");
            }
            // 从长单元格 value 内部续读且剩余内容能放入本页时，不再重复 "A1=" 标签。
            st.line.append(offset > 0 ? "" : label).append(value, offset, value.length());
            st.lineEndCol = unit.col();
            offset = 0;
        }
        if (st.lineRow != -1) {
            flushCurrentLine(st, locPrefix);
        }
        return new TablePage(st.fragments, true, 0, 0, 0, st.firstRow, st.firstCol, st.lastRow, st.lastCol, st.emitted);
    }

    /** 输出当前行片段并累计计数，随后重置行缓冲。 */
    private static void flushCurrentLine(PageState st, String locPrefix) {
        flushLine(st.fragments, st.line, st.lineRow, st.lineStartCol, st.lineEndCol, locPrefix);
        st.used += st.line.length();
        if (st.firstRow == 0) {
            st.firstRow = st.lineRow;
            st.firstCol = st.lineStartCol;
        }
        st.lastRow = st.lineRow;
        st.lastCol = st.lineEndCol;
        st.emitted++;
        st.line.setLength(0);
        st.lineRow = -1;
        st.lineStartCol = -1;
        st.lineEndCol = -1;
    }

    /**
     * 从 value 的 offset 处切片输出长单元格：仅首片（offset=0）带 "A1=" 标签，续片直接输出剩余文本；
     * 剩余内容写完则 stop=false 继续尝试同一行/下一页的后续单元格，否则返回新的续读偏移。
     */
    private static SliceResult sliceLongCell(PageState st, CellUnit unit, String value, String label,
                                             int offset, int maxChars, String locPrefix) {
        int available = maxChars - st.used;
        int prefixLength = offset > 0 ? 0 : label.length();
        if (available <= prefixLength) {
            if (st.used == 0) {
                throw new IllegalStateException("maxChars 过小，无法容纳单元格标签");
            }
            return new SliceResult(true, offset);
        }
        int remainingValue = value.length() - offset;
        int take = Math.min(available - prefixLength, remainingValue);
        String part = (offset > 0 ? "" : label) + value.substring(offset, offset + take);
        boolean valueDone = offset + take >= value.length();
        String location = locPrefix + OdfDom.coord(unit.row(), unit.col()) + (offset > 0 ? "@" + offset : "");
        st.fragments.add(new DocumentFragment(location, part, "TEXT_LAYER", List.of(), valueDone));
        st.used += part.length();
        if (st.firstRow == 0) {
            st.firstRow = unit.row();
            st.firstCol = unit.col();
        }
        st.lastRow = unit.row();
        st.lastCol = unit.col();
        st.emitted++;
        return valueDone ? new SliceResult(false, 0) : new SliceResult(true, offset + take);
    }

    private static void flushLine(List<DocumentFragment> fragments, StringBuilder line, int row,
                                  int startCol, int endCol, String locPrefix) {
        if (line.length() == 0) {
            return;
        }
        String location = locPrefix + OdfDom.coord(row, startCol)
                + (endCol > startCol ? ":" + OdfDom.coord(row, endCol) : "");
        fragments.add(new DocumentFragment(location, line.toString(), "TEXT_LAYER", List.of(), true));
    }
}
