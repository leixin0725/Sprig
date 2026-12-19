package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 按需把 PDF 页面栅格化为 PNG，仅作为本次模型输入留在内存：不写缓存、日志或磁盘持久文件。
 * 一般页面 144 DPI，疑难公式最高 180 DPI，并优先按 maxPixelsPerImage 降低缩放；总字节超过 maxTotalBytes 的页写入 missing 而不返回。
 */
final class PdfVisualRenderer {

    private static final float MAX_DPI = 144f;
    private static final float MAX_SCALE = MAX_DPI / 72f;
    private static final int MATH_DPI = 180;
    private static final float MATH_SCALE = MATH_DPI / 72f;
    private static final String BASE_NOTE = "以上图片由 PDFBox 对源 PDF 页面栅格化得到，仅用于本次模型输入，不写入缓存、日志或磁盘，也不进入检索缓存；渲染效果可能与阅读器显示略有差异。";

    private record Png(byte[] bytes, int width, int height) {
    }

    private record Rendered(Png png, double scale) {
    }

    private record Plan(List<Integer> wanted, int renderEnd) {
    }

    private record RenderedPages(List<DocumentVisualPayload> images, List<Integer> scannedPages, int highestDpi) {
    }

    DocumentVisualResult render(Path file, DocumentVisualRequest request) {
        if (request == null) {
            throw new SprigException("视觉渲染请求不能为空");
        }
        try (PDDocument document = PdfFiles.open(file)) {
            int pageCount = document.getNumberOfPages();
            String location = request.location() == null ? "" : request.location().strip();
            PdfPageRanges.PageRange range = location.isEmpty()
                    ? new PdfPageRanges.PageRange(1, 1) : PdfPageRanges.parseLocation(location);
            List<String> missing = new ArrayList<>();
            Plan plan = planPages(range, pageCount, request.maxImages(), missing);
            RenderedPages rendered = renderPlanned(document, plan, request, missing);
            String coverage = coverage(range, plan.renderEnd(), pageCount, plan.wanted().size(),
                    rendered.images().size(), rendered.highestDpi());
            return new DocumentVisualResult(DocumentFormat.PDF, "", rendered.images(), missing, coverage,
                    note(rendered.scannedPages()));
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, file);
        }
    }

    /** 计算可渲染页：越界页与超出 maxImages 的页只写入 missing，绝不多渲染。 */
    private static Plan planPages(PdfPageRanges.PageRange range, int pageCount, int maxImages, List<String> missing) {
        if (range.first() > pageCount) {
            missing.add(PdfPageRanges.describe(range.first(), range.last()) + "超出文档范围（共 " + pageCount
                    + " 页），未渲染");
            return new Plan(List.of(), range.first());
        }
        int renderEnd = Math.min(range.last(), pageCount);
        if (range.last() > pageCount) {
            missing.add(PdfPageRanges.describe(pageCount + 1, range.last()) + "超出文档范围（共 " + pageCount
                    + " 页），未渲染");
        }
        int lastAllowed = Math.min(renderEnd, range.first() + maxImages - 1);
        if (renderEnd > lastAllowed) {
            missing.add(PdfPageRanges.describe(lastAllowed + 1, renderEnd) + "超出本次最多 " + maxImages
                    + " 张的渲染上限，未渲染；可缩小页码范围或分批请求");
        }
        List<Integer> wanted = new ArrayList<>();
        for (int page = range.first(); page <= lastAllowed; page++) {
            wanted.add(page);
        }
        return new Plan(List.copyOf(wanted), renderEnd);
    }

    private static RenderedPages renderPlanned(PDDocument document, Plan plan, DocumentVisualRequest request,
                                               List<String> missing) {
        PDFRenderer renderer = new PDFRenderer(document);
        List<DocumentVisualPayload> images = new ArrayList<>();
        List<Integer> scannedPages = new ArrayList<>();
        int totalBytes = 0;
        int highestDpi = 0;
        for (int page : plan.wanted()) {
            int remaining = request.maxTotalBytes() - totalBytes;
            if (remaining <= 0) {
                missing.add("第 " + page + " 页因总字节预算已用尽未渲染；可减少页数或提高 maxTotalBytes");
                continue;
            }
            PdfText.PageText evidence = PdfText.read(document, page);
            boolean smallMath = evidence.caution().contains("公式") || evidence.garbled();
            Rendered rendered;
            try {
                rendered = renderPage(renderer, document.getPage(page - 1), page, request.maxPixelsPerImage(), smallMath);
            } catch (IOException | RuntimeException ex) {
                missing.add("第 " + page + " 页渲染失败：" + PdfFiles.friendly(ex));
                continue;
            }
            Png png = rendered.png();
            if (png.bytes().length > remaining) {
                missing.add("第 " + page + " 页渲染 PNG 约 " + sizeText(png.bytes().length) + "，超过剩余总字节预算 "
                        + sizeText(remaining) + "（maxTotalBytes=" + request.maxTotalBytes()
                        + "），未返回该页；可减少页数或提高 maxTotalBytes");
                continue;
            }
            totalBytes += png.bytes().length;
            highestDpi = Math.max(highestDpi, (int) Math.round(rendered.scale() * 72f));
            boolean hasText = evidence.hasText();
            if (!hasText) {
                scannedPages.add(page);
            }
            String pageNote = "PDFBox 页面渲染" + (hasText ? "" : "（该页无文字层，可能为扫描页）")
                    + "；仅用于本次模型输入";
            images.add(new DocumentVisualPayload("page:" + page, "image/png", png.bytes(), png.width(), png.height(),
                    pageNote));
        }
        return new RenderedPages(List.copyOf(images), List.copyOf(scannedPages), highestDpi);
    }

    private static Rendered renderPage(PDFRenderer renderer, PDPage page, int pageNumber, int maxPixels, boolean smallMath)
            throws IOException {
        PDRectangle cropBox = page.getCropBox();
        float widthPt = cropBox == null ? 0f : cropBox.getWidth();
        float heightPt = cropBox == null ? 0f : cropBox.getHeight();
        if (widthPt <= 0f || heightPt <= 0f) {
            throw new SprigException("第 " + pageNumber + " 页尺寸无效，无法渲染");
        }
        double area = (double) widthPt * heightPt;
        double scale = Math.min(smallMath ? MATH_SCALE : MAX_SCALE, Math.sqrt(maxPixels / area));
        for (int attempt = 0; attempt < 16; attempt++) {
            long widthPx = Math.max(1L, (long) Math.floor(widthPt * scale));
            long heightPx = Math.max(1L, (long) Math.floor(heightPt * scale));
            if (widthPx * heightPx <= maxPixels) {
                break;
            }
            scale *= Math.sqrt((double) maxPixels / (widthPx * heightPx)) * 0.999;
        }
        BufferedImage image = renderer.renderImage(pageNumber - 1, (float) scale, ImageType.RGB);
        for (int attempt = 0; attempt < 3 && (long) image.getWidth() * image.getHeight() > maxPixels; attempt++) {
            long actualPixels = (long) image.getWidth() * image.getHeight();
            scale *= Math.sqrt((double) maxPixels / actualPixels) * 0.98;
            image = renderer.renderImage(pageNumber - 1, (float) scale, ImageType.RGB);
        }
        if ((long) image.getWidth() * image.getHeight() > maxPixels) {
            throw new SprigException("第 " + pageNumber + " 页渲染像素超过上限 " + maxPixels);
        }
        return new Rendered(encodePng(image), scale);
    }

    private static Png encodePng(BufferedImage image) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            if (!ImageIO.write(image, "png", buffer)) {
                throw new SprigException("当前运行环境缺少 PNG 编码器，无法输出渲染图片");
            }
        } catch (IOException ex) {
            throw new SprigException("PNG 编码失败：" + PdfFiles.friendly(ex), ex);
        }
        byte[] bytes = buffer.toByteArray();
        try {
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes));
            if (decoded == null || decoded.getWidth() != image.getWidth() || decoded.getHeight() != image.getHeight()) {
                throw new SprigException("PNG 编码校验失败：回读尺寸与渲染图不一致");
            }
        } catch (IOException ex) {
            throw new SprigException("PNG 编码校验失败：" + PdfFiles.friendly(ex), ex);
        }
        return new Png(bytes, image.getWidth(), image.getHeight());
    }

    private static String coverage(PdfPageRanges.PageRange range, int renderEnd, int pageCount, int planned,
                                   int rendered, int highestDpi) {
        if (range.first() > pageCount) {
            return "PDF 页面栅格化（PDFBox）：请求页码超出范围（共 " + pageCount + " 页），未返回图片；详见 missing";
        }
        String span = PdfPageRanges.format(range.first(), Math.max(range.first(), renderEnd));
        StringBuilder builder = new StringBuilder("PDF 页面栅格化（PDFBox）：物理页 ").append(span).append(" / 共 ")
                .append(pageCount).append(" 页；计划渲染 ").append(planned).append(" 张，实际返回 ").append(rendered)
                .append(" 张 PNG");
        if (highestDpi > 0) {
            builder.append("；最高约 ").append(highestDpi).append(" DPI（上限 ").append(MATH_DPI).append("）");
        }
        return builder.toString();
    }

    private static String note(List<Integer> scannedPages) {
        if (scannedPages.isEmpty()) {
            return BASE_NOTE;
        }
        return "第 " + join(scannedPages) + " 页无文字层，可能为扫描页；" + BASE_NOTE;
    }

    private static String join(List<Integer> pages) {
        StringBuilder builder = new StringBuilder();
        for (int index = 0; index < pages.size(); index++) {
            if (index > 0) {
                builder.append('、');
            }
            builder.append(pages.get(index));
        }
        return builder.toString();
    }

    private static String sizeText(int bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.ROOT, "%.2f MB", bytes / 1048576.0);
        }
        return Math.max(1, bytes / 1024) + " KB";
    }
}
