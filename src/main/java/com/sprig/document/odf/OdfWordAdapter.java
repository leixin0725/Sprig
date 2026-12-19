package com.sprig.document.odf;

import com.sprig.application.DocumentAdapter;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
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

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * ODT 适配器：概览/范围/续读、定向检索、新建与简单段落/单元格替换、嵌入图片视觉提取。
 * 段落序号只统计正文段落（含列表项与标题），不包含表格单元格与文本框内段落；表格单独以 table:T 定位。
 * 读取见 {@link OdtReader}，检索见 {@link OdtSearch}，写入见 {@link OdtMutator}。
 */
public final class OdfWordAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.ODT);
    private static final String PAGE_REJECT = "ODT 不提供整页视觉渲染（无稳定分页与排版引擎，无法还原页面版式）；"
            + "请使用 read 读取文字与表格，或用 renderVisual 的 image:N 提取嵌入图片";

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODT)) {
            OdtModel model = OdtModel.build(loaded);
            List<String> warnings = new ArrayList<>();
            if (loaded.activeContent()) {
                warnings.add("文档包含宏、脚本或其他活动内容，已标记 activeContent；禁止修改与导入");
            }
            List<String> missing = new ArrayList<>(OdtReader.READ_MISSING);
            if (model.paragraphs().isEmpty()) {
                missing.add("文档没有正文段落（可能仅包含表格、图片或文本框）");
            }
            // DocumentInspection 只有 excerpt 字段承载摘要：把段落/标题/表格/图片计数与首个摘录合并在一行。
            String summary = "段落 " + model.paragraphs().size() + "（标题 " + model.headings().size() + "）· 表格 "
                    + model.tables().size() + " · 图片 " + model.images().count();
            String firstText = TextSlicing.singleLine(model.excerpt(), 100);
            String excerpt = TextSlicing.clip(summary + " ｜ " + (firstText.isEmpty() ? "（无正文文字）" : firstText), 160);
            long size = sizeOf(file);
            return new DocumentInspection(format, file.getFileName().toString(), size, 0, loaded.activeContent(),
                    model.hasText(), "paragraph:1-20", excerpt, warnings, missing);
        }
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODT)) {
            return OdtReader.read(loaded, OdtModel.build(loaded), file, request);
        }
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODT)) {
            return OdtSearch.search(OdtModel.build(loaded), request);
        }
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireFormat(format);
        return OdtMutator.mutate(source, tempOutput, request);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        return OdfVisuals.renderImage(file, OdfKind.ODT, format, request, PAGE_REJECT);
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.ODT) {
            throw new SprigException("OdfWordAdapter 仅支持 ODT 文档，收到: " + format);
        }
    }

    private static long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("无法读取文件大小: " + file.getFileName(), ex);
        }
    }
}
