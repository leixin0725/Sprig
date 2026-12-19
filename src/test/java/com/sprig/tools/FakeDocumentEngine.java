package com.sprig.tools;

import com.sprig.application.DocumentEngine;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchHit;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 测试用假文档引擎：不依赖真实适配器，把工作区里的“文档”当作 UTF-8 文本（以换页符 \f 分页），
 * 实现概览/范围/续读、定向检索、受限变更与视觉渲染，并记录调用次数与参数以验证协议与预算。
 */
public final class FakeDocumentEngine implements DocumentEngine {

    private static final Pattern VISUAL_RANGE = Pattern.compile("(?i)(page|slide|image):(\\d+)\\s*-\\s*(\\d+)");
    private static final Pattern VISUAL_SINGLE = Pattern.compile("(?i)(page|slide|image):(\\d+)");
    private static final byte[] FAKE_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    public final List<DocumentReadRequest> readRequests = new ArrayList<>();
    public final List<DocumentSearchRequest> searchRequests = new ArrayList<>();
    public final List<DocumentMutationRequest> mutateRequests = new ArrayList<>();
    public final List<DocumentVisualRequest> visualRequests = new ArrayList<>();
    public final List<String> visualBrokerFailures = new ArrayList<>();

    /** 每次 mutate 草稿返回的 warnings；空时使用默认空列表。 */
    public List<String> mutateWarnings = new ArrayList<>();
    /** 非空时替代默认的两条不变量核对。 */
    public List<String> mutateInvariants = new ArrayList<>();
    /** 每次 read 返回的缺失项。 */
    public List<String> readMissing = new ArrayList<>();
    /** 每次 search 返回的缺失项。 */
    public List<String> searchMissing = new ArrayList<>();
    /** 视觉渲染模式：ok（默认）/ empty（无可渲染图片）/ error（抛错）。 */
    public String visualMode = "ok";
    /** 为 true 时 read 忽略 maxChars（模拟不守预算、一次性返回全部正文的适配器）。 */
    public boolean readIgnoresBudget = false;

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        try {
            String content = readContent(file);
            List<String> pages = pages(content);
            String excerpt = content.length() > 80 ? content.substring(0, 80) : content;
            String defaultLocation = format.image() ? "image:1" : "page:1";
            return new DocumentInspection(format, file.getFileName().toString(), Files.size(file), pages.size(),
                    false, true, defaultLocation, excerpt.replace('\n', ' '), List.of(), List.of());
        } catch (IOException ex) {
            throw new IllegalArgumentException("模拟检查失败: " + file.getFileName());
        }
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        readRequests.add(request);
        String content = readContent(file);
        List<String> pages = pages(content);
        int total = pages.size();
        int budget = readIgnoresBudget ? Integer.MAX_VALUE : Math.max(1, request.maxChars());
        int startPage;
        int endPageExclusive;
        int startOffset = 0;
        if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
            startPage = 0;
            endPageExclusive = total;
        } else if (request.mode() == DocumentReadRequest.Mode.RANGE) {
            int[] range = parsePageRange(request.location(), total);
            startPage = range[0] - 1;
            endPageExclusive = range[1];
        } else {
            int[] cursor = parseReadCursor(request.cursor(), total);
            startPage = cursor[0];
            startOffset = cursor[1];
            endPageExclusive = total;
        }

        List<DocumentFragment> fragments = new ArrayList<>();
        int remainingBudget = budget;
        int page = startPage;
        int offset = startOffset;
        String nextCursor = null;
        int lastIncludedPage = -1;
        while (page < endPageExclusive) {
            String body = pages.get(page);
            if (offset > body.length()) {
                throw new IllegalArgumentException("读取游标超出页面正文范围: " + request.cursor());
            }
            String rest = body.substring(offset);
            if (rest.isEmpty()) {
                page++;
                offset = 0;
                continue;
            }
            if (remainingBudget <= 0) {
                nextCursor = cursorFor(page, offset);
                break;
            }
            int take = Math.min(remainingBudget, rest.length());
            if (take < rest.length() && take > 0 && Character.isHighSurrogate(rest.charAt(take - 1))) {
                take--;
            }
            if (take <= 0) {
                nextCursor = cursorFor(page, offset);
                break;
            }
            String part = rest.substring(0, take);
            fragments.add(new DocumentFragment("page:" + (page + 1), part, "TEXT_LAYER", List.of(),
                    take == rest.length()));
            remainingBudget -= take;
            lastIncludedPage = page;
            if (take < rest.length()) {
                nextCursor = cursorFor(page, offset + take);
                page = endPageExclusive;
                break;
            }
            page++;
            offset = 0;
        }
        boolean complete = nextCursor == null;
        String coverage;
        if (fragments.isEmpty()) {
            coverage = "无正文片段（文档共 " + total + " 页）";
        } else if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
            coverage = "page:" + (startPage + 1) + "-" + (lastIncludedPage + 1) + "/" + total;
        } else if (request.mode() == DocumentReadRequest.Mode.RANGE) {
            coverage = request.location() + "（共 " + total + " 页）";
        } else {
            coverage = "续读自 " + request.cursor() + "（共 " + total + " 页）";
        }
        return new DocumentReadResult(format, "", file.getFileName().toString(), coverage, complete,
                nextCursor, fragments, List.copyOf(readMissing));
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        searchRequests.add(request);
        String content = readContent(file);
        List<String> pages = pages(content);
        int total = pages.size();
        int from = 1;
        int to = total;
        if (!request.location().isBlank()) {
            int[] range = parsePageRange(request.location(), total);
            from = range[0];
            to = range[1];
        }
        record Match(int page, int offset, String excerpt) {
        }
        List<Match> matches = new ArrayList<>();
        int matchLen = Math.max(1, request.keyword().length());
        for (int page = from; page <= to; page++) {
            String body = pages.get(page - 1);
            int idx = 0;
            while ((idx = body.indexOf(request.keyword(), idx)) >= 0) {
                matches.add(new Match(page, idx, excerpt(body, idx, matchLen)));
                idx += matchLen;
            }
        }
        int startMatch = 0;
        if (!request.cursor().isBlank()) {
            String cursor = request.cursor().trim();
            if (!cursor.startsWith("match:")) {
                throw new IllegalArgumentException("无效的检索 cursor（应为 match:N）: " + request.cursor());
            }
            startMatch = parseIntSafe(cursor.substring("match:".length()), "检索 cursor");
            if (startMatch < 0 || startMatch > matches.size()) {
                throw new IllegalArgumentException("检索 cursor 超出范围: " + request.cursor());
            }
        }
        List<DocumentSearchHit> hits = new ArrayList<>();
        int used = 0;
        int next = -1;
        int i = startMatch;
        for (; i < matches.size(); i++) {
            Match match = matches.get(i);
            if (hits.size() >= request.maxHits()) {
                next = i;
                break;
            }
            if (!hits.isEmpty() && used + match.excerpt().length() > request.maxChars()) {
                next = i;
                break;
            }
            hits.add(new DocumentSearchHit("page:" + match.page() + "@offset:" + match.offset(),
                    "第 " + match.page() + " 页", match.excerpt(), "TEXT_LAYER"));
            used += match.excerpt().length();
        }
        if (i >= matches.size()) {
            next = -1;
        }
        boolean complete = next < 0;
        String continuation = complete ? null : "match:" + next;
        String searchedRange = from == 1 && to == total
                ? "page:1-" + total + "（共 " + total + " 页）"
                : (from == to ? "page:" + from + "（共 " + total + " 页）"
                : "page:" + from + "-" + to + "（共 " + total + " 页）");
        return new DocumentSearchResult(format, "", hits, searchedRange, complete, continuation,
                List.copyOf(searchMissing));
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        mutateRequests.add(request);
        try {
            String operation = request.operation().toLowerCase(Locale.ROOT);
            String base = source == null ? "" : Files.readString(source, StandardCharsets.UTF_8);
            String out;
            String summary;
            switch (operation) {
                case "create" -> {
                    String seed = request.newValue();
                    if (seed == null || seed.isBlank()) {
                        seed = request.values().getOrDefault("title", "模拟新建文档");
                    }
                    out = seed + "\n";
                    summary = "新建 " + format.label() + "：" + seed;
                }
                case "set_cell", "set_table_cell", "replace_text", "set_shape_text",
                        "replace_paragraph", "set_frame_text" -> {
                    String old = request.expectedOldValue();
                    if (old == null || old.isEmpty()) {
                        throw new IllegalArgumentException("替换类操作缺少 expectedOldValue: " + operation);
                    }
                    if (!base.contains(old)) {
                        throw new IllegalArgumentException("旧值不匹配: 文档中未找到「" + old + "」");
                    }
                    String replacement = request.newValue() == null ? "" : request.newValue();
                    out = base.replaceFirst(Pattern.quote(old), Matcher.quoteReplacement(replacement));
                    summary = (request.location().isBlank() ? "" : request.location() + "：")
                            + "已将「" + old + "」改为「" + replacement + "」";
                }
                case "append_row" -> {
                    out = base + (base.endsWith("\n") ? "" : "\n") + String.join("\t", request.rowValues()) + "\n";
                    summary = "追加 1 行（" + request.rowValues().size() + " 列）";
                }
                case "fill_form" -> {
                    StringBuilder sb = new StringBuilder(base);
                    for (var entry : request.values().entrySet()) {
                        sb.append(entry.getKey()).append('=').append(entry.getValue()).append('\n');
                    }
                    out = sb.toString();
                    summary = "填写表单字段 " + request.values().size() + " 个";
                }
                case "reorder_pages" -> {
                    List<String> pages = pages(base);
                    List<String> ordered = new ArrayList<>();
                    for (String raw : request.pages()) {
                        ordered.add(pageAt(pages, raw));
                    }
                    out = String.join("\f", ordered);
                    summary = "重排页面为 " + String.join(",", request.pages());
                }
                case "extract_pages" -> {
                    List<String> pages = pages(base);
                    List<String> picked = new ArrayList<>();
                    for (String raw : request.pages()) {
                        picked.add(pageAt(pages, raw));
                    }
                    out = String.join("\f", picked);
                    summary = "提取页面 " + String.join(",", request.pages());
                }
                case "merge_pages" -> {
                    StringBuilder sb = new StringBuilder(base);
                    for (Path resolved : resolvedSources) {
                        sb.append('\f').append(readContent(resolved));
                    }
                    out = sb.toString();
                    summary = "合并 " + resolvedSources.size() + " 个源文件";
                }
                case "crop", "resize", "rotate", "transform", "convert" -> {
                    out = base + "\n[模拟" + operation + ":" + request.values() + "]";
                    summary = "已执行 " + operation + "（参数 " + request.values().size() + " 项）";
                }
                default -> {
                    out = base;
                    summary = "模拟执行 " + operation;
                }
            }
            Files.writeString(tempOutput, out, StandardCharsets.UTF_8);
            List<String> invariants = mutateInvariants.isEmpty()
                    ? List.of("重新打开临时文件校验通过", "非目标内容保持不变（模拟核对）")
                    : List.copyOf(mutateInvariants);
            return new DocumentMutationDraft(summary, List.copyOf(mutateWarnings), invariants);
        } catch (IOException ex) {
            throw new IllegalStateException("模拟写入失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        visualRequests.add(request);
        if ("error".equals(visualMode)) {
            throw new IllegalArgumentException("模拟视觉渲染失败");
        }
        if ("empty".equals(visualMode)) {
            return new DocumentVisualResult(format, "", List.of(), List.of("请求范围无可渲染图像"),
                    "无图片", "模拟无可渲染内容");
        }
        List<String> locations = expandVisualLocations(request.location());
        List<DocumentVisualPayload> images = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String location : locations) {
            if (images.size() >= request.maxImages()) {
                missing.add(location + "（超过本次最多 " + request.maxImages() + " 张）");
                continue;
            }
            images.add(new DocumentVisualPayload(location, "image/png", FAKE_PNG, 64, 48,
                    "模拟渲染 " + location));
        }
        String coverage = "请求 " + locations.size() + " 个位置，渲染 " + images.size() + " 张";
        return new DocumentVisualResult(format, "", images, missing, coverage,
                "模拟视觉结果；数字与上下标可能识别不准");
    }

    private static String excerpt(String body, int idx, int matchLen) {
        int start = Math.max(0, idx - 40);
        int end = Math.min(body.length(), idx + matchLen + 100);
        String raw = body.substring(start, end).replace('\n', ' ').replace('\r', ' ');
        return (start > 0 ? "..." : "") + raw + (end < body.length() ? "..." : "");
    }

    private static List<String> expandVisualLocations(String raw) {
        String location = raw == null ? "" : raw.trim();
        if (location.isEmpty()) {
            throw new IllegalArgumentException("视觉识别必须指定 location");
        }
        List<String> out = new ArrayList<>();
        for (String token : location.split("[,，]")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Matcher range = VISUAL_RANGE.matcher(trimmed);
            if (range.matches()) {
                int first = parseIntSafe(range.group(2), "视觉范围");
                int last = parseIntSafe(range.group(3), "视觉范围");
                if (first < 1 || last < first) {
                    throw new IllegalArgumentException("无效的视觉识别范围: " + raw);
                }
                for (int i = first; i <= last && out.size() < 50; i++) {
                    out.add(range.group(1).toLowerCase(Locale.ROOT) + ":" + i);
                }
                continue;
            }
            Matcher single = VISUAL_SINGLE.matcher(trimmed);
            if (single.matches()) {
                out.add(single.group(1).toLowerCase(Locale.ROOT) + ":" + single.group(2));
                continue;
            }
            throw new IllegalArgumentException("无效的视觉识别 location: " + raw + "（示例 page:12、page:1-3、image:1）");
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("视觉识别必须指定 location");
        }
        return out;
    }

    private static String pageAt(List<String> pages, String raw) {
        int number = parsePageNumber(raw);
        if (number > pages.size()) {
            throw new IllegalArgumentException("页码超出范围: " + raw + "（共 " + pages.size() + " 页）");
        }
        return pages.get(number - 1);
    }

    private static int[] parsePageRange(String raw, int total) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("page:")) {
            value = value.substring("page:".length()).trim();
        }
        if (!value.matches("\\d+(\\s*-\\s*\\d+)?")) {
            throw new IllegalArgumentException("无效的页码范围: " + raw + "（示例 page:1-3 或 page:2）");
        }
        int first;
        int last;
        int dash = value.indexOf('-');
        if (dash > 0) {
            first = parseIntSafe(value.substring(0, dash).trim(), "页码");
            last = parseIntSafe(value.substring(dash + 1).trim(), "页码");
        } else {
            first = parseIntSafe(value, "页码");
            last = first;
        }
        if (first < 1 || last < first || last > total) {
            throw new IllegalArgumentException("页码范围无效或超出文档页数: " + raw + "（共 " + total + " 页）");
        }
        return new int[]{first, last};
    }

    private static int[] parseReadCursor(String raw, int total) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!value.startsWith("page:")) {
            throw new IllegalArgumentException("无效的读取 cursor: " + raw + "（示例 page:3 或 page:3@offset:800）");
        }
        String rest = value.substring("page:".length()).trim();
        int offset = 0;
        int at = rest.indexOf("@offset:");
        if (at >= 0) {
            offset = parseIntSafe(rest.substring(at + "@offset:".length()).trim(), "游标 offset");
            rest = rest.substring(0, at).trim();
        }
        int page = parseIntSafe(rest, "游标页码");
        if (page < 1 || page > total) {
            throw new IllegalArgumentException("读取 cursor 的页码超出范围: " + raw + "（共 " + total + " 页）");
        }
        if (offset < 0) {
            throw new IllegalArgumentException("无效的读取 cursor: " + raw);
        }
        return new int[]{page - 1, offset};
    }

    private static int parsePageNumber(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("page:")) {
            value = value.substring("page:".length()).trim();
        }
        int at = value.indexOf('@');
        if (at >= 0) {
            value = value.substring(0, at).trim();
        }
        return parseIntSafe(value, "页码");
    }

    private static int parseIntSafe(String raw, String label) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("无效的" + label + ": " + raw);
        }
    }

    private static String cursorFor(int pageIndex, int offset) {
        return "page:" + (pageIndex + 1) + (offset > 0 ? "@offset:" + offset : "");
    }

    private static String readContent(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalArgumentException("模拟读取失败: " + file.getFileName());
        }
    }

    private static List<String> pages(String content) {
        List<String> pages = new ArrayList<>(List.of(content.split("\f", -1)));
        if (pages.size() > 1 && pages.get(pages.size() - 1).isEmpty()) {
            pages.remove(pages.size() - 1);
        }
        return pages;
    }
}
