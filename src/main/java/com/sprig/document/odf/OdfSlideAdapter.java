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
 * ODP 适配器：幻灯片概览/整页或局部读取/续读、形状/表格/备注检索、新建与文本框文字替换、嵌入图片视觉提取。
 * 读取见 {@link OdpReader}，渲染见 {@link OdpRenderer}，检索见 {@link OdpSearch}，写入见 {@link OdpWriter}。
 */
public final class OdfSlideAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.ODP);
    private static final String PAGE_REJECT = "ODP 不提供整页视觉渲染（未内置排版引擎，无法还原幻灯片版式、字体与图形）；"
            + "请使用 read 读取每页文字、表格与备注，或用 renderVisual 的 image:N 提取嵌入图片";

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODP)) {
            OdpModel model = OdpModel.build(loaded);
            int frames = 0;
            int tables = 0;
            int notesPages = 0;
            int animations = 0;
            boolean chartMissing = false;
            boolean hasText = false;
            for (OdpModel.Slide slide : model.slides()) {
                frames += slide.frames().size();
                if (!slide.notes().isEmpty() || !slide.notesImages().isEmpty()) {
                    notesPages++;
                }
                if (slide.animation()) {
                    animations++;
                }
                chartMissing |= slide.chartMissing();
                hasText |= !slide.notes().isEmpty();
                for (OdpModel.Frame frame : slide.frames()) {
                    tables += frame.tables().size();
                    hasText |= !frame.text().isBlank();
                    for (OdfTable.Grid grid : frame.tables()) {
                        for (int r = 1; r <= grid.rows() && !hasText; r++) {
                            for (OdfTable.GridCell cell : grid.row(r)) {
                                if (cell.hasContent() && !cell.text().isBlank()) {
                                    hasText = true;
                                    break;
                                }
                            }
                        }
                    }
                }
            }
            List<String> warnings = new ArrayList<>();
            List<String> missing = new ArrayList<>(OdpReader.READ_MISSING);
            if (loaded.activeContent()) {
                warnings.add("文档包含宏、脚本或其他活动内容，已标记 activeContent；禁止修改与导入");
            }
            if (animations > 0) {
                warnings.add("有 " + animations + " 页包含动画/切换效果；仅读取静态文字内容，未解析动画时序");
                missing.add("包含动画/切换效果，未解析动画时序与触发关系");
            }
            if (chartMissing) {
                warnings.add("包含未能提取数据的图表对象；图表数据标为 missing，仅保留所在页形状说明");
            }
            if (model.slideCount() == 0) {
                missing.add("演示文稿不包含幻灯片（draw:page 数为 0）");
            }
            String summary = "幻灯片 " + model.slideCount() + " 页 · 形状 " + frames + " · 表格 " + tables + " · 图片 "
                    + model.images().count() + " · 备注 " + notesPages + " 页";
            String excerpt = TextSlicing.clip(summary + " ｜ " + OdpRenderer.excerpt(model), 160);
            return new DocumentInspection(format, file.getFileName().toString(), sizeOf(file), model.slideCount(),
                    loaded.activeContent(), hasText, "slide:1", excerpt, warnings, missing);
        }
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODP)) {
            return OdpReader.read(loaded, OdpModel.build(loaded), request);
        }
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireFormat(format);
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, OdfKind.ODP)) {
            return OdpSearch.search(OdpModel.build(loaded), request);
        }
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireFormat(format);
        return OdpWriter.mutate(source, tempOutput, request);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        return OdfVisuals.renderImage(file, OdfKind.ODP, format, request, PAGE_REJECT);
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.ODP) {
            throw new SprigException("OdfSlideAdapter 仅支持 ODP 文档，收到: " + format);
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
