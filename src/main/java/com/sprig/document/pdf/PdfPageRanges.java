package com.sprig.document.pdf;

import com.sprig.application.SprigException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PDF 页码语法与范围展示。读取、检索与渲染使用 page:N / pages:N-M；页操作列表接受 N、N-M（也容忍 page(s): 前缀）。
 * 全部页码均为从 1 开始的物理页，印刷页标签只用于展示，不参与定位。
 */
final class PdfPageRanges {

    private static final Pattern LOCATION = Pattern.compile("(?i)^pages?\\s*:\\s*(\\d+)\\s*(?:-\\s*(\\d+))?$");
    private static final Pattern ITEM = Pattern.compile("(?i)^(?:pages?\\s*:\\s*)?(\\d+)\\s*(?:-\\s*(\\d+))?$");

    record PageRange(int first, int last) {
        int count() {
            return last - first + 1;
        }

        boolean single() {
            return first == last;
        }
    }

    private PdfPageRanges() {
    }

    static PageRange parseLocation(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty()) {
            throw new SprigException("缺少页码范围 location；请使用 page:N 或 pages:N-M（N、M 为从 1 开始的物理页码）");
        }
        Matcher matcher = LOCATION.matcher(value);
        if (!matcher.matches()) {
            throw new SprigException("无法识别的页码范围 \"" + value
                    + "\"；请使用 page:N 或 pages:N-M（N、M 为从 1 开始的物理页码）");
        }
        return build(matcher.group(1), matcher.group(2), value);
    }

    static void requireWithin(PageRange range, int pageCount) {
        if (range.first() < 1 || range.last() > pageCount) {
            throw new SprigException("请求页码超出文档范围：" + describe(range.first(), range.last())
                    + "（文档共 " + pageCount + " 页）");
        }
    }

    /**
     * 展开页操作列表（如 ["1","3-5"]）。语法、倒序、越界都在展开前拒绝，避免超大范围触发无界循环。
     */
    static List<Integer> parsePageList(List<String> specs, int pageCount) {
        if (specs == null || specs.isEmpty()) {
            throw new SprigException("需要提供 pages 列表，如 [\"1\",\"3-5\"]");
        }
        List<Integer> pages = new ArrayList<>();
        for (String spec : specs) {
            String value = spec == null ? "" : spec.strip();
            if (value.isEmpty()) {
                throw new SprigException("pages 中存在空页码项；每项应为 N 或 N-M");
            }
            Matcher matcher = ITEM.matcher(value);
            if (!matcher.matches()) {
                throw new SprigException("无法识别的页码项 \"" + value + "\"；应为 N 或 N-M（从 1 开始）");
            }
            PageRange range = build(matcher.group(1), matcher.group(2), value);
            if (range.last() > pageCount) {
                throw new SprigException("页码超出文档范围：" + describe(range.first(), range.last())
                        + "（文档共 " + pageCount + " 页）");
            }
            for (int page = range.first(); page <= range.last(); page++) {
                pages.add(page);
            }
        }
        return pages;
    }

    static List<Integer> duplicates(List<Integer> pages) {
        Set<Integer> seen = new LinkedHashSet<>();
        Set<Integer> repeated = new LinkedHashSet<>();
        for (Integer page : pages) {
            if (!seen.add(page)) {
                repeated.add(page);
            }
        }
        return List.copyOf(repeated);
    }

    static List<Integer> missing(List<Integer> pages, int pageCount) {
        Set<Integer> present = new LinkedHashSet<>(pages);
        List<Integer> missing = new ArrayList<>();
        for (int page = 1; page <= pageCount; page++) {
            if (!present.contains(page)) {
                missing.add(page);
            }
        }
        return missing;
    }

    static String format(int first, int last) {
        return first == last ? Integer.toString(first) : first + "-" + last;
    }

    static String describe(int first, int last) {
        return first == last ? "第 " + first + " 页" : "第 " + first + "-" + last + " 页";
    }

    /** 压缩连续递增页序：如 [3,1,2,4] → "3、1-2、4"。 */
    static String compact(List<Integer> pages) {
        StringBuilder builder = new StringBuilder();
        int index = 0;
        while (index < pages.size()) {
            int start = pages.get(index);
            int end = start;
            while (index + 1 < pages.size() && pages.get(index + 1) == end + 1) {
                end = pages.get(index + 1);
                index++;
            }
            if (builder.length() > 0) {
                builder.append('、');
            }
            builder.append(format(start, end));
            index++;
        }
        return builder.toString();
    }

    static String physicalSpan(PageRange range, int pageCount) {
        return "物理页 " + format(range.first(), range.last()) + " / 共 " + pageCount + " 页";
    }

    /** 读取 coverage：物理页范围 + 总数，有印刷页标签时同时给出首尾标签（缺失标签的页回退为物理页码）。 */
    static String coverage(PageRange range, int pageCount, List<String> labels) {
        String base = physicalSpan(range, pageCount);
        if (labels == null || labels.stream().allMatch(value -> value == null || value.isBlank())) {
            return base;
        }
        String firstLabel = labelAt(labels, range.first());
        if (range.single()) {
            return base + "；印刷页标签 " + firstLabel;
        }
        return base + "；印刷页标签 " + firstLabel + "-" + labelAt(labels, range.last());
    }

    private static String labelAt(List<String> labels, int physicalPage) {
        int index = physicalPage - 1;
        if (index >= 0 && index < labels.size()) {
            String label = labels.get(index);
            if (label != null && !label.isBlank()) {
                return label.strip();
            }
        }
        return Integer.toString(physicalPage);
    }

    private static PageRange build(String firstText, String lastText, String raw) {
        int first;
        int last;
        try {
            first = Integer.parseInt(firstText);
            last = lastText == null ? first : Integer.parseInt(lastText);
        } catch (NumberFormatException ex) {
            throw new SprigException("页码过大或无法解析: \"" + raw + "\"", ex);
        }
        if (first < 1 || last < 1) {
            throw new SprigException("页码必须从 1 开始: \"" + raw + "\"");
        }
        if (last < first) {
            throw new SprigException("页码范围起点不能大于终点: \"" + raw + "\"");
        }
        return new PageRange(first, last);
    }
}
