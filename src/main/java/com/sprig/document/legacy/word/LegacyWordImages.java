package com.sprig.document.legacy.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.model.PicturesTable;
import org.apache.poi.hwpf.usermodel.Picture;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旧版 DOC 视觉输入：无排版引擎，page:N 一律拒绝；仅当 HWPF PicturesTable 能稳定取出内嵌图片数据时支持 image:N / images:N-M。
 * 取不到或无法由 ImageIO 解码（如 WMF/EMF）的图片列入 missing，绝不伪造成功。
 */
final class LegacyWordImages {

    private static final Pattern IMAGE_LOCATION = Pattern.compile("^(?:image|images):(\\d+)(?:-(\\d+))?$",
            Pattern.CASE_INSENSITIVE);
    private static final String NOTE = "旧版 DOC 无排版引擎，不生成整页截图；通过 HWPF PicturesTable 提取内嵌图片"
            + "（编号按 HWPF 返回顺序），经 ImageIO 解码并按 maxPixelsPerImage 等比缩放后统一输出 PNG，"
            + "仅用于本次模型输入，不写入日志、缓存或磁盘。";

    private LegacyWordImages() {
    }

    private record Range(int start, int end, int requestedEnd) {
    }

    private record Scaled(BufferedImage image, int width, int height, boolean resized) {
    }

    static DocumentVisualResult render(Path file, DocumentVisualRequest request) {
        LegacyWordContent content = LegacyWordContentReader.read(file);
        String raw = request.location() == null ? "" : request.location().trim();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.startsWith("page:") || lower.startsWith("pages:")) {
            throw new SprigException("旧版 DOC 没有排版引擎，无法恢复整页截图或按页码渲染（不支持 " + raw
                    + "）；可用 read 读取 paragraph 文字，或用 renderVisual(location=image:N) 尝试提取内嵌图片");
        }
        List<Picture> pictures = loadPictures(file);
        Range range = parseRange(raw, pictures.size());
        Set<String> missing = new LinkedHashSet<>();
        List<DocumentVisualPayload> payloads = new ArrayList<>();
        int totalBytes = 0;
        if (range.requestedEnd() > pictures.size()) {
            missing.add("image:" + (pictures.size() + 1) + "-" + range.requestedEnd() + " 不存在（HWPF 共识别 "
                    + pictures.size() + " 张内嵌图片），仅返回已存在的图片");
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
            Picture picture = pictures.get(number - 1);
            byte[] rawBytes;
            try {
                rawBytes = picture.getContent();
            } catch (RuntimeException ex) {
                rawBytes = null;
            }
            if (rawBytes == null || rawBytes.length == 0) {
                missing.add("image:" + number + " 由 HWPF 识别但无法读取图片数据，未提取");
                continue;
            }
            BufferedImage decoded;
            try {
                decoded = ImageIO.read(new ByteArrayInputStream(rawBytes));
            } catch (IOException ex) {
                decoded = null;
            }
            if (decoded == null) {
                String format = extension(picture);
                missing.add("image:" + number + "（" + format + "）无法由 ImageIO 解码（旧版 DOC 常见 WMF/EMF 等格式暂不支持），"
                        + "未提取；请在 Word/WPS 中另存为 PNG/JPEG 后再读取");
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
            String note = "旧版 DOC 内嵌图片 image:" + number + "（" + extension(picture) + "，原始 "
                    + decoded.getWidth() + "×" + decoded.getHeight() + " 像素"
                    + (scaled.resized() ? "，按 maxPixelsPerImage 缩放为 " + scaled.width() + "×" + scaled.height() : "")
                    + "，PNG " + png.length + " 字节）";
            payloads.add(new DocumentVisualPayload("image:" + number, "image/png", png,
                    scaled.width(), scaled.height(), note));
        }
        if (content.activeContent()) {
            missing.add("文档含宏或活动内容：仅静态提取内嵌图片，不执行其中任何宏、脚本或嵌入对象");
        }
        String coverage = scope + "（返回 " + payloads.size() + " 张 PNG；HWPF 共识别 " + pictures.size() + " 张内嵌图片；"
                + "已按 maxPixelsPerImage=" + request.maxPixelsPerImage() + "、maxTotalBytes=" + request.maxTotalBytes()
                + " 约束）";
        String note = NOTE;
        if (content.activeContent()) {
            note = note + " 文档含活动内容，未执行任何宏、脚本或嵌入对象。";
        }
        return new DocumentVisualResult(DocumentFormat.DOC, "", payloads, List.copyOf(missing), coverage, note);
    }

    private static List<Picture> loadPictures(Path file) {
        try (InputStream in = Files.newInputStream(file); HWPFDocument document = new HWPFDocument(in)) {
            PicturesTable table = document.getPicturesTable();
            if (table == null) {
                return List.of();
            }
            List<Picture> pictures = table.getAllPictures();
            return pictures == null ? List.of() : List.copyOf(pictures);
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            throw new SprigException("读取旧版 DOC 内嵌图片失败: " + (ex.getMessage() == null
                    ? ex.getClass().getSimpleName() : ex.getMessage()), ex);
        }
    }

    private static Range parseRange(String raw, int imageCount) {
        if (raw.isEmpty() || raw.equalsIgnoreCase("image") || raw.equalsIgnoreCase("images")
                || raw.equalsIgnoreCase("image:*") || raw.equalsIgnoreCase("images:*")) {
            if (imageCount == 0) {
                throw new SprigException("旧版 DOC 中没有可提取的内嵌图片（HWPF 未识别到图片，或图片无法提取）；整页截图不支持");
            }
            return new Range(1, imageCount, imageCount);
        }
        Matcher matcher = IMAGE_LOCATION.matcher(raw);
        if (!matcher.matches()) {
            throw new SprigException("不支持的旧版 DOC 视觉定位: " + raw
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
            throw new SprigException("image:" + start + " 不存在：旧版 DOC 中没有可提取的内嵌图片（整页渲染也不支持）");
        }
        if (start > imageCount) {
            throw new SprigException("image:" + start + " 不存在（HWPF 共识别 " + imageCount + " 张内嵌图片）");
        }
        return new Range(start, Math.min(end, imageCount), end);
    }

    private static String extension(Picture picture) {
        String extension = "";
        try {
            extension = String.valueOf(picture.suggestFileExtension());
        } catch (RuntimeException ex) {
            extension = "";
        }
        return extension.isBlank() ? "未知格式" : extension.toUpperCase(Locale.ROOT);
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
