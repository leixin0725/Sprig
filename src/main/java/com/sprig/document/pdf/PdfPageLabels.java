package com.sprig.document.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * PDF 印刷页标签读取。标签解析失败不影响物理页读取，只记录原因供 missing 提示。
 * PDFBox 3.0.8 的 PDPage.getLabels() 不存在，这里使用 catalog 的 /PageLabels。
 */
final class PdfPageLabels {

    private static final int FULL_LIST_LIMIT = 12;

    record Labels(List<String> values, String error) {
        Labels {
            values = values == null ? List.of() : List.copyOf(values);
        }

        boolean present() {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    return true;
                }
            }
            return false;
        }

        String at(int physicalPage) {
            int index = physicalPage - 1;
            if (index < 0 || index >= values.size()) {
                return "";
            }
            String value = values.get(index);
            return value == null ? "" : value.strip();
        }
    }

    private PdfPageLabels() {
    }

    static Labels read(PDDocument document, int pageCount) {
        try {
            PDPageLabels raw = document.getDocumentCatalog().getPageLabels();
            if (raw == null) {
                return new Labels(List.of(), null);
            }
            String[] labels = raw.getLabelsByPageIndices();
            List<String> values = new ArrayList<>(pageCount);
            for (int page = 0; page < pageCount; page++) {
                String label = labels != null && page < labels.length ? labels[page] : "";
                values.add(label == null ? "" : label.strip());
            }
            return new Labels(values, null);
        } catch (IOException | RuntimeException ex) {
            return new Labels(List.of(), PdfFiles.friendly(ex));
        }
    }

    /** 概览里的标签摘要：小文档全列，大文档只列首尾并注明有标签页数。 */
    static String summary(Labels labels, int pageCount) {
        if (labels.error() != null) {
            return "解析失败（" + labels.error() + "）";
        }
        List<String> present = new ArrayList<>();
        for (String value : labels.values()) {
            if (value != null && !value.isBlank()) {
                present.add(value.strip());
            }
        }
        if (present.isEmpty()) {
            return "无（按物理页码读取）";
        }
        if (pageCount <= FULL_LIST_LIMIT && present.size() == pageCount) {
            return String.join("、", present);
        }
        List<String> shown = new ArrayList<>();
        int head = Math.min(5, present.size());
        shown.addAll(present.subList(0, head));
        if (present.size() > 7) {
            shown.add("…");
        }
        if (present.size() > 5) {
            shown.addAll(present.subList(present.size() - 2, present.size()));
        }
        return String.join("、", shown) + "（共 " + present.size() + " 页有印刷标签）";
    }

    static String firstLabel(Labels labels) {
        for (String value : labels.values()) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return "";
    }
}
