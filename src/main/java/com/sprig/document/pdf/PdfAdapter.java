package com.sprig.document.pdf;

import com.sprig.application.DocumentAdapter;
import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * PDF 文档适配器：检查、概览/范围/续读、定向检索、纯文本新建、页面提取/合并/重排、普通表单填写与页面视觉栅格化。
 * 只处理本地 PDF，不访问网络、不执行 PDF 内脚本；写入为先写临时文件再重新打开核对。具体能力按职责委托给同包协作类。
 */
public final class PdfAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.PDF);
    private static final String OPERATION_CREATE = "create";
    private static final String OPERATION_EXTRACT = "extract_pages";
    private static final String OPERATION_MERGE = "merge_pages";
    private static final String OPERATION_REORDER = "reorder_pages";
    private static final String OPERATION_FILL_FORM = "fill_form";
    private static final String SUPPORTED_OPERATIONS =
            "create、extract_pages、merge_pages、reorder_pages、fill_form";

    private final PdfReader reader = new PdfReader();
    private final PdfSearcher searcher = new PdfSearcher();
    private final PdfCreator creator = new PdfCreator();
    private final PdfPageOperations pageOperations = new PdfPageOperations();
    private final PdfFormFiller formFiller = new PdfFormFiller();
    private final PdfVisualRenderer visualRenderer = new PdfVisualRenderer();

    public PdfAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        PdfFiles.requireFormat(format);
        return PdfFiles.guard("检查", PdfFiles.name(file), () -> reader.inspect(file));
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        PdfFiles.requireFormat(format);
        if (request == null) {
            throw new SprigException("读取请求不能为空");
        }
        return PdfFiles.guard("读取", PdfFiles.name(file), () -> reader.read(file, request));
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        PdfFiles.requireFormat(format);
        if (request == null) {
            throw new SprigException("检索请求不能为空");
        }
        return PdfFiles.guard("检索", PdfFiles.name(file), () -> searcher.search(file, request));
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        PdfFiles.requireFormat(format);
        if (request == null) {
            throw new SprigException("文档变更请求不能为空");
        }
        if (tempOutput == null) {
            throw new SprigException("PDF 临时输出路径不能为空");
        }
        if (Files.isDirectory(tempOutput)) {
            throw new SprigException("PDF 输出路径是目录，无法写入: " + PdfFiles.name(tempOutput));
        }
        String operation = request.operation() == null ? "" : request.operation().strip().toLowerCase(Locale.ROOT);
        if (!OPERATION_CREATE.equals(operation) && source == null) {
            throw new SprigException("PDF 操作『" + request.operation() + "』需要提供源文件");
        }
        if (source != null && sameFile(source, tempOutput)) {
            throw new SprigException("临时输出不能与源文件相同，已拒绝写入以免破坏源文件");
        }
        String label = source != null ? PdfFiles.name(source)
                : (request.effectiveTarget().isBlank() ? "新建文档" : request.effectiveTarget());
        return PdfFiles.guard("修改", label, () -> dispatch(operation, source, tempOutput, request, resolvedSources));
    }

    private DocumentMutationDraft dispatch(String operation, Path source, Path tempOutput,
                                           DocumentMutationRequest request, List<Path> resolvedSources) {
        return switch (operation) {
            case OPERATION_CREATE -> creator.create(tempOutput, request);
            case OPERATION_EXTRACT -> pageOperations.extract(source, tempOutput, request);
            case OPERATION_MERGE -> pageOperations.merge(source, tempOutput, request, resolvedSources);
            case OPERATION_REORDER -> pageOperations.reorder(source, tempOutput, request);
            case OPERATION_FILL_FORM -> formFiller.fill(source, tempOutput, request);
            default -> throw new SprigException("PDF 不支持操作『" + request.operation() + "』；可用操作："
                    + SUPPORTED_OPERATIONS);
        };
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        PdfFiles.requireFormat(format);
        if (request == null) {
            throw new SprigException("视觉渲染请求不能为空");
        }
        return PdfFiles.guard("渲染", PdfFiles.name(file), () -> visualRenderer.render(file, request));
    }

    private static boolean sameFile(Path first, Path second) {
        try {
            return first.toAbsolutePath().normalize().equals(second.toAbsolutePath().normalize());
        } catch (RuntimeException ex) {
            return false;
        }
    }
}
