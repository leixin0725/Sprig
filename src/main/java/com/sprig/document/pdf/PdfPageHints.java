package com.sprig.document.pdf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** 同一类提示只占一个缺失项，避免大量逐页警告挤掉正文。 */
final class PdfPageHints {
    private final Map<String, List<Integer>> pages = new LinkedHashMap<>();

    void add(PdfText.PageText text) {
        if (text.garbled()) add("可能乱码", text.page());
        for (String hint : text.caution().split("、")) {
            if (!hint.isEmpty()) add(hint, text.page());
        }
    }

    private void add(String hint, int page) {
        pages.computeIfAbsent(hint, key -> new ArrayList<>()).add(page);
    }

    List<String> messages() {
        List<String> messages = new ArrayList<>();
        pages.forEach((hint, numbers) -> messages.add(hint + "（页 " + ranges(numbers) + "），需要时用 mode=visual 核对"));
        return messages;
    }

    private static String ranges(List<Integer> pages) {
        StringJoiner result = new StringJoiner(",");
        for (int i = 0; i < pages.size(); i++) {
            int start = pages.get(i);
            while (i + 1 < pages.size() && pages.get(i + 1) == pages.get(i) + 1) i++;
            int end = pages.get(i);
            result.add(start == end ? String.valueOf(start) : start + "-" + end);
        }
        return result.toString();
    }
}
