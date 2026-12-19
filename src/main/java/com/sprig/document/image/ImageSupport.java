package com.sprig.document.image;

import com.sprig.application.SprigException;
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.spi.IIORegistry;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;

/**
 * 图片编解码公共能力：ImageIO + 显式 WebP SPI，全程内存流（不使用磁盘缓存），统一像素/字节上限与 EXIF 方向。
 * 仅用于本地图片输入；不写日志、不持久化图片字节。
 */
public final class ImageSupport {

    public static final long MAX_DECODE_PIXELS = 64_000_000L;
    public static final long MAX_OUTPUT_PIXELS = 40_000_000L;
    public static final int MAX_INPUT_BYTES = 64 * 1024 * 1024;
    public static final float JPEG_QUALITY = 0.9f;
    private static final int MAX_VISUAL_ENCODE_ATTEMPTS = 10;

    static {
        // 首次使用时扫描 ServiceLoader 插件；若类路径扫描未登记 WebP，则显式注册 TwelveMonkeys SPI。
        ImageIO.scanForPlugins();
        if (!ImageIO.getImageReadersByFormatName("webp").hasNext()) {
            try {
                IIORegistry.getDefaultInstance().registerServiceProvider(new WebPImageReaderSpi());
            } catch (RuntimeException ex) {
                // 后续 getImageReaders 会给出缺少 WebP 解码器的可执行错误。
            }
        }
    }

    private ImageSupport() {
    }

    /** 图片元数据（宽度/高度为已按 EXIF 方向校正后的展示尺寸）。 */
    public record Info(
            String format,
            int width,
            int height,
            int frames,
            boolean animated,
            boolean hasAlpha,
            int exifOrientation,
            int storedWidth,
            int storedHeight
    ) {
    }

    /** 已解码的一帧；image 已应用 EXIF 方向。 */
    public record Decoded(
            BufferedImage image,
            String format,
            int frames,
            int frameIndex,
            int exifOrientation,
            int storedWidth,
            int storedHeight
    ) {
    }

    /** 供视觉模型输入的 PNG 结果。 */
    public record Visual(
            byte[] data,
            int width,
            int height,
            int sourceWidth,
            int sourceHeight,
            int sourceFrames,
            int frameIndex,
            String sourceFormat,
            int exifOrientation,
            boolean scaled
    ) {
        public Visual {
            data = data == null ? new byte[0] : data.clone();
        }

        @Override
        public byte[] data() {
            return data.clone();
        }
    }

    /** 完整校验并探测：实际解码首帧、读取帧数与透明通道；坏图、超像素或未知格式抛出 SprigException。 */
    public static Info inspect(byte[] bytes) {
        Decoded decoded = decodeFrame(bytes, 0);
        BufferedImage image = decoded.image();
        boolean alpha = image.getColorModel().hasAlpha();
        return new Info(decoded.format(), image.getWidth(), image.getHeight(), decoded.frames(),
                decoded.frames() > 1, alpha, decoded.exifOrientation(), decoded.storedWidth(), decoded.storedHeight());
    }

    /** 仅读图片头，返回未经 EXIF 方向校正的存储尺寸；无法识别或超过 64MP 返回 null，不抛异常。 */
    public static int[] imageSize(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try (ImageInputStream input = memoryInput(bytes)) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                // TwelveMonkeys WebP 的 getNumImages(true) 需要可回退的输入流；内存流支持 seek，故 seekForwardOnly=false。
                reader.setInput(input, false, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_DECODE_PIXELS) {
                    return null;
                }
                return new int[]{width, height};
            } finally {
                reader.dispose();
            }
        } catch (Exception ex) {
            return null;
        }
    }

    /** 解码指定帧（0 起）：校验字节、像素、帧号并应用 JPEG EXIF 方向；全程内存流。 */
    public static Decoded decodeFrame(byte[] bytes, int frameIndex) {
        if (bytes == null || bytes.length == 0) {
            throw new SprigException("图片内容为空，无法识别");
        }
        if (bytes.length > MAX_INPUT_BYTES) {
            throw new SprigException("图片文件超过 " + (MAX_INPUT_BYTES / 1024 / 1024) + " MiB 上限，已拒绝解码");
        }
        if (frameIndex < 0) {
            throw new SprigException("帧序号必须从 1 开始");
        }
        try (ImageInputStream input = memoryInput(bytes)) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new SprigException("无法识别图片内容：不是受支持的 PNG/JPEG/GIF/BMP/WebP 图片，或文件已损坏");
            }
            ImageReader reader = readers.next();
            try {
                String format = normalizeFormat(reader.getFormatName());
                // TwelveMonkeys WebP 的 getNumImages(true) 需要可回退的输入流；内存流支持 seek，故 seekForwardOnly=false。
                reader.setInput(input, false, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0) {
                    throw new SprigException("图片尺寸非法（" + width + "×" + height + "），文件可能已损坏");
                }
                if ((long) width * height > MAX_DECODE_PIXELS) {
                    throw new SprigException("图片像素数 " + width + "×" + height + " 超过 "
                            + (MAX_DECODE_PIXELS / 1_000_000) + "MP 解码上限，已拒绝解码");
                }
                int frames;
                try {
                    frames = Math.max(1, reader.getNumImages(true));
                } catch (Exception ex) {
                    throw new SprigException("无法读取图片帧信息（文件可能已损坏）: " + message(ex), ex);
                }
                if (frameIndex >= frames) {
                    throw new SprigException("图片只有 " + frames + " 帧，无法读取第 " + (frameIndex + 1) + " 帧");
                }
                BufferedImage raw;
                try {
                    raw = reader.read(frameIndex, null);
                } catch (Exception ex) {
                    throw new SprigException("图片已损坏或无法解码第 " + (frameIndex + 1) + " 帧: " + message(ex), ex);
                }
                if (raw == null) {
                    throw new SprigException("图片第 " + (frameIndex + 1) + " 帧解码结果为空，文件可能已损坏");
                }
                int orientation = "jpeg".equals(format) ? ExifOrientation.readJpeg(bytes) : 1;
                BufferedImage upright = ExifOrientation.apply(raw, orientation);
                if ((long) upright.getWidth() * upright.getHeight() > MAX_DECODE_PIXELS) {
                    throw new SprigException("图片解码后像素数超过 " + (MAX_DECODE_PIXELS / 1_000_000) + "MP 上限，已拒绝");
                }
                return new Decoded(upright, format, frames, frameIndex, orientation, raw.getWidth(), raw.getHeight());
            } finally {
                reader.dispose();
            }
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("读取图片数据失败（文件可能已损坏）: " + message(ex), ex);
        }
    }

    public static byte[] encodePng(BufferedImage image) {
        return encode(image, "png", false);
    }

    public static byte[] encodeJpeg(BufferedImage image, float quality) {
        if (image.getColorModel().hasAlpha()) {
            throw new IllegalArgumentException("JPEG 编码前必须先合成不透明背景");
        }
        return encode(image, "jpeg", true, quality);
    }

    /** 解码指定帧、按 EXIF 校正、缩放到 maxPixelsPerImage 之内并转 PNG，保证字节数不超过 maxTotalBytes。 */
    public static Visual renderForModel(byte[] bytes, int frameIndex, int maxPixelsPerImage, int maxTotalBytes) {
        Decoded decoded = decodeFrame(bytes, frameIndex);
        BufferedImage image = decoded.image();
        int sourceWidth = image.getWidth();
        int sourceHeight = image.getHeight();
        boolean scaled = false;
        long pixels = (long) sourceWidth * sourceHeight;
        if (pixels > maxPixelsPerImage) {
            image = ImageTransforms.resizeToFit(image, maxPixelsPerImage);
            scaled = true;
        }
        byte[] png = encodePng(image);
        int attempts = 0;
        while (png.length > maxTotalBytes && attempts < MAX_VISUAL_ENCODE_ATTEMPTS) {
            attempts++;
            double ratio = Math.sqrt((double) maxTotalBytes / png.length) * 0.92;
            int nextWidth = Math.max(1, (int) Math.floor(image.getWidth() * ratio));
            int nextHeight = Math.max(1, (int) Math.floor(image.getHeight() * ratio));
            if (nextWidth == image.getWidth() && nextHeight == image.getHeight()) {
                nextWidth = Math.max(1, image.getWidth() - 1);
                nextHeight = Math.max(1, image.getHeight() - 1);
            }
            image = ImageTransforms.resize(image, nextWidth, nextHeight, image.getColorModel().hasAlpha());
            scaled = true;
            png = encodePng(image);
        }
        if (png.length > maxTotalBytes) {
            throw new SprigException("图片转换为 PNG 后仍超过 " + maxTotalBytes + " 字节总上限（当前 "
                    + png.length + " 字节），已放弃输出；请降低像素或拆分图片");
        }
        return new Visual(png, image.getWidth(), image.getHeight(), sourceWidth, sourceHeight,
                decoded.frames(), frameIndex, decoded.format(), decoded.exifOrientation(), scaled);
    }

    static String normalizeFormat(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return "jpg".equals(lower) ? "jpeg" : lower;
    }

    private static ImageInputStream memoryInput(byte[] bytes) {
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
    }

    private static byte[] encode(BufferedImage image, String format, boolean jpeg) {
        return encode(image, format, jpeg, jpeg ? JPEG_QUALITY : 1.0f);
    }

    private static byte[] encode(BufferedImage image, String format, boolean jpeg, float quality) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName(format);
        if (!writers.hasNext()) {
            throw new SprigException("当前运行环境缺少 " + format.toUpperCase(Locale.ROOT) + " 图片编码器，无法写出");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(output)) {
            writer.setOutput(stream);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (jpeg) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0.1f, Math.min(1.0f, quality)));
            }
            writer.write(null, new IIOImage(image, null, null), param);
            stream.flush();
        } catch (IOException ex) {
            throw new SprigException("图片编码失败（" + format.toUpperCase(Locale.ROOT) + "）: " + message(ex), ex);
        } finally {
            writer.dispose();
        }
        return output.toByteArray();
    }

    static String message(Throwable throwable) {
        String text = throwable.getMessage();
        return text == null || text.isBlank() ? throwable.getClass().getSimpleName() : text;
    }
}
