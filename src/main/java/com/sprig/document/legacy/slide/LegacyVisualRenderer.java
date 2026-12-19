package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.apache.poi.hslf.usermodel.HSLFGroupShape;
import org.apache.poi.hslf.usermodel.HSLFShape;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTable;
import org.apache.poi.hslf.usermodel.HSLFTableCell;
import org.apache.poi.hslf.usermodel.HSLFTextParagraph;
import org.apache.poi.hslf.usermodel.HSLFTextRun;
import org.apache.poi.hslf.usermodel.HSLFTextShape;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 用 POI {@code HSLFSlide.draw(Graphics2D)} 把旧版幻灯片栅格化为 PNG（仅模型输入，不落盘、不缓存、不写日志）。
 * 渲染尺度最多 2 像素/pt（约 144 DPI 等效），并受 maxPixelsPerImage、maxImages、maxTotalBytes 约束。
 * 实测 5.5.1：旧版图表/嵌入对象与复杂效果可能无法绘制；未显式指定字体的中文会显示方框，
 * 因此在内存中把含 CJK 且字体不支持中文的 run 临时映射到本机可用中文字体（不回写文件）。
 */
final class LegacyVisualRenderer {

    private static final double MAX_SCALE = 2.0;
    private static final String BASE_NOTE = "POI 绘制，缺失字体/复杂效果可能不完整";

    private LegacyVisualRenderer() {
    }

    static DocumentVisualResult render(Path file, DocumentFormat format, DocumentVisualRequest request) {
        LegacyPptFile.validate(file);
        try (HSLFSlideShow show = LegacyPptFile.open(file)) {
            List<LegacySlideContent.Slide> slides = LegacyContentReader.read(show);
            if (slides.isEmpty()) {
                throw new SprigException("演示文稿不包含幻灯片，无法渲染");
            }
            LegacySlideLocation.SlideRange range = LegacySlideLocation.range(request.location(), slides.size());
            Dimension page = show.getPageSize();
            if (page == null || page.width <= 0 || page.height <= 0) {
                throw new SprigException("旧版 PPT 页面尺寸无效，无法渲染幻灯片");
            }
            double scale = scaleFor(page, request.maxPixelsPerImage());
            int[] pixels = pixelSize(page, scale, request.maxPixelsPerImage());
            String cjkFamily = LegacyCjkFonts.findCjkFamily();
            List<DocumentVisualPayload> images = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            int totalBytes = 0;
            String fontNote = cjkFamily == null
                    ? BASE_NOTE + "；未找到可用中文字体，中文可能显示为方框"
                    : BASE_NOTE + "；中文文本尝试回退到本机字体「" + cjkFamily + "」（仅渲染，不回写；表格/组合内中文可能仍缺字形）";
            for (int slideNo = range.start(); slideNo <= range.end(); slideNo++) {
                String location = "slide:" + slideNo;
                if (images.size() >= request.maxImages()) {
                    missing.add(location + "（超过 maxImages=" + request.maxImages() + " 上限，未渲染）");
                    continue;
                }
                try {
                    BufferedImage image = renderSlide(show.getSlides().get(slideNo - 1), pixels[0], pixels[1], scale, cjkFamily);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    if (!ImageIO.write(image, "png", out)) {
                        throw new IOException("当前运行环境未提供 PNG 编码器");
                    }
                    byte[] png = out.toByteArray();
                    if (totalBytes + png.length > request.maxTotalBytes()) {
                        missing.add(location + "（PNG " + png.length + " 字节，超出 maxTotalBytes="
                                + request.maxTotalBytes() + " 的剩余预算，未返回）");
                        continue;
                    }
                    totalBytes += png.length;
                    images.add(new DocumentVisualPayload(location, "image/png", png, image.getWidth(), image.getHeight(), fontNote));
                } catch (IOException | RuntimeException ex) {
                    missing.add(location + "（渲染失败：" + LegacyPptFile.friendly(ex) + "）");
                }
            }
            String coverage = coverage(images, range);
            String note = resultNote(cjkFamily, slides, range);
            return new DocumentVisualResult(format, "", List.copyOf(images), List.copyOf(missing), coverage, note);
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("关闭旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("渲染旧版 PPT 失败: " + LegacyPptFile.friendly(ex), ex);
        }
    }

    private static double scaleFor(Dimension page, int maxPixels) {
        double scale = MAX_SCALE;
        double area = (double) page.width * page.height;
        if (area * scale * scale > maxPixels) {
            scale = Math.sqrt(maxPixels / area);
        }
        return Math.max(0.001, Math.min(MAX_SCALE, scale));
    }

    private static int[] pixelSize(Dimension page, double scale, int maxPixels) {
        int width = Math.max(1, (int) Math.floor(page.width * scale));
        int height = Math.max(1, (int) Math.floor(page.height * scale));
        while ((long) width * height > maxPixels && (width > 1 || height > 1)) {
            if (width >= height) {
                width--;
            } else {
                height--;
            }
        }
        return new int[]{width, height};
    }

    private static BufferedImage renderSlide(HSLFSlide slide, int width, int height, double scale, String cjkFamily) {
        if (cjkFamily != null) {
            applyCjkFallback(slide.getShapes(), cjkFamily);
        }
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.scale(scale, scale);
            slide.draw(graphics);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static void applyCjkFallback(List<HSLFShape> shapes, String cjkFamily) {
        for (HSLFShape shape : shapes) {
            if (shape instanceof HSLFTable table) {
                for (int row = 0; row < table.getNumberOfRows(); row++) {
                    for (int column = 0; column < table.getNumberOfColumns(); column++) {
                        try {
                            HSLFTableCell cell = table.getCell(row, column);
                            if (cell != null) {
                                patchRuns(cell, cjkFamily);
                            }
                        } catch (RuntimeException ignored) {
                            // 单个单元格读取失败不阻断渲染，其余内容继续绘制。
                        }
                    }
                }
            } else if (shape instanceof HSLFGroupShape group) {
                applyCjkFallback(group.getShapes(), cjkFamily);
            } else if (shape instanceof HSLFTextShape text) {
                patchRuns(text, cjkFamily);
            }
        }
    }

    private static void patchRuns(HSLFTextShape shape, String cjkFamily) {
        try {
            for (HSLFTextParagraph paragraph : shape.getTextParagraphs()) {
                for (HSLFTextRun run : paragraph.getTextRuns()) {
                    String raw = run.getRawText();
                    if (raw == null || raw.isEmpty() || !LegacyCjkFonts.hasCjk(raw)) {
                        continue;
                    }
                    String family = run.getFontFamily();
                    if (family != null && LegacyCjkFonts.supportsCjk(family)) {
                        continue;
                    }
                    run.setFontFamily(cjkFamily);
                }
            }
        } catch (RuntimeException ignored) {
            // 个别形状文本结构异常时保持原样，note 已声明缺失字体可能不完整。
        }
    }

    private static String coverage(List<DocumentVisualPayload> images, LegacySlideLocation.SlideRange range) {
        if (images.isEmpty()) {
            return "未渲染任何幻灯片（请求 " + range.text() + "）";
        }
        StringBuilder builder = new StringBuilder("已渲染 ");
        for (int i = 0; i < images.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(images.get(i).location());
        }
        builder.append("（请求 ").append(range.text()).append("）");
        return builder.toString();
    }

    private static String resultNote(String cjkFamily, List<LegacySlideContent.Slide> slides,
                                     LegacySlideLocation.SlideRange range) {
        StringBuilder builder = new StringBuilder(BASE_NOTE);
        if (cjkFamily == null) {
            builder.append("；未找到可用中文字体，中文可能显示为方框");
        } else {
            builder.append("；顶层文本框/占位符中文尝试回退到本机字体「").append(cjkFamily)
                    .append("」（仅渲染，不回写文档）；实测 HSLF 5.5.1 对表格单元格与组合内中文的字体回退不生效，仍可能显示为方框");
        }
        boolean embedded = false;
        for (int slideNo = range.start(); slideNo <= range.end(); slideNo++) {
            for (LegacySlideContent.Shape shape : slides.get(slideNo - 1).shapes()) {
                if (shape instanceof LegacySlideContent.ObjectShape) {
                    embedded = true;
                }
            }
        }
        if (embedded) {
            builder.append("；本次范围内含旧版图表/嵌入对象，POI 可能无法绘制；旧版图表数据不解析");
        } else {
            builder.append("；旧版 PPT 的图表、嵌入对象、动画与复杂效果可能缺失或无法完整绘制");
        }
        return builder.toString();
    }
}
