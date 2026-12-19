package com.sprig.document.ooxml.sheet;

import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadResult;

import java.util.ArrayList;
import java.util.List;

/**
 * 表格范围读取的公共装配器：把“按行供给单元格”的流式扫描结果切成完整行/完整单元格片段，
 * 受 maxChars 总正文预算约束；放不下时把下一行或下一单元格（含字符偏移）写入 continuation。
 * XLSX 流式解析与旧版 XLS 的行迭代都通过 {@link RowSupplier} 接入，输出协议因此保持一致。
 */
public final class RangeReadAssembler {

    /** 续读时若剩余预算不足该值，宁可结束本批并从下一单元格继续，也不输出无意义的极短碎片。 */
    static final int MIN_PARTIAL_CHARS = 24;
    private static final String EMPTY_BODY = "（该范围内没有非空单元格）";

    private RangeReadAssembler() {
    }

    @FunctionalInterface
    public interface RowHandler {
        /** 回调一行内的全部非空单元格（按列升序）；返回 false 表示停止扫描。 */
        boolean onRow(int rowIndex, List<CellView> cells);
    }

    @FunctionalInterface
    public interface RowSupplier {
        /** 扫描 [fromRow, toRow] × [fromCol, toCol] 内的非空单元格，按行回调；返回扫描到的公式统计。 */
        ScanSummary scan(int fromRow, int toRow, int fromCol, int toCol, RowHandler handler);
    }

    public record ScanSummary(int formulas, int formulasWithoutCache) {
        public static final ScanSummary EMPTY = new ScanSummary(0, 0);
    }

    /**
     * @param sheetName      实际工作表名
     * @param range          本次请求范围（0 基闭区间）
     * @param merges         已知合并区；空表示无合并区或大表未扫描（由 extraMissing 说明）
     * @param mergeSummary   覆盖说明中追加的合并区摘要，可为 null
     * @param usedRangeText  工作表使用范围说明，例如“工作表使用范围 A1:D2000”
     * @param extraMissing   调用方补充的缺失/限制说明
     */
    public record Spec(
            DocumentFormat format,
            String title,
            String sheetName,
            CellRefs.Range range,
            List<CellRefs.Range> merges,
            int maxChars,
            String extraction,
            String usedRangeText,
            String mergeSummary,
            List<String> extraMissing
    ) {
        public Spec {
            merges = merges == null ? List.of() : List.copyOf(merges);
            extraMissing = extraMissing == null ? List.of() : List.copyOf(extraMissing);
            extraction = extraction == null ? CellText.EXTRACTION : extraction;
            usedRangeText = usedRangeText == null ? "" : usedRangeText;
        }
    }

    public static DocumentReadResult assemble(Spec spec, SheetCursor.ReadState start, RowSupplier supplier) {
        Builder builder = new Builder(spec, start);
        ScanSummary summary = supplier.scan(builder.firstRow, spec.range().r2(), spec.range().c1(), spec.range().c2(),
                builder::onRow);
        return builder.finish(summary == null ? ScanSummary.EMPTY : summary);
    }

    private static final class Builder {

        private final Spec spec;
        private final CellRefs.Range range;
        private final int rangeR2;
        private final int rangeC1;
        private final int rangeC2;
        private final int firstRow;
        private final int startCol;
        private final int startOffset;
        private final boolean continued;
        private final List<DocumentFragment> fragments = new ArrayList<>();
        private int remaining;
        private int touchedFirst = -1;
        private int touchedLast = -1;
        private SheetCursor.ReadState next;
        private boolean stopped;

        private Builder(Spec spec, SheetCursor.ReadState start) {
            this.spec = spec;
            this.range = spec.range();
            this.rangeR2 = range.r2();
            this.rangeC1 = range.c1();
            this.rangeC2 = range.c2();
            this.remaining = Math.max(1, spec.maxChars());
            this.continued = start != null;
            this.firstRow = start == null ? range.r1() : Math.max(range.r1(), start.nextRow());
            this.startCol = start == null ? -1 : start.nextCol();
            this.startOffset = start == null ? 0 : Math.max(0, start.charOffset());
        }

        private boolean onRow(int rowIndex, List<CellView> cells) {
            if (stopped || rowIndex < firstRow || rowIndex > rangeR2) {
                return !stopped;
            }
            List<CellView> selected = new ArrayList<>();
            for (CellView cell : cells) {
                if (cell.col() < rangeC1 || cell.col() > rangeC2) {
                    continue;
                }
                if (rowIndex == firstRow && startCol >= 0 && cell.col() < startCol) {
                    continue;
                }
                selected.add(cell);
            }
            if (selected.isEmpty()) {
                return true;
            }
            return render(rowIndex, selected);
        }

        private boolean render(int rowIndex, List<CellView> selected) {
            List<String> texts = new ArrayList<>();
            List<Integer> cols = new ArrayList<>();
            List<Integer> offsets = new ArrayList<>();
            List<Integer> fullLengths = new ArrayList<>();
            for (CellView cell : selected) {
                CellRefs.Range merged = mergeContaining(cell);
                String rendered = CellText.render(cell, merged == null ? null : merged.ref(),
                        merged != null && merged.r1() == cell.row() && merged.c1() == cell.col());
                int offset = rowIndex == firstRow && cell.col() == startCol ? Math.min(startOffset, rendered.length()) : 0;
                if (offset >= rendered.length()) {
                    continue; // 上一次已把该单元格正文读完，直接从后续单元格或下一行继续
                }
                String tail = offset > 0 ? rendered.substring(offset) : rendered;
                texts.add(tail);
                cols.add(cell.col());
                offsets.add(offset);
                fullLengths.add(offset + tail.length());
            }
            if (texts.isEmpty()) {
                return true;
            }
            long fullLength = 3L * (texts.size() - 1);
            for (String text : texts) {
                fullLength += text.length();
            }
            if (fullLength <= remaining) {
                emit(rowIndex, cols.get(0), cols.get(cols.size() - 1), String.join(" | ", texts), true);
                remaining -= (int) fullLength;
                return true;
            }
            return emitPartial(rowIndex, texts, cols, offsets, fullLengths);
        }

        private boolean emitPartial(int row, List<String> texts, List<Integer> cols,
                                    List<Integer> offsets, List<Integer> fullLengths) {
            StringBuilder line = new StringBuilder();
            int lineFirstCol = -1;
            int lineLastCol = -1;
            for (int i = 0; i < texts.size(); i++) {
                String text = texts.get(i);
                int sep = line.isEmpty() ? 0 : 3;
                if (sep + text.length() <= remaining) {
                    if (sep > 0) {
                        line.append(" | ");
                    }
                    line.append(text);
                    remaining -= sep + text.length();
                    if (lineFirstCol < 0) {
                        lineFirstCol = cols.get(i);
                    }
                    lineLastCol = cols.get(i);
                    continue;
                }
                int available = remaining - sep;
                SheetCursor.ReadState atCell = new SheetCursor.ReadState(spec.sheetName(), range, row, cols.get(i),
                        offsets.get(i));
                if (available < MIN_PARTIAL_CHARS) {
                    if (!line.isEmpty()) {
                        emit(row, lineFirstCol, lineLastCol, line.toString(), true);
                    }
                    next = atCell;
                    stopped = true;
                    return false;
                }
                int take = TextSlicing.safeEnd(text, 0, Math.min(available, text.length()));
                if (take <= 0) {
                    if (!line.isEmpty()) {
                        emit(row, lineFirstCol, lineLastCol, line.toString(), true);
                    }
                    next = atCell;
                    stopped = true;
                    return false;
                }
                if (sep > 0) {
                    line.append(" | ");
                }
                line.append(text, 0, take);
                remaining -= sep + take;
                if (lineFirstCol < 0) {
                    lineFirstCol = cols.get(i);
                }
                lineLastCol = cols.get(i);
                boolean cutInsideCell = offsets.get(i) + take < fullLengths.get(i);
                emit(row, lineFirstCol, lineLastCol, line.toString(), !cutInsideCell);
                next = new SheetCursor.ReadState(spec.sheetName(), range, row, cols.get(i), offsets.get(i) + take);
                stopped = true;
                return false;
            }
            // 理论上不会到达：完整行放得下时已在 render 中整行输出；这里兜底避免丢内容。
            if (!line.isEmpty()) {
                emit(row, lineFirstCol, lineLastCol, line.toString(), true);
            }
            return true;
        }

        private void emit(int row, int firstCol, int lastCol, String body, boolean fragmentComplete) {
            String ref = firstCol == lastCol
                    ? CellRefs.cellRef(row, firstCol)
                    : CellRefs.cellRef(row, firstCol) + ":" + CellRefs.cellRef(row, lastCol);
            String location = "sheet:" + spec.sheetName() + "!" + ref;
            fragments.add(new DocumentFragment(location, body, spec.extraction(), List.of(), fragmentComplete));
            if (touchedFirst < 0) {
                touchedFirst = row;
            }
            touchedLast = row;
        }

        private CellRefs.Range mergeContaining(CellView cell) {
            for (CellRefs.Range merged : spec.merges()) {
                if (merged.contains(cell.row(), cell.col())) {
                    return merged;
                }
            }
            return null;
        }

        private DocumentReadResult finish(ScanSummary summary) {
            boolean complete = next == null;
            List<DocumentFragment> out = new ArrayList<>(fragments);
            if (out.isEmpty() && complete) {
                String location = "sheet:" + spec.sheetName() + "!" + range.ref();
                out.add(new DocumentFragment(location, EMPTY_BODY, spec.extraction(), List.of(), true));
            }
            List<String> missing = new ArrayList<>(spec.extraMissing());
            if (summary.formulas() > 0) {
                missing.add("公式单元格显示的是上次保存的缓存结果，可能失效；未重新计算公式");
            }
            if (summary.formulasWithoutCache() > 0) {
                missing.add("有 " + summary.formulasWithoutCache() + " 个公式单元格没有缓存结果，已显示为（无缓存）");
            }
            String coverage = coverage(complete);
            return new DocumentReadResult(spec.format(), "", spec.title(), coverage, complete,
                    complete ? null : SheetCursor.encodeRead(next), out, missing);
        }

        private String coverage(boolean complete) {
            StringBuilder cov = new StringBuilder();
            cov.append(continued ? "已续读 " : "已读取 ").append(spec.sheetName()).append("!").append(range.ref()).append(" ");
            if (touchedFirst < 0) {
                cov.append(complete ? "（范围内没有非空单元格可返回；本次请求范围已读完；" : "（本次未产出正文；")
                        .append(spec.usedRangeText()).append("）");
            } else {
                cov.append("第 ").append(touchedFirst + 1).append("–").append(touchedLast + 1).append(" 行（")
                        .append(complete ? "本次请求范围已读完" : "本次请求范围未读完，从 continuation 继续")
                        .append("；").append(spec.usedRangeText()).append("）");
            }
            if (spec.mergeSummary() != null && !spec.mergeSummary().isBlank()) {
                cov.append("；").append(spec.mergeSummary());
            }
            if (next != null && next.charOffset() > 0) {
                cov.append("；从 ").append(CellRefs.cellRef(next.nextRow(), next.nextCol()))
                        .append(" 第 ").append(next.charOffset() + 1).append(" 字符处续读");
            }
            return cov.toString();
        }
    }
}
