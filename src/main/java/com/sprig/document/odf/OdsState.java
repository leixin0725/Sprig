package com.sprig.document.odf;

import com.sprig.application.SprigException;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 写入前后快照：工作表名/数量、全部有内容单元格的显示值与公式、合并区签名、媒体摘要。 */
final class OdsState {

    static final int MAX_MERGE_ENTRIES = 5000;
    static final char CELL_SEPARATOR = '\u0001';

    private OdsState() {
    }

    record BookState(List<String> names, Map<String, String> cells, Map<String, List<String>> merges,
                     Map<String, Integer> contentCounts, Map<String, Integer> formulaCounts,
                     OdfContainer.MediaDigest media) {
        static BookState of(OdsBook book, Path file) {
            List<String> names = new ArrayList<>();
            Map<String, String> cells = new LinkedHashMap<>();
            Map<String, List<String>> merges = new LinkedHashMap<>();
            Map<String, Integer> contentCounts = new LinkedHashMap<>();
            Map<String, Integer> formulaCounts = new LinkedHashMap<>();
            for (OdsSheet sheet : book.sheets()) {
                names.add(sheet.name());
                OdsSheet.Layout layout = sheet.layout();
                contentCounts.put(sheet.name(), layout.contentCells());
                formulaCounts.put(sheet.name(), layout.formulaCount());
                int rows = Math.max(1, layout.usedRows());
                int cols = Math.max(1, layout.usedCols());
                if (!layout.empty()) {
                    for (OdsSheet.RowContent row : sheet.contentRows(1, 1, rows, cols)) {
                        for (OdsSheet.ContentCell cell : row.cells()) {
                            String key = sheet.name() + "!" + cell.label();
                            cells.put(key, cell.display() + CELL_SEPARATOR + (cell.formula() == null ? "" : cell.formula()));
                        }
                    }
                }
                merges.put(sheet.name(), sheet.mergeRegions(rows, cols, MAX_MERGE_ENTRIES));
            }
            return new BookState(names, cells, merges, contentCounts, formulaCounts,
                    OdfContainer.mediaDigest(file));
        }

        int totalFormulas() {
            int total = 0;
            for (int value : formulaCounts.values()) {
                total += value;
            }
            return total;
        }
    }

    static Map<String, String> without(BookState state, String excludedKey) {
        Map<String, String> copy = new LinkedHashMap<>(state.cells());
        if (excludedKey != null) {
            copy.remove(excludedKey);
        }
        return copy;
    }

    static String cellValue(OdsCellSpec spec) {
        return spec.display() + CELL_SEPARATOR + (spec.formula() == null ? "" : spec.formula());
    }

    /** 核对工作表名称/数量、合并区域与媒体/嵌入对象条目完全一致。 */
    static void requireSameStructure(BookState before, BookState after, String action) {
        if (!before.names().equals(after.names())) {
            throw new SprigException(action + "后校验失败：工作表名称或数量发生变化（期望 " + before.names()
                    + "，实际 " + after.names() + "）");
        }
        if (!before.merges().equals(after.merges())) {
            throw new SprigException(action + "后校验失败：合并区域发生变化");
        }
        if (!before.media().digest().equals(after.media().digest()) || before.media().count() != after.media().count()) {
            throw new SprigException(action + "后校验失败：ZIP 媒体/嵌入对象条目发生变化（原 " + before.media().count()
                    + " 个，现 " + after.media().count() + " 个）");
        }
    }

    static void requireSameOtherCells(BookState before, BookState after, String excludedKey, String action) {
        Map<String, String> left = without(before, excludedKey);
        Map<String, String> right = without(after, excludedKey);
        if (left.size() != right.size()) {
            throw new SprigException(action + "后校验失败：非目标单元格数量发生变化（原 " + left.size() + "，现 " + right.size() + "）");
        }
        for (Map.Entry<String, String> entry : left.entrySet()) {
            if (!Objects.equals(entry.getValue(), right.get(entry.getKey()))) {
                throw new SprigException(action + "后校验失败：非目标单元格 " + entry.getKey() + " 的显示值或公式发生变化");
            }
        }
    }
}
