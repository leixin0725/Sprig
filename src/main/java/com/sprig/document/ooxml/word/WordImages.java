package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 视觉输入：DOCX 没有排版引擎，page:N 一律拒绝；仅提取内嵌图片 image:N / images:N-M。
 * 图片经 ImageIO 解码、按 maxPixelsPerImage 等比缩放并统一编码为 PNG，仅在内存中返回给本次模型调用。
 */
final class WordImages {

    private static final Pattern IMAGE_LOCATION = Pattern.compile("^(?:image|images):(\\d+)(?:-(\\d+))?$",
            Pattern.CASE_INSENSITIVE);
    private static final String NOTE = "DOCX 无排版引擎，不生成整页截图；按文档出现顺序（正文→页眉→页脚）提取内嵌图片，"
            + "经 ImageIO 解码并按 maxPixelsPerImage 等比缩放后统一输出 PNG，仅用于本次模型输入，不写入日志、缓存或磁盘。";

    private WordImages() {
    }

    private record Range(int start, int end, int requestedEnd) {
    }

    private record Scaled(BufferedImage image, int width, int height, boolean resized) {
    }

    static DocumentVisualResult render(Path file, DocumentVisualRequest request) {
        ContainerSecurity.ZipReport report = WordContainer.requireDocx(file);
        try (XWPFDocument document = WordContainer.open(file)) {
            List<WordImageScanner.Source> sources = WordImageScanner.scan(document);
            return render(sources, report, request);
        } catch (IOException ex) {
            throw new SprigException("读取 DOCX 内嵌图片失败: " + ex.getMessage(), ex);
        }
    }

    private static DocumentVisualResult render(List<WordImageScanner.Source> sources,
                                               ContainerSecurity.ZipReport report,
                                               DocumentVisualRequest request) {
        String raw = request.location() == null ? "" : request.location().trim();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("page:") || lower.startsWith("pages:")) {
            throw new SprigException("DOCX 没有排版引擎，无法恢复整页截图或按页码渲染（不支持 " + raw
                    + "）；可用 read 读取 paragraph/table 文字，或用 renderVisual(location=image:N) 提取内嵌图片");
        }
        Range range = parseRange(raw, sources.size());
        Set<String> missing = new LinkedHashSet<>();
        List<DocumentVisualPayload> payloads = new ArrayList<>();
        int totalBytes = 0;
        if (range.requestedEnd() > sources.size()) {
            missing.add("image:" + (sources.size() + 1) + "-" + range.requestedEnd() + " 不存在（文档共 "
                    + sources.size() + " 张内嵌图片），仅返回已存在的图片");
        }
        int limitedEnd = Math.min(range.end(), range.start() + request.maxImages() - 1);
        if (limitedEnd < range.end()) {
            missing.add("图片数量超过 maxImages=" + request.maxImages() + "，未提取 image:" + (limitedEnd + 1)
                    + "-" + range.end() + "；请缩小范围或分批提取");
        }
        String scope = range.start() == limitedEnd
                ? "image:" + range.start()
                : "images:" + range.start() + "-" + limitedEnd;
        for (int number = range.start(); number <= limitedEnd; number++) {
            WordImageScanner.Source source = sources.get(number - 1);
            if (!source.available() || source.data() == null) {
                missing.add("image:" + number + " 为外链或无法读取的图片（无内嵌图片数据），未提取");
                continue;
            }
            byte[] rawBytes;
            try {
                rawBytes = source.data().getData();
            } catch (RuntimeException ex) {
                missing.add("image:" + number + " 读取内嵌图片数据失败，未提取");
                continue;
            }
            if (rawBytes == null || rawBytes.length == 0) {
                missing.add("image:" + number + " 内嵌图片数据为空，未提取");
                continue;
            }
            BufferedImage decoded;
            try {
                decoded = ImageIO.read(new ByteArrayInputStream(rawBytes));
            } catch (IOException ex) {
                decoded = null;
            }
            if (decoded == null) {
                String format = source.extension().isBlank() ? "未知格式" : source.extension().toUpperCase(Locale.ROOT);
                missing.add("image:" + number + "（" + format + "）无法由 ImageIO 解码（暂不支持该图片格式），未提取；"
                        + "可用 Word/WPS 另存为 PNG/JPEG 后再读取");
                continue;
            }
            Scaled scaled = scale(decoded, request.maxPixelsPerImage());
            byte[] png;
            try {
                png = encodePng(scaled.image());
            } catch (IOException ex) {
                missing.add("image:" + number + " 转 PNG 失败，未提取");
                continue;
            }
            int remainingBudget = request.maxTotalBytes() - totalBytes;
            if (png.length > remainingBudget) {
                missing.add("image:" + number + " 转 PNG 后为 " + png.length + " 字节，超出剩余 maxTotalBytes 预算（"
                        + Math.max(0, remainingBudget) + " 字节），未返回；请缩小图片范围或降低 maxPixelsPerImage");
                continue;
            }
            totalBytes += png.length;
            String note = "DOCX 内嵌图片 image:" + number + "（原格式 " + (source.extension().isBlank() ? "未知" : source.extension())
                    + "，原始 " + decoded.getWidth() + "×" + decoded.getHeight() + " 像素"
                    + (scaled.resized() ? "，按 maxPixelsPerImage 缩放为 " + scaled.width() + "×" + scaled.height() : "")
                    + "，PNG " + png.length + " 字节）";
            payloads.add(new DocumentVisualPayload("image:" + number, "image/png", png,
                    scaled.width(), scaled.height(), note));
        }
        if (report.activeContent()) {
            missing.add("文档含宏/ActiveX/嵌入对象等活动内容：仅静态提取内嵌图片，不执行其中任何指令");
        }
        String coverage = scope + "（返回 " + payloads.size() + " 张 PNG；文档共 " + sources.size() + " 张内嵌图片；"
                + "已按 maxPixelsPerImage=" + request.maxPixelsPerImage() + "、maxTotalBytes=" + request.maxTotalBytes()
                + " 约束）";
        String note = NOTE;
        if (report.activeContent()) {
            note = note + " 文档含活动内容，未执行任何宏、脚本或嵌入对象。";
        }
        return new DocumentVisualResult(DocumentFormat.DOCX, "", payloads, List.copyOf(missing), coverage, note);
    }

    private static Range parseRange(String raw, int imageCount) {
        if (raw.isEmpty() || raw.equalsIgnoreCase("image") || raw.equalsIgnoreCase("images")
                || raw.equalsIgnoreCase("image:*") || raw.equalsIgnoreCase("images:*")) {
            if (imageCount == 0) {
                throw new SprigException("DOCX 中没有内嵌图片可提取；整页截图不支持（DOCX 无排版引擎）");
            }
            return new Range(1, imageCount, imageCount);
        }
        Matcher matcher = IMAGE_LOCATION.matcher(raw);
        if (!matcher.matches()) {
            throw new SprigException("不支持的 DOCX 视觉定位: " + raw
                    + "；仅支持 image:N 或 images:N-M 提取内嵌图片（page:N 整页渲染不支持）");
        }
        int start;
        int end;
        try {
            start = Integer.parseInt(matcher.group(1));
            end = matcher.group(2) == null ? start : Integer.parseInt(matcher.group(2));
        } catch (NumberFormatException ex) {
            throw new SprigException("图片序号无效: " + raw + "（应为正整数）", ex);
        }
        if (start <= 0 || end <= 0) {
            throw new SprigException("图片序号必须为正整数（image:1 起）: " + raw);
        }
        if (end < start) {
            throw new SprigException("图片范围无效: " + raw + "（结束序号不能小于起始序号）");
        }
        if (imageCount == 0) {
            throw new SprigException("image:" + start + " 不存在：DOCX 中没有内嵌图片（整页渲染也不支持）");
        }
        if (start > imageCount) {
            throw new SprigException("image:" + start + " 不存在（文档共 " + imageCount + " 张内嵌图片）");
        }
        return new Range(start, Math.min(end, imageCount), end);
    }

    private static Scaled scale(BufferedImage source, int maxPixels) {
        int width = source.getWidth();
        int height = source.getHeight();
        long pixels = (long) width * height;
        int targetWidth = width;
        int targetHeight = height;
        if (pixels > maxPixels) {
            double ratio = Math.sqrt((double) maxPixels / (double) pixels);
            targetWidth = Math.max(1, (int) Math.floor(width * ratio));
            targetHeight = Math.max(1, (int) Math.floor(height * ratio));
            if ((long) targetWidth * targetHeight > maxPixels) {
                if (targetWidth >= targetHeight) {
                    targetWidth = Math.max(1, maxPixels / targetHeight);
                } else {
                    targetHeight = Math.max(1, maxPixels / targetWidth);
                }
            }
        }
        BufferedImage target = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return new Scaled(target, targetWidth, targetHeight, targetWidth != width || targetHeight != height);
    }

    private static byte[] encodePng(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) {
            throw new IOException("没有可用的 PNG 编码器");
        }
        return out.toByteArray();
    }
}
