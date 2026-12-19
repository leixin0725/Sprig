package com.sprig.document.legacy.slide;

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
import org.apache.poi.hslf.usermodel.HSLFSlideShow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 旧版 PPT（OLE 复合文档，Apache POI 5.5.1 HSLF）只读适配器：概览、范围续读、定向检索、备注/表格/图片元数据读取
 * 与 HSLFSlide.draw PNG 栅格化。写入首期不支持，统一抛出「旧版 PPT 首期只读，写入需后续实测」。
 * 旧版图表、SmartArt 与嵌入 OLE 内容不解析，渲染也可能缺失，均在 warnings/missing/note 中明确说明。
 */
public final class LegacySlideAdapter implements DocumentAdapter {

    private static final Set<DocumentFormat> FORMATS = Set.of(DocumentFormat.PPT);
    private static final String READ_ONLY_MESSAGE = "旧版 PPT 首期只读，写入需后续实测";
    private static final String GENERAL_WARNING = "旧版 PPT 首期只读（写入需后续实测）；图表、SmartArt、动画与复杂效果可能不完整";
    private static final String GENERAL_MISSING = "旧版 PPT 的图表、SmartArt、嵌入 OLE 对象与复杂效果数据未解析；渲染时可能缺失";

    public LegacySlideAdapter() {
    }

    @Override
    public Set<DocumentFormat> formats() {
        return FORMATS;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        requireFormat(format);
        LegacyPptFile.Validated validated = LegacyPptFile.validate(file);
        List<LegacySlideContent.Slide> slides;
        try (HSLFSlideShow show = LegacyPptFile.open(file)) {
            slides = LegacyContentReader.read(show);
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("关闭旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("检查旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        }
        List<String> warnings = new ArrayList<>();
        warnings.add(GENERAL_WARNING);
        if (validated.activeContent()) {
            warnings.add("检测到宏、嵌入 OLE 或活动对象标记；旧版 PPT 仅按只读导入，不会执行其中任何宏或代码");
        }
        Set<String> missing = new LinkedHashSet<>();
        missing.add(GENERAL_MISSING);
        for (LegacySlideContent.Slide slide : slides) {
            missing.addAll(slide.missing());
        }
        String excerpt = slides.isEmpty() ? "" : TextSlicing.singleLine(LegacySlideFormatter.slideText(slides.get(0)), 200);
        String defaultLocation = slides.isEmpty() ? "" : "slide:1";
        return new DocumentInspection(format, file.getFileName().toString(), fileSize(file), slides.size(),
                validated.activeContent(), hasText(slides), defaultLocation, excerpt,
                List.copyOf(warnings), List.copyOf(missing));
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        requireFormat(format);
        return LegacyReadSupport.read(file, format, request);
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        requireFormat(format);
        return LegacySearchSupport.search(file, format, request);
    }

    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        requireFormat(format);
        throw new SprigException(READ_ONLY_MESSAGE);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        requireFormat(format);
        return LegacyVisualRenderer.render(file, format, request);
    }

    private static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.PPT) {
            throw new SprigException("LegacySlideAdapter 仅支持旧版 PPT，不能处理: "
                    + (format == null ? "null" : format.label()));
        }
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("无法读取旧版 PPT 文件大小: " + LegacyPptFile.friendly(ex), ex);
        }
    }

    private static boolean hasText(List<LegacySlideContent.Slide> slides) {
        for (LegacySlideContent.Slide slide : slides) {
            if (slide.hasNotes()) {
                return true;
            }
            for (LegacySlideContent.Shape shape : slide.shapes()) {
                if (shape instanceof LegacySlideContent.TextShape text && !text.text().isBlank()) {
                    return true;
                }
                if (shape instanceof LegacySlideContent.TableShape table) {
                    for (List<String> row : table.cells()) {
                        for (String cell : row) {
                            if (!cell.isBlank()) {
                                return true;
                            }
                        }
                    }
                }
                if (shape instanceof LegacySlideContent.GroupShape group && !group.combinedText().isBlank()) {
                    return true;
                }
            }
        }
        return false;
    }
}
