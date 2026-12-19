package com.sprig.document;

import com.sprig.application.DocumentAdapter;
import com.sprig.application.DocumentEngine;
import com.sprig.application.SprigException;
import com.sprig.document.image.ImageAdapter;
import com.sprig.document.legacy.sheet.LegacySheetAdapter;
import com.sprig.document.legacy.slide.LegacySlideAdapter;
import com.sprig.document.legacy.word.LegacyWordAdapter;
import com.sprig.document.odf.OdfSheetAdapter;
import com.sprig.document.odf.OdfSlideAdapter;
import com.sprig.document.odf.OdfWordAdapter;
import com.sprig.document.ooxml.sheet.OoxmlSheetAdapter;
import com.sprig.document.ooxml.slide.OoxmlSlideAdapter;
import com.sprig.document.ooxml.word.OoxmlWordAdapter;
import com.sprig.document.pdf.PdfAdapter;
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

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 进程内格式适配器注册与分派。适配器按格式首次使用时才实例化，启动与纯聊天路径不初始化文档解析器。
 */
public final class LibraryDocumentEngine implements DocumentEngine {

    private final Map<DocumentFormat, Supplier<DocumentAdapter>> suppliers = new EnumMap<>(DocumentFormat.class);
    private final Map<DocumentFormat, DocumentAdapter> instances = new EnumMap<>(DocumentFormat.class);

    public LibraryDocumentEngine() {
        register(DocumentFormat.PDF, PdfAdapter::new);
        register(DocumentFormat.DOCX, OoxmlWordAdapter::new);
        register(DocumentFormat.DOC, LegacyWordAdapter::new);
        register(DocumentFormat.XLSX, OoxmlSheetAdapter::new);
        register(DocumentFormat.XLS, LegacySheetAdapter::new);
        register(DocumentFormat.PPTX, OoxmlSlideAdapter::new);
        register(DocumentFormat.PPT, LegacySlideAdapter::new);
        register(DocumentFormat.ODT, OdfWordAdapter::new);
        register(DocumentFormat.ODS, OdfSheetAdapter::new);
        register(DocumentFormat.ODP, OdfSlideAdapter::new);
        register(DocumentFormat.PNG, ImageAdapter::new);
        register(DocumentFormat.JPEG, ImageAdapter::new);
        register(DocumentFormat.GIF, ImageAdapter::new);
        register(DocumentFormat.BMP, ImageAdapter::new);
        register(DocumentFormat.WEBP, ImageAdapter::new);
    }

    private void register(DocumentFormat format, Supplier<DocumentAdapter> supplier) {
        Objects.requireNonNull(format, "format must not be null");
        if (suppliers.putIfAbsent(format, Objects.requireNonNull(supplier)) != null) {
            throw new IllegalStateException("重复注册文档格式适配器: " + format);
        }
    }

    private synchronized DocumentAdapter adapter(DocumentFormat format) {
        DocumentAdapter adapter = instances.get(format);
        if (adapter != null) {
            return adapter;
        }
        Supplier<DocumentAdapter> supplier = suppliers.get(format);
        if (supplier == null) {
            throw new SprigException("暂不支持该文档格式: " + format);
        }
        try {
            adapter = supplier.get();
        } catch (RuntimeException | LinkageError ex) {
            throw new SprigException("初始化 " + format.label() + " 解析器失败: " + ex.getMessage(), ex);
        }
        if (!adapter.formats().contains(format)) {
            throw new IllegalStateException("适配器未声明支持格式: " + format);
        }
        instances.put(format, adapter);
        return adapter;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        return adapter(format).inspect(file, format);
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        return adapter(format).read(file, format, request);
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        return adapter(format).search(file, format, request);
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                       DocumentMutationRequest request, List<Path> resolvedSources) {
        return adapter(format).mutate(source, tempOutput, format, request, resolvedSources);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        return adapter(format).renderVisual(file, format, request);
    }
}
