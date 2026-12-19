package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;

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
 * 用 POI {@code XSLFSlide.draw(Graphics2D)} 把幻灯片栅格化为 PNG（仅模型输入，不落盘、不缓存、不写日志）。
 * 渲染尺度最多为 2 像素/pt（约 144 DPI 等效），并受 maxPixelsPerImage、maxImages、maxTotalBytes 约束。
 * 实测 5.5.1：图表、SmartArt 与嵌入对象不会被绘制；未显式设字体的中文占位符会因主题 Calibri 缺字形显示方框，
 * 因此在内存中把含 CJK 且字体不支持中文的 run 临时映射到本机可用中文字体（不回写文档）。
 */
final class PptxVisualRenderer {

    private static final double MAX_SCALE = 2.0;
    private static final String BASE_NOTE = "POI 绘制，缺失字体/复杂效果可能不完整";

    private PptxVisualRenderer() {
    }

    static DocumentVisualResult render(Path file, DocumentFormat format, DocumentVisualRequest request) {
        PptxContainer.Validated validated = PptxContainer.validate(file);
        try (XMLSlideShow show = PptxContainer.openValidated(file, validated)) {
            List<PptxSlideContent.Slide> slides = PptxContentReader.read(show);
            if (slides.isEmpty()) {
                throw new SprigException("演示文稿不包含幻灯片，无法渲染");
            }
            SlideLocation.SlideRange range = SlideLocation.range(request.location(), slides.size());
            Dimension page = show.getPageSize();
            if (page == null || page.width <= 0 || page.height <= 0) {
                throw new SprigException("PPTX 页面尺寸无效，无法渲染幻灯片");
            }
            double scale = scaleFor(page, request.maxPixelsPerImage());
            int[] pixels = pixelSize(page, scale, request.maxPixelsPerImage());
            String cjkFamily = PptxCjkFonts.findCjkFamily();
            List<DocumentVisualPayload> images = new ArrayList<>();
            List<String> missing = new ArrayList<>();
            int totalBytes = 0;
            String fontNote = cjkFamily == null
                    ? BASE_NOTE + "；未找到可用中文字体，中文可能显示为方框"
                    : BASE_NOTE + "；中文文本临时回退到本机字体「" + cjkFamily + "」（仅渲染，不回写）";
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
                    missing.add(location + "（渲染失败：" + PptxContainer.friendly(ex) + "）");
                }
            }
            String coverage = coverage(images, range);
            String note = resultNote(cjkFamily, slides, range);
            return new DocumentVisualResult(format, "", List.copyOf(images), List.copyOf(missing), coverage, note);
        } catch (RuntimeException ex) {
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            throw new SprigException("渲染 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        } catch (java.io.IOException ex) {
            throw new SprigException("关闭 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        }
    }

    private static double scaleFor(Dimension page, int maxPixels) {
        double area = (double) page.width * page.height;
        double scale = MAX_SCALE;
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

    private static BufferedImage renderSlide(XSLFSlide slide, int width, int height, double scale, String cjkFamily) {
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

    private static void applyCjkFallback(List<XSLFShape> shapes, String cjkFamily) {
        for (XSLFShape shape : shapes) {
            if (shape instanceof XSLFTextShape text) {
                patchRuns(text, cjkFamily);
            } else if (shape instanceof XSLFTable table) {
                for (XSLFTableRow row : table.getRows()) {
                    for (XSLFTableCell cell : row.getCells()) {
                        if (cell != null) {
                            patchRuns(cell, cjkFamily);
                        }
                    }
                }
            } else if (shape instanceof XSLFGroupShape group) {
                applyCjkFallback(group.getShapes(), cjkFamily);
            }
        }
    }

    private static void patchRuns(XSLFTextShape shape, String cjkFamily) {
        for (XSLFTextParagraph paragraph : shape.getTextParagraphs()) {
            for (XSLFTextRun run : paragraph.getTextRuns()) {
                String text = run.getRawText();
                if (text == null || text.isEmpty() || !PptxCjkFonts.hasCjk(text)) {
                    continue;
                }
                String family = run.getFontFamily();
                if (family != null && PptxCjkFonts.supportsCjk(family)) {
                    continue;
                }
                try {
                    run.setFontFamily(cjkFamily);
                } catch (RuntimeException ignored) {
                    // 个别字段 run 不允许改字体；保持原样，note 已声明缺失字体可能不完整。
                }
            }
        }
    }

    private static String coverage(List<DocumentVisualPayload> images, SlideLocation.SlideRange range) {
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

    private static String resultNote(String cjkFamily, List<PptxSlideContent.Slide> slides,
                                     SlideLocation.SlideRange range) {
        StringBuilder builder = new StringBuilder(BASE_NOTE);
        if (cjkFamily == null) {
            builder.append("；未找到可用中文字体，中文可能显示为方框");
        } else {
            builder.append("；中文文本临时回退到本机字体「").append(cjkFamily).append("」（仅渲染，不回写文档）");
        }
        boolean complex = false;
        for (int slideNo = range.start(); slideNo <= range.end(); slideNo++) {
            for (PptxSlideContent.Shape shape : slides.get(slideNo - 1).shapes()) {
                if (shape instanceof PptxSlideContent.ChartShape || shape instanceof PptxSlideContent.DiagramShape
                        || shape instanceof PptxSlideContent.ObjectShape) {
                    complex = true;
                }
            }
        }
        if (complex) {
            builder.append("；本次范围内含图表、SmartArt 或嵌入对象，POI 不会绘制这些内容");
        } else {
            builder.append("；POI 不绘制图表、SmartArt 与嵌入对象，复杂动画/3D/艺术字也可能缺失");
        }
        return builder.toString();
    }
}
