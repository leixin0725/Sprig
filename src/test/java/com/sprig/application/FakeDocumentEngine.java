package com.sprig.application;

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
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/** 以纯文本模拟文档内容的测试引擎，用来验证事务、预算、缓存和工具协议而不依赖真实格式库。 */
final class FakeDocumentEngine implements DocumentEngine {

    static final byte[] TINY_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Wl2nWQAAAAASUVORK5CYII=");

    final AtomicInteger readCalls = new AtomicInteger();
    final AtomicInteger inspectCalls = new AtomicInteger();
    final AtomicInteger mutateCalls = new AtomicInteger();
    final AtomicInteger visualCalls = new AtomicInteger();
    final Map<DocumentFormat, Boolean> activeContent = new EnumMap<>(DocumentFormat.class);
    volatile boolean failMutation;
    volatile boolean failVisual;
    volatile Runnable duringMutation;
    volatile int cachedSearchDelayMs;

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        inspectCalls.incrementAndGet();
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            String first = lines.isEmpty() ? "" : lines.getFirst();
            return new DocumentInspection(format, file.getFileName().toString(), Files.size(file), -1,
                    activeContent.getOrDefault(format, false), true,
                    format.sheet() ? "sheet:数据!A1:D10" : format.slide() ? "slide:1" : "paragraph:1",
                    first, List.of("测试引擎仅模拟文本"), List.of());
        } catch (IOException ex) {
            throw new SprigException("无法检查文件", ex);
        }
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        readCalls.incrementAndGet();
        try {
            String all = Files.readString(file, StandardCharsets.UTF_8);
            if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
                return new DocumentReadResult(format, "", file.getFileName().toString(), "概览", false, null,
                        List.of(new DocumentFragment("overview", all, "TEXT_LAYER", List.of(), true)), List.of());
            }
            int offset = 0;
            if (request.mode() == DocumentReadRequest.Mode.CONTINUE && request.cursor().startsWith("offset:")) {
                offset = Integer.parseInt(request.cursor().substring("offset:".length()));
            }
            int end = Math.min(all.length(), offset + request.maxChars());
            if (end < all.length() && Character.isHighSurrogate(all.charAt(end - 1))) end--;
            String piece = all.substring(offset, end);
            String next = end < all.length() ? "offset:" + end : null;
            return new DocumentReadResult(format, "", file.getFileName().toString(),
                    "字符 " + offset + "-" + end + " / " + all.length(), next == null, next,
                    List.of(new DocumentFragment("text@" + offset, piece, "TEXT_LAYER", List.of(), next == null)),
                    List.of());
        } catch (IOException ex) {
            throw new SprigException("无法读取文件", ex);
        }
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            List<DocumentSearchHit> hits = new ArrayList<>();
            int lineNo = 0;
            for (String line : lines) {
                lineNo++;
                int index = line.indexOf(request.keyword());
                if (index >= 0) {
                    hits.add(new DocumentSearchHit("line:" + lineNo, "第 " + lineNo + " 行",
                            line, "正文"));
                    if (hits.size() >= request.maxHits()) break;
                }
            }
            return new DocumentSearchResult(format, "", hits, "全文", true, null, List.of());
        } catch (IOException ex) {
            throw new SprigException("无法检索文件", ex);
        }
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                       DocumentMutationRequest request, List<Path> resolvedSources) {
        mutateCalls.incrementAndGet();
        try {
            if (failMutation) {
                throw new SprigException("模拟磁盘写入失败");
            }
            String before = source == null ? "" : Files.readString(source, StandardCharsets.UTF_8);
            String after;
            String summary;
            if ("create".equals(request.operation())) {
                after = request.newValue() == null ? "" : request.newValue();
                summary = "新建文档 " + request.effectiveTarget();
            } else if ("append_row".equals(request.operation())) {
                after = before + "\n" + String.join(",", request.rowValues());
                summary = "追加一行";
            } else if ("set_cell".equals(request.operation())) {
                if (!before.contains(request.expectedOldValue())) {
                    throw new SprigException("期望旧值不一致");
                }
                after = before.replaceFirst(java.util.regex.Pattern.quote(request.expectedOldValue()),
                        java.util.regex.Matcher.quoteReplacement(request.newValue()));
                summary = request.location() + " 从 " + request.expectedOldValue() + " 改到 " + request.newValue();
            } else {
                after = before + "\n" + (request.newValue() == null ? "" : request.newValue());
                summary = request.operation();
            }
            Files.writeString(tempOutput, after, StandardCharsets.UTF_8);
            Runnable hook = duringMutation;
            if (hook != null) hook.run();
            return new DocumentMutationDraft(summary, List.of(), List.of("模拟重开校验通过"));
        } catch (IOException ex) {
            throw new SprigException("无法写入临时文件", ex);
        }
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        visualCalls.incrementAndGet();
        if (failVisual) {
            throw new SprigException("模拟渲染失败");
        }
        return new DocumentVisualResult(format, "", List.of(
                new DocumentVisualPayload("page:1", "image/png", TINY_PNG, 1, 1, "测试页")),
                List.of(), "范围 " + request.location(), "测试渲染");
    }

    static Set<DocumentFormat> allFormats() {
        return Set.of(DocumentFormat.values());
    }
}
