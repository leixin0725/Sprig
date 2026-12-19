package com.sprig.document.image;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.Map;

/** 图片变换写回：crop→rotate→resize 参数校验、首帧处理、PNG/JPEG 编码与重开核对；全程内存流。 */
final class ImageMutator {

    private static final int MAX_VISUAL_DIMENSION = 40_000;

    private ImageMutator() {
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        if (source == null) {
            throw new SprigException("图片不支持新建，请先导入或生成图片后再执行变换");
        }
        if (format == null || !ImageAdapter.SUPPORTED.contains(format)) {
            throw new SprigException("ImageAdapter 仅支持 PNG/JPEG/GIF/BMP/WebP 图片");
        }
        TransformSpec spec = parseTransform(request);
        DocumentFormat targetFormat = targetFormat(request);
        byte[] sourceBytes = ImageAdapter.readImageBytes(source, format);
        ImageSupport.Decoded decoded = ImageSupport.decodeFrame(sourceBytes, 0);
        ImageAdapter.requireActualFormat(format, decoded.format());
        BufferedImage image = decoded.image();
        boolean sourceAlpha = image.getColorModel().hasAlpha();
        boolean pngAlpha = sourceAlpha && targetFormat == DocumentFormat.PNG;
        List<String> warnings = new ArrayList<>();
        List<String> ops = new ArrayList<>();
        if (decoded.frames() > 1) {
            warnings.add("源为 " + decoded.frames() + " 帧动图，仅处理首帧，动画未保留（输出为单帧静态图）");
        }
        if (decoded.exifOrientation() > 1) {
            warnings.add("源图带 EXIF 方向 " + decoded.exifOrientation()
                    + "；已先按方向校正宽高与像素再执行变换，输出不保留 EXIF 方向标记");
        }
        try {
            image = applyCrop(image, spec, pngAlpha, ops);
            image = applyRotate(image, spec, pngAlpha, ops);
            image = applyResize(image, spec, pngAlpha, ops, warnings);
            if (ops.isEmpty()) {
                ops.add("按目标扩展名重新编码转存");
            }
            image = ImageTransforms.convertType(image, pngAlpha);
            if (targetFormat == DocumentFormat.JPEG) {
                warnings.add("JPEG 为有损输出（质量约 0.9，可能产生压缩痕迹）");
                if (sourceAlpha) {
                    warnings.add("JPEG 不支持透明通道，透明/半透明区域已合成白色背景");
                }
            }
            int expectedWidth = image.getWidth();
            int expectedHeight = image.getHeight();
            byte[] output = targetFormat == DocumentFormat.PNG
                    ? ImageSupport.encodePng(image) : ImageSupport.encodeJpeg(image, ImageSupport.JPEG_QUALITY);
            Files.write(tempOutput, output);
            verifyOutput(tempOutput, targetFormat, expectedWidth, expectedHeight);
            verifySourceUnchanged(source, sourceBytes);
            List<String> invariants = invariants(source, tempOutput, targetFormat, expectedWidth, expectedHeight,
                    sourceBytes, request);
            String summary = summary(request, format, decoded, targetFormat, expectedWidth, expectedHeight, ops, sourceAlpha);
            return new DocumentMutationDraft(summary, warnings, invariants);
        } catch (IOException ex) {
            throw new SprigException("写入图片临时文件失败: " + ImageSupport.message(ex), ex);
        }
    }


    // ---------------------------------------------------------------- 变换参数与校验

    private record Crop(int x, int y, int width, int height) {
    }

    private record TransformSpec(Crop crop, Integer width, Integer height, Integer rotate, boolean convertOnly) {
    }

    private static TransformSpec parseTransform(DocumentMutationRequest request) {
        String operation = request.operation().trim().toLowerCase(Locale.ROOT);
        boolean convert = "convert".equals(operation);
        if (!convert && !Set.of("transform", "crop", "resize", "rotate").contains(operation)) {
            throw new SprigException("ImageAdapter 仅支持 transform/crop/resize/rotate/convert 操作，不支持: " + request.operation());
        }
        Map<String, String> values = request.values();
        for (String key : values.keySet()) {
            if (!Set.of("crop", "width", "height", "rotate").contains(key)) {
                throw new SprigException("不支持的图片变换参数: " + key + "（支持 crop、width、height、rotate）");
            }
        }
        if (convert) {
            if (!values.isEmpty()) {
                throw new SprigException("convert 仅按目标扩展名转存，不接受 crop/width/height/rotate 参数；需要变换请使用 transform");
            }
            return new TransformSpec(null, null, null, null, true);
        }
        if (values.isEmpty()) {
            throw new SprigException("transform 至少需要 crop、width、height、rotate 之一；仅按扩展名转存请使用 convert");
        }
        if ("crop".equals(operation) && !values.containsKey("crop")) {
            throw new SprigException("crop 操作必须提供 values.crop=\"x,y,w,h\"");
        }
        if ("resize".equals(operation) && !values.containsKey("width") && !values.containsKey("height")) {
            throw new SprigException("resize 操作必须提供 values.width 或 values.height");
        }
        if ("rotate".equals(operation) && !values.containsKey("rotate")) {
            throw new SprigException("rotate 操作必须提供 values.rotate=90|180|270");
        }
        Crop crop = values.containsKey("crop") ? parseCrop(values.get("crop")) : null;
        Integer width = values.containsKey("width") ? parseDimension("width", values.get("width")) : null;
        Integer height = values.containsKey("height") ? parseDimension("height", values.get("height")) : null;
        Integer rotate = values.containsKey("rotate") ? parseRotate(values.get("rotate")) : null;
        return new TransformSpec(crop, width, height, rotate, false);
    }

    private static Crop parseCrop(String raw) {
        if (raw == null) {
            throw new SprigException("crop 参数格式应为 \"x,y,w,h\"（4 个非负整数，w/h 为正）");
        }
        String[] parts = raw.split(",", -1);
        if (parts.length != 4) {
            throw new SprigException("crop 参数格式应为 \"x,y,w,h\"（例如 \"10,10,200,100\"）: " + raw);
        }
        int[] values = new int[4];
        for (int i = 0; i < 4; i++) {
            try {
                values[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException ex) {
                throw new SprigException("crop 参数必须是整数 \"x,y,w,h\": " + raw, ex);
            }
        }
        if (values[0] < 0 || values[1] < 0 || values[2] <= 0 || values[3] <= 0) {
            throw new SprigException("crop 参数非法: " + raw + "（x、y 不能为负，w、h 必须为正）");
        }
        return new Crop(values[0], values[1], values[2], values[3]);
    }

    private static int parseDimension(String name, String raw) {
        try {
            int value = Integer.parseInt(raw == null ? "" : raw.trim());
            if (value <= 0) {
                throw new SprigException(name + " 必须是正整数: " + raw);
            }
            if (value > MAX_VISUAL_DIMENSION) {
                throw new SprigException(name + " 超过单边 " + MAX_VISUAL_DIMENSION + " 像素上限: " + raw);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new SprigException(name + " 必须是正整数: " + raw, ex);
        }
    }

    private static Integer parseRotate(String raw) {
        try {
            int value = Integer.parseInt(raw == null ? "" : raw.trim());
            if (value != 90 && value != 180 && value != 270) {
                throw new SprigException("rotate 仅支持 90、180、270（顺时针角度）: " + raw);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new SprigException("rotate 仅支持 90、180、270（顺时针角度）: " + raw, ex);
        }
    }

    private static DocumentFormat targetFormat(DocumentMutationRequest request) {
        String effective = request.effectiveTarget();
        DocumentFormat target;
        try {
            target = DocumentFormat.fromFileName(effective).orElse(null);
        } catch (RuntimeException ex) {
            target = null;
        }
        if (request.targetPath().isBlank() && (target == DocumentFormat.GIF || target == DocumentFormat.BMP
                || target == DocumentFormat.WEBP)) {
            throw new SprigException("GIF/BMP/WebP 图片不支持同格式写回，请指定 PNG/JPEG 输出路径（targetPath 以 .png/.jpg/.jpeg 结尾）");
        }
        if (target != DocumentFormat.PNG && target != DocumentFormat.JPEG) {
            throw new SprigException("图片仅支持输出 PNG 或 JPEG；目标路径扩展名需为 .png/.jpg/.jpeg: " + effective);
        }
        return target;
    }

    private static BufferedImage applyCrop(BufferedImage image, TransformSpec spec, boolean alpha,
                                           List<String> ops) {
        Crop crop = spec.crop();
        if (crop == null) {
            return image;
        }
        if ((long) crop.x() + crop.width() > image.getWidth() || (long) crop.y() + crop.height() > image.getHeight()) {
            throw new SprigException("裁剪区域 x=" + crop.x() + ",y=" + crop.y() + ",w=" + crop.width() + ",h=" + crop.height()
                    + " 超出源图范围 " + image.getWidth() + "×" + image.getHeight() + "（裁前尺寸）");
        }
        ops.add("裁剪 x=" + crop.x() + ",y=" + crop.y() + ",w=" + crop.width() + ",h=" + crop.height());
        return ImageTransforms.crop(image, crop.x(), crop.y(), crop.width(), crop.height(), alpha);
    }

    private static BufferedImage applyRotate(BufferedImage image, TransformSpec spec, boolean alpha, List<String> ops) {
        if (spec.rotate() == null) {
            return image;
        }
        ops.add("顺时针旋转 " + spec.rotate() + "°");
        return ImageTransforms.rotateClockwise(image, spec.rotate(), alpha);
    }

    private static BufferedImage applyResize(BufferedImage image, TransformSpec spec, boolean alpha,
                                             List<String> ops, List<String> warnings) {
        if (spec.width() == null && spec.height() == null) {
            return image;
        }
        int currentWidth = image.getWidth();
        int currentHeight = image.getHeight();
        int targetWidth;
        int targetHeight;
        if (spec.width() != null && spec.height() != null) {
            targetWidth = spec.width();
            targetHeight = spec.height();
        } else if (spec.width() != null) {
            targetWidth = spec.width();
            targetHeight = (int) Math.max(1, Math.round((double) currentHeight * targetWidth / currentWidth));
        } else {
            targetHeight = spec.height();
            targetWidth = (int) Math.max(1, Math.round((double) currentWidth * targetHeight / currentHeight));
        }
        long outputPixels = (long) targetWidth * targetHeight;
        if (outputPixels > ImageSupport.MAX_OUTPUT_PIXELS) {
            throw new SprigException("输出像素 " + targetWidth + "×" + targetHeight + "=" + outputPixels + " 超过 "
                    + (ImageSupport.MAX_OUTPUT_PIXELS / 1_000_000) + "MP 上限，已拒绝");
        }
        if ((long) targetWidth * targetHeight > (long) currentWidth * currentHeight) {
            warnings.add("输出尺寸 " + targetWidth + "×" + targetHeight + " 大于输入 " + currentWidth + "×" + currentHeight
                    + "（放大），画面可能变模糊");
        }
        ops.add("缩放至 " + targetWidth + "×" + targetHeight);
        if (targetWidth == currentWidth && targetHeight == currentHeight) {
            return image;
        }
        return ImageTransforms.resize(image, targetWidth, targetHeight, alpha);
    }

    private static void verifyOutput(Path tempOutput, DocumentFormat targetFormat, int expectedWidth, int expectedHeight)
            throws IOException {
        byte[] readBack = Files.readAllBytes(tempOutput);
        if (readBack.length == 0) {
            throw new SprigException("变换后的图片为空，已中止写入");
        }
        ImageSupport.Info info;
        try {
            info = ImageSupport.inspect(readBack);
        } catch (SprigException ex) {
            throw new SprigException("输出图片无法重新解码，已中止写入: " + ex.getMessage(), ex);
        }
        String expectedName = ImageAdapter.readerFormatName(targetFormat);
        if (!expectedName.equals(info.format())) {
            throw new SprigException("输出图片格式校验失败：期望 " + expectedName + "，实际 " + info.format());
        }
        if (info.width() != expectedWidth || info.height() != expectedHeight) {
            throw new SprigException("输出图片尺寸校验失败：期望 " + expectedWidth + "×" + expectedHeight + "，实际 "
                    + info.width() + "×" + info.height());
        }
        if (info.frames() != 1) {
            throw new SprigException("输出图片应为单帧静态图，实际为 " + info.frames() + " 帧");
        }
    }

    private static void verifySourceUnchanged(Path source, byte[] before) throws IOException {
        byte[] after = Files.readAllBytes(source);
        if (!Arrays.equals(before, after)) {
            throw new SprigException("源图片在变换期间被其他程序修改，已中止写入");
        }
    }

    private static List<String> invariants(Path source, Path tempOutput, DocumentFormat targetFormat,
                                           int width, int height, byte[] sourceBytes, DocumentMutationRequest request) {
        List<String> invariants = new ArrayList<>();
        invariants.add("输出格式为 " + targetFormat.label() + "，扩展名与内容一致，可完整解码");
        invariants.add("输出尺寸为 " + width + "×" + height + "，与裁剪→旋转→缩放的预期一致");
        invariants.add("输出仅 1 帧（静态 PNG/JPEG；不保留动画与 EXIF 方向标记）");
        invariants.add("源文件在变换期间字节未改动（SHA-256 " + shortDigest(sourceBytes) + "）");
        invariants.add(request.targetPath().isBlank() ? "仅写入临时输出，原位替换由服务层原子提交"
                : "仅写入临时输出，另存目标 " + request.targetPath() + " 由服务层提交");
        return invariants;
    }

    private static String summary(DocumentMutationRequest request, DocumentFormat sourceFormat,
                                  ImageSupport.Decoded decoded, DocumentFormat targetFormat,
                                  int width, int height, List<String> ops, boolean sourceAlpha) {
        String destination = request.targetPath().isBlank()
                ? "原位写回 " + request.path() : "另存为 " + request.targetPath();
        StringBuilder summary = new StringBuilder();
        summary.append("已对图片执行变换：").append(String.join(" → ", ops)).append("；");
        summary.append("源 ").append(decoded.image().getWidth()).append('×').append(decoded.image().getHeight())
                .append(' ').append(sourceFormat.name()).append("（").append(decoded.frames()).append(" 帧）→ 输出 ")
                .append(width).append('×').append(height).append(' ').append(targetFormat.name())
                .append("（单帧静态）；").append(destination);
        if (targetFormat == DocumentFormat.JPEG && sourceAlpha) {
            summary.append("；透明区域已铺白底");
        }
        return summary.toString();
    }

    private static String shortDigest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 12);
        } catch (NoSuchAlgorithmException ex) {
            return "(不可用)";
        }
    }

}
