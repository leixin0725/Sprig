package com.sprig.document.ooxml.slide;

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
import org.apache.poi.xslf.usermodel.XMLSlideShow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * PPTX 幻灯片适配器（Apache POI 5.5.1 XSLF）：概览/范围续读/定向检索、新建简单标题与内容页、
 * 按形状/标题/正文/备注改文字（旧值核对、溢出提示与重开不变量核对）以及幻灯片 PNG 栅格化。
 * 旧版 PPT 由 {@code com.sprig.document.legacy.slide.LegacySlideAdapter} 只读处理。
 */
public final class OoxmlSlideAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.PPTX);
    private static final String GENERAL_WARNING = "PPTX 只解析文本、表格、图片元数据、备注与图表缓存；动画、3D、艺术字等复杂效果可能不完整";
    private static final String GENERAL_MISSING = "嵌入字体、复杂效果与动画可能不完整；复杂效果不会被 POI 绘制";

    public OoxmlSlideAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        PptxContainer.Validated validated = PptxContainer.validate(file);
        List<PptxSlideContent.Slide> slides;
        try (XMLSlideShow show = PptxContainer.openValidated(file, validated)) {
            slides = PptxContentReader.read(show);
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("关闭 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("检查 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        }
        List<String> warnings = new ArrayList<>();
        warnings.add(GENERAL_WARNING);
        if (slides.stream().anyMatch(slide -> slide.chartCount() > 0)) {
            warnings.add("图表数据依赖内嵌缓存；若图表仅引用外部工作簿，类别、系列名或数值会记录在 missing 中");
        }
        if (validated.activeContent()) {
            warnings.add("检测到宏、ActiveX 或嵌入活动内容（" + String.join("、", validated.zip().activityHits())
                    + "）；导入会被拒绝，且禁止写入");
        }
        Set<String> missing = new LinkedHashSet<>();
        missing.add(GENERAL_MISSING);
        for (PptxSlideContent.Slide slide : slides) {
            missing.addAll(slide.missing());
        }
        String excerpt = slides.isEmpty() ? "" : TextSlicing.singleLine(PptxSlideFormatter.slideText(slides.get(0)), 200);
        String defaultLocation = slides.isEmpty() ? "" : "slide:1";
        return new DocumentInspection(format, file.getFileName().toString(), fileSize(file), slides.size(),
                validated.activeContent(), hasText(slides), defaultLocation, excerpt,
                List.copyOf(warnings), List.copyOf(missing));
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireFormat(format);
        return PptxReadSupport.read(file, format, request);
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireFormat(format);
        return PptxSearchSupport.search(file, format, request);
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireFormat(format);
        return PptxMutator.mutate(source, tempOutput, format, request, resolvedSources);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        return PptxVisualRenderer.render(file, format, request);
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.PPTX) {
            throw new SprigException("OoxmlSlideAdapter 仅支持 PPTX，不能处理: "
                    + (format == null ? "null" : format.label()));
        }
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("无法读取 PPTX 文件大小: " + PptxContainer.friendly(ex), ex);
        }
    }

    private static boolean hasText(List<PptxSlideContent.Slide> slides) {
        for (PptxSlideContent.Slide slide : slides) {
            if (slide.hasNotes()) {
                return true;
            }
            for (PptxSlideContent.Shape shape : slide.shapes()) {
                if (shape instanceof PptxSlideContent.TextShape text && !text.text().isBlank()) {
                    return true;
                }
                if (shape instanceof PptxSlideContent.TableShape table) {
                    for (List<String> row : table.cells()) {
                        for (String cell : row) {
                            if (!cell.isBlank()) {
                                return true;
                            }
                        }
                    }
                }
                if (shape instanceof PptxSlideContent.GroupShape group && !group.combinedText().isBlank()) {
                    return true;
                }
                if (shape instanceof PptxSlideContent.ChartShape chart) {
                    PptxChartExtractor.ChartData data = chart.chart();
                    if (!data.title().isBlank()) {
                        return true;
                    }
                    for (PptxChartExtractor.Series series : data.series()) {
                        if (!series.name().isBlank() || !series.categories().isEmpty() || !series.values().isEmpty()) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }
}
