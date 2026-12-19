package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 页面级结构操作：提取、合并、重排。只复制 PDF 页面对象（importPage），不重排或篡改页内正文；
 * 每次写入 tempOutput 后重新打开，逐页抽取文字与来源页比对，并把书签/标签/表单等文档级结构的丢失写入 warnings。
 */
final class PdfPageOperations {

    private record DocInfo(String title, String author, String subject, String keywords, String creator) {
    }

    private record SourceSpan(String label, int pageCount, List<PdfText.PageText> texts) {
    }

    DocumentMutationDraft extract(Path source, Path tempOutput, DocumentMutationRequest request) {
        requireSource(source, "extract_pages");
        String target = requireNewTarget(request, "extract_pages");
        try (PDDocument src = PdfFiles.open(source)) {
            PdfSecurity.requireWritable(src, source);
            int total = src.getNumberOfPages();
            List<Integer> order = PdfPageRanges.parsePageList(request.pages(), total);
            rejectDuplicates(order);
            DocInfo info = infoOf(src);
            Map<Integer, PdfText.PageText> sourceTexts = new LinkedHashMap<>();
            for (int page : order) {
                sourceTexts.computeIfAbsent(page, value -> PdfText.extract(src, value));
            }
            List<String> warnings = fidelityWarnings("提取", src);
            try (PDDocument out = new PDDocument()) {
                for (int page : order) {
                    out.importPage(src.getPage(page - 1));
                }
                applyInfo(out, info);
                PdfFiles.save(out, tempOutput);
            } catch (IOException ex) {
                throw PdfFiles.closeFailure(ex, tempOutput);
            }
            List<PdfText.PageText> expected = new ArrayList<>();
            for (int page : order) {
                expected.add(sourceTexts.get(page));
            }
            verifyPageTexts(tempOutput, order, expected, "提取", warnings);
            String summary = "第 " + specsText(request.pages()) + " 页提取到 " + target + "，共 " + order.size() + " 页";
            List<String> invariants = List.of(
                    "重新打开核对：共 " + order.size() + " 页（与请求页数一致）",
                    "输出第 1-" + order.size() + " 页文字依次与源文档第 " + PdfPageRanges.compact(order) + " 页一致",
                    "源文件仅被读取，未向 source 写入内容");
            return new DocumentMutationDraft(summary, warnings, invariants);
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, source);
        }
    }

    DocumentMutationDraft merge(Path source, Path tempOutput, DocumentMutationRequest request,
                                List<Path> resolvedSources) {
        requireSource(source, "merge_pages");
        if (request.sourcePaths() == null || request.sourcePaths().isEmpty()
                || resolvedSources == null || resolvedSources.isEmpty()) {
            throw new SprigException("merge_pages 需要提供 sourcePaths（至少一个要合并进来的 PDF 文件）");
        }
        if (request.sourcePaths().size() != resolvedSources.size()) {
            throw new SprigException("合并来源列表与已解析文件数量不一致（sourcePaths " + request.sourcePaths().size()
                    + " 个，resolvedSources " + resolvedSources.size() + " 个），请重试");
        }
        String target = requireNewTarget(request, "merge_pages");
        List<Path> files = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        files.add(source);
        labels.add("当前文件");
        for (Path extra : resolvedSources) {
            if (extra == null) {
                throw new SprigException("合并来源路径不能为空");
            }
            files.add(extra);
            labels.add("来源 " + PdfFiles.name(extra));
        }
        List<PDDocument> opened = new ArrayList<>();
        List<SourceSpan> spans = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        warnings.add("合并仅按顺序复制各来源页面对象，不重排或修改页内正文；各来源的书签目录、印刷页标签、表单域等文档级结构不会保留");
        warnings.add("页面上的批注/链接若引用了原文档其他页面或文档级对象，可能失效");
        try {
            for (int index = 0; index < files.size(); index++) {
                PDDocument document = PdfFiles.open(files.get(index));
                opened.add(document);
                PdfSecurity.requireWritable(document, files.get(index));
                int count = document.getNumberOfPages();
                List<PdfText.PageText> texts = new ArrayList<>(count);
                for (int page = 1; page <= count; page++) {
                    texts.add(PdfText.extract(document, page));
                }
                spans.add(new SourceSpan(labels.get(index), count, List.copyOf(texts)));
            }
            // importPage 共享源文档的字体流；所有来源必须保持打开直到 out 保存，否则已导入页面的子集字体会变成空流。
            try (PDDocument out = new PDDocument()) {
                for (PDDocument document : opened) {
                    for (int page = 0; page < document.getNumberOfPages(); page++) {
                        out.importPage(document.getPage(page));
                    }
                }
                applyInfo(out, infoOf(opened.get(0)));
                PdfFiles.save(out, tempOutput);
            } catch (IOException ex) {
                throw PdfFiles.closeFailure(ex, tempOutput);
            }
            verifyMerge(tempOutput, spans, warnings);
            int totalPages = spans.stream().mapToInt(SourceSpan::pageCount).sum();
            int currentPages = spans.get(0).pageCount();
            int extraPages = totalPages - currentPages;
            String summary = "合并 " + spans.size() + " 个 PDF 到 " + target + "，共 " + totalPages + " 页（当前文件 "
                    + currentPages + " 页 + " + resolvedSources.size() + " 个来源共 " + extraPages + " 页）";
            List<String> invariants = List.of(
                    "重新打开核对：共 " + totalPages + " 页 = 当前文件 " + currentPages + " 页 + " + resolvedSources.size()
                            + " 个来源共 " + extraPages + " 页",
                    "输出页序为当前文件在前、各来源按 sourcePaths 顺序在后；逐页抽取文字与各来源对应页一致",
                    "各来源文件仅被读取，未写入");
            return new DocumentMutationDraft(summary, warnings, invariants);
        } finally {
            for (PDDocument document : opened) {
                PdfFiles.closeQuietly(document);
            }
        }
    }

    DocumentMutationDraft reorder(Path source, Path tempOutput, DocumentMutationRequest request) {
        requireSource(source, "reorder_pages");
        String targetPath = request.targetPath() == null ? "" : request.targetPath().strip();
        String sourcePath = request.path() == null ? "" : request.path().strip();
        boolean saveAs = !targetPath.isEmpty() && !targetPath.equals(sourcePath);
        if (saveAs && !targetPath.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new SprigException("reorder_pages 的目标必须是 .pdf 文件: " + targetPath);
        }
        try (PDDocument src = PdfFiles.open(source)) {
            PdfSecurity.requireWritable(src, source);
            int total = src.getNumberOfPages();
            List<Integer> order = PdfPageRanges.parsePageList(request.pages(), total);
            validateCoverage(order, total);
            DocInfo info = infoOf(src);
            Map<Integer, PdfText.PageText> sourceTexts = new LinkedHashMap<>();
            for (int page : order) {
                sourceTexts.computeIfAbsent(page, value -> PdfText.extract(src, value));
            }
            List<String> warnings = fidelityWarnings("重排", src);
            try (PDDocument out = new PDDocument()) {
                for (int page : order) {
                    out.importPage(src.getPage(page - 1));
                }
                applyInfo(out, info);
                PdfFiles.save(out, tempOutput);
            } catch (IOException ex) {
                throw PdfFiles.closeFailure(ex, tempOutput);
            }
            List<PdfText.PageText> expected = new ArrayList<>();
            for (int page : order) {
                expected.add(sourceTexts.get(page));
            }
            verifyPageTexts(tempOutput, order, expected, "重排", warnings);
            String where = saveAs ? "并另存到 " + targetPath
                    : "并写回 " + (sourcePath.isEmpty() ? request.effectiveTarget() : sourcePath);
            String summary = "PDF 页序已重排为 " + PdfPageRanges.compact(order) + "，" + where + "，共 " + total + " 页";
            List<String> invariants = List.of(
                    "重新打开核对：共 " + total + " 页（与源文档页数一致）",
                    "输出第 1-" + total + " 页文字依次对应源文档第 " + PdfPageRanges.compact(order) + " 页",
                    "新页序恰好覆盖第 1-" + total + " 页各一次");
            return new DocumentMutationDraft(summary, warnings, invariants);
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, source);
        }
    }

    private static void requireSource(Path source, String operation) {
        if (source == null) {
            throw new SprigException(operation + " 需要提供源 PDF 文件");
        }
    }

    private static String requireNewTarget(DocumentMutationRequest request, String operation) {
        String target = request.targetPath() == null ? "" : request.targetPath().strip();
        if (target.isEmpty()) {
            throw new SprigException(operation + " 需要提供新的 targetPath，不能覆盖原文件");
        }
        String source = request.path() == null ? "" : request.path().strip();
        if (target.equals(source)) {
            throw new SprigException(operation + " 需要提供不同于源文件的新 targetPath，不能覆盖原文件");
        }
        if (!target.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new SprigException(operation + " 的目标必须是 .pdf 文件: " + target);
        }
        return target;
    }

    private static void rejectDuplicates(List<Integer> order) {
        List<Integer> duplicates = PdfPageRanges.duplicates(order);
        if (!duplicates.isEmpty()) {
            throw new SprigException("extract_pages 的 pages 中页码重复：第 " + joinInts(duplicates)
                    + " 页；每个源页只能提取一次");
        }
    }

    private static void validateCoverage(List<Integer> order, int total) {
        List<Integer> duplicates = PdfPageRanges.duplicates(order);
        List<Integer> missing = PdfPageRanges.missing(order, total);
        if (duplicates.isEmpty() && missing.isEmpty() && order.size() == total) {
            return;
        }
        List<String> details = new ArrayList<>();
        if (!missing.isEmpty()) {
            details.add("缺少第 " + joinInts(missing) + " 页");
        }
        if (!duplicates.isEmpty()) {
            details.add("重复第 " + joinInts(duplicates) + " 页");
        }
        if (details.isEmpty()) {
            details.add("页数应为 " + total + "，实际 " + order.size());
        }
        throw new SprigException("reorder_pages 的 pages 必须恰好覆盖第 1-" + total + " 页各一次；"
                + String.join("；", details));
    }

    private static void verifyMerge(Path tempOutput, List<SourceSpan> spans, List<String> warnings) {
        int expectedTotal = spans.stream().mapToInt(SourceSpan::pageCount).sum();
        try (PDDocument check = PdfFiles.open(tempOutput)) {
            int actualTotal = check.getNumberOfPages();
            if (actualTotal != expectedTotal) {
                throw new SprigException("合并 PDF 回读校验失败：期望 " + expectedTotal + " 页，重新打开为 " + actualTotal + " 页");
            }
            int outputPage = 0;
            for (SourceSpan span : spans) {
                for (int index = 0; index < span.pageCount(); index++) {
                    outputPage++;
                    PdfText.PageText want = span.texts().get(index);
                    PdfText.PageText actual = PdfText.extract(check, outputPage);
                    if (want.failed()) {
                        warnings.add(span.label() + "第 " + (index + 1) + " 页文字抽取失败，输出第 " + outputPage + " 页未做逐字比对");
                        continue;
                    }
                    if (actual.failed() || !actual.text().equals(want.text())) {
                        throw new SprigException("合并 PDF 回读校验失败：输出第 " + outputPage + " 页文字与"
                                + span.label() + "第 " + (index + 1) + " 页不一致");
                    }
                }
            }
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, tempOutput);
        }
    }

    private static void verifyPageTexts(Path tempOutput, List<Integer> sourcePages, List<PdfText.PageText> expected,
                                        String action, List<String> warnings) {
        try (PDDocument check = PdfFiles.open(tempOutput)) {
            int pages = check.getNumberOfPages();
            if (pages != expected.size()) {
                throw new SprigException(action + " PDF 回读校验失败：期望 " + expected.size() + " 页，重新打开为 " + pages + " 页");
            }
            for (int index = 0; index < expected.size(); index++) {
                PdfText.PageText want = expected.get(index);
                PdfText.PageText actual = PdfText.extract(check, index + 1);
                if (want.failed()) {
                    warnings.add("源文档第 " + sourcePages.get(index) + " 页文字抽取失败，输出第 " + (index + 1)
                            + " 页未做逐字比对");
                    continue;
                }
                if (actual.failed() || !actual.text().equals(want.text())) {
                    throw new SprigException(action + " PDF 回读校验失败：输出第 " + (index + 1) + " 页文字与源文档第 "
                            + sourcePages.get(index) + " 页不一致");
                }
            }
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, tempOutput);
        }
    }

    private static List<String> fidelityWarnings(String action, PDDocument source) {
        List<String> dropped = new ArrayList<>();
        try {
            if (source.getDocumentCatalog().getDocumentOutline() != null) {
                dropped.add("书签目录");
            }
        } catch (RuntimeException ex) {
            dropped.add("书签目录");
        }
        try {
            PdfPageLabels.Labels labels = PdfPageLabels.read(source, source.getNumberOfPages());
            if (labels.present() || labels.error() != null) {
                dropped.add("印刷页标签");
            }
        } catch (RuntimeException ignored) {
            // 标签探测失败不阻断页面操作，warnings 仍提示文档级结构不保留。
        }
        try {
            if (source.getDocumentCatalog().getAcroForm() != null) {
                dropped.add("AcroForm 表单域");
            }
        } catch (RuntimeException ex) {
            dropped.add("AcroForm 表单域");
        }
        List<String> warnings = new ArrayList<>();
        String base = action + "仅复制页面对象，不重排或修改页内正文";
        if (dropped.isEmpty()) {
            warnings.add(base + "；未检测到书签、印刷页标签或表单等文档级结构");
        } else {
            warnings.add(base + "；源文档的" + String.join("、", dropped) + "等文档级结构不会保留");
        }
        warnings.add("页面上的批注/链接若引用了原文档其他页面或文档级对象，可能失效");
        return warnings;
    }

    private static DocInfo infoOf(PDDocument document) {
        try {
            PDDocumentInformation info = document.getDocumentInformation();
            return new DocInfo(info.getTitle(), info.getAuthor(), info.getSubject(), info.getKeywords(), info.getCreator());
        } catch (RuntimeException ex) {
            return new DocInfo(null, null, null, null, null);
        }
    }

    private static void applyInfo(PDDocument out, DocInfo info) {
        if (info == null) {
            return;
        }
        PDDocumentInformation target = out.getDocumentInformation();
        if (info.title() != null) {
            target.setTitle(info.title());
        }
        if (info.author() != null) {
            target.setAuthor(info.author());
        }
        if (info.subject() != null) {
            target.setSubject(info.subject());
        }
        if (info.keywords() != null) {
            target.setKeywords(info.keywords());
        }
        if (info.creator() != null) {
            target.setCreator(info.creator());
        }
    }

    private static String specsText(List<String> specs) {
        List<String> normalized = new ArrayList<>();
        for (String spec : specs) {
            String value = spec == null ? "" : spec.strip();
            value = value.replaceAll("(?i)^pages?\\s*:\\s*", "").replaceAll("\\s*-\\s*", "-");
            normalized.add(value);
        }
        return String.join("、", normalized);
    }

    private static String joinInts(List<Integer> values) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                builder.append('、');
            }
            builder.append(values.get(index));
        }
        return builder.toString();
    }
}
