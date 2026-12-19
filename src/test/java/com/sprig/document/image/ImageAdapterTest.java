package com.sprig.document.image;

import com.sprig.application.SprigException;
import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import javax.imageio.spi.ImageReaderSpi;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ImageAdapter：真实解码格式校验、WebP SPI、动图首帧、EXIF 方向、裁剪/旋转/缩放/转存与视觉字节上限。 */
class ImageAdapterTest {

    private static final ImageAdapter ADAPTER = new ImageAdapter();

    private static DocumentMutationRequest transform(String path, String targetPath, String operation, Map<String, String> values) {
        return new DocumentMutationRequest(path, operation, "", "", null, null, values,
                List.of(), List.of(), List.of(), targetPath == null ? "" : targetPath, BackupMode.AUTO, false);
    }

    private static String error(org.junit.jupiter.api.function.Executable executable) {
        SprigException exception = assertThrows(SprigException.class, executable);
        assertNotNull(exception.getMessage());
        return exception.getMessage();
    }

    private static Path resource(Path dir, String name, String targetName) throws IOException {
        Path target = dir.resolve(targetName);
        try (InputStream in = ImageAdapterTest.class.getResourceAsStream("/images/" + name)) {
            assertNotNull(in, "测试资源缺失: /images/" + name);
            Files.copy(in, target);
        }
        return target;
    }

    private static BufferedImage readPng(byte[] bytes) throws IOException {
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        assertNotNull(image, "输出 PNG 应可解码");
        return image;
    }

    private static boolean near(int rgb, int r, int g, int b, int tolerance) {
        int red = (rgb >> 16) & 0xFF;
        int green = (rgb >> 8) & 0xFF;
        int blue = rgb & 0xFF;
        return Math.abs(red - r) <= tolerance && Math.abs(green - g) <= tolerance && Math.abs(blue - b) <= tolerance;
    }

    private static Path solidPng(Path dir, String name, int w, int h, Color color, boolean alpha) throws IOException {
        BufferedImage image = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(color);
            g.fillRect(0, 0, w, h);
        } finally {
            g.dispose();
        }
        Path file = dir.resolve(name);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }

    private static Path quadrants(Path dir, String name, int w, int h) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(new Color(220, 30, 30));
            g.fillRect(0, 0, w / 2, h / 2);
            g.setColor(new Color(30, 200, 60));
            g.fillRect(w / 2, 0, w - w / 2, h / 2);
            g.setColor(new Color(30, 60, 220));
            g.fillRect(0, h / 2, w / 2, h - h / 2);
            g.setColor(new Color(240, 220, 30));
            g.fillRect(w / 2, h / 2, w - w / 2, h - h / 2);
        } finally {
            g.dispose();
        }
        Path file = dir.resolve(name);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }

    private static Path transparentPng(Path dir, String name) throws IOException {
        BufferedImage image = new BufferedImage(20, 10, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 20; x++) {
                image.setRGB(x, y, x < 10 ? 0xFFDC1E1E : 0x00000000);
            }
        }
        Path file = dir.resolve(name);
        ImageIO.write(image, "png", file.toFile());
        return file;
    }

    private static byte[] noisyPng(int w, int h) throws IOException {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(42);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                image.setRGB(x, y, random.nextInt(0xFFFFFF));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    @Test
    void webpServiceLoaderInspectReadSearchAndVisual(@TempDir Path dir) throws Exception {
        // 1) ImageIO 能发现 WebP reader；2) ServiceLoader 确实加载了 TwelveMonkeys SPI（不写死本机路径）。
        assertTrue(ImageIO.getImageReadersByFormatName("webp").hasNext(), "ServiceLoader 应注册 WebP ImageReader");
        List<String> spiClasses = new ArrayList<>();
        for (ImageReaderSpi spi : ServiceLoader.load(ImageReaderSpi.class)) {
            spiClasses.add(spi.getClass().getName());
        }
        assertTrue(spiClasses.stream().anyMatch(n -> n.endsWith("WebPImageReaderSpi")), "ServiceLoader 应包含 WebP SPI: " + spiClasses);

        Path file = resource(dir, "webp_static.webp", "静态.webp");
        DocumentInspection inspection = ADAPTER.inspect(file, DocumentFormat.WEBP);
        assertEquals(DocumentFormat.WEBP, inspection.format());
        assertEquals("64×48 · WEBP · 1 帧", inspection.excerpt());
        assertEquals("image:1", inspection.defaultLocation());
        assertEquals(1, inspection.pageCount());
        assertFalse(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
        assertEquals(0, inspection.warnings().size(), inspection.warnings().toString());
        assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("文字层")), inspection.missing().toString());

        DocumentReadResult overview = ADAPTER.read(file, DocumentFormat.WEBP, DocumentReadRequest.overview(2000));
        assertTrue(overview.complete());
        assertNull(overview.continuation());
        String text = overview.fragments().get(0).body();
        assertTrue(text.contains("格式：WEBP"), text);
        assertTrue(text.contains("宽高：64×48 像素"), text);
        assertTrue(text.contains("帧数：1（静态）"), text);
        assertTrue(text.contains("透明通道：有"), text);
        assertTrue(text.contains("文字层：无"), text);
        assertFalse(text.contains("OCR 结果"), "只返回元数据，不做 OCR");
        assertEquals("image:1", overview.fragments().get(0).location());

        DocumentReadResult image1 = ADAPTER.read(file, DocumentFormat.WEBP, DocumentReadRequest.range("image:1", 2000));
        assertTrue(image1.complete());
        assertTrue(image1.fragments().get(0).body().contains("当前帧：第 1 帧 / 共 1 帧"), image1.fragments().get(0).body());
        assertTrue(error(() -> ADAPTER.read(file, DocumentFormat.WEBP, DocumentReadRequest.range("frame:2", 2000))).contains("只有 1 帧"));
        assertTrue(error(() -> ADAPTER.read(file, DocumentFormat.WEBP, DocumentReadRequest.continuation("x", 2000))).contains("不支持 CONTINUE"));
        assertTrue(error(() -> ADAPTER.read(file, DocumentFormat.WEBP, DocumentReadRequest.range("page:1", 2000))).contains("不支持"));

        DocumentSearchResult search = ADAPTER.search(file, DocumentFormat.WEBP,
                new DocumentSearchRequest("红色", "", 8, "", 2000));
        assertTrue(search.hits().isEmpty());
        assertTrue(search.complete());
        assertNull(search.continuation());
        assertEquals("图片无文字层（未执行关键词检索）", search.searchedRange());
        assertTrue(search.missing().stream().anyMatch(m -> m.contains("无法按关键词检索") && m.contains("不能据此断言")), search.missing().toString());

        DocumentVisualResult visual = ADAPTER.renderVisual(file, DocumentFormat.WEBP, DocumentVisualRequest.parse("image:1"));
        assertEquals("", visual.version());
        assertEquals(1, visual.images().size());
        assertEquals("image:1", visual.images().get(0).location());
        assertEquals("image/png", visual.images().get(0).mediaType());
        assertEquals(64, visual.images().get(0).width());
        assertEquals(48, visual.images().get(0).height());
        assertTrue(visual.images().get(0).data().length > 0);
        assertTrue(visual.note().contains("仅用于本次模型输入"));
        assertTrue(visual.missing().isEmpty());
        BufferedImage decoded = readPng(visual.images().get(0).data());
        assertEquals(64, decoded.getWidth());
        assertEquals(48, decoded.getHeight());
        assertTrue(near(decoded.getRGB(5, 5), 220, 40, 40, 8), "左侧红色像素应保留");
        assertTrue(decoded.getColorModel().hasAlpha(), "PNG 视觉输出保留透明通道");
    }

    @Test
    void animatedGifAndWebpOnlyFirstFrame(@TempDir Path dir) throws Exception {
        Path gif = resource(dir, "gif_animated.gif", "动图.gif");
        Path webp = resource(dir, "webp_animated.webp", "动图.webp");
        for (Path file : List.of(gif, webp)) {
            DocumentFormat format = file.toString().endsWith(".gif") ? DocumentFormat.GIF : DocumentFormat.WEBP;
            boolean isGif = format == DocumentFormat.GIF;
            DocumentInspection inspection = ADAPTER.inspect(file, format);
            assertEquals(3, inspection.pageCount());
            assertTrue(inspection.excerpt().contains("3 帧（动画）"), inspection.excerpt());
            assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("动图共 3 帧") && w.contains("仅识别首帧")), inspection.warnings().toString());
            assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("动图仅首帧可读/仅识别首帧")), inspection.missing().toString());
            assertTrue(inspection.missing().stream().anyMatch(m -> m.contains("文字层")), inspection.missing().toString());

            DocumentReadResult overview = ADAPTER.read(file, format, DocumentReadRequest.overview(2500));
            String overviewText = overview.fragments().get(0).body();
            assertTrue(overviewText.contains("帧数：3（动画；仅首帧可读"), overviewText);
            DocumentReadResult first = ADAPTER.read(file, format, DocumentReadRequest.range("image:1", 2500));
            assertTrue(first.fragments().get(0).body().contains("当前帧：第 1 帧 / 共 3 帧（首帧）"), first.fragments().get(0).body());
            DocumentReadResult frame2 = ADAPTER.read(file, format, DocumentReadRequest.range("frame:2", 2500));
            String frame2Text = frame2.fragments().get(0).body();
            assertTrue(frame2Text.contains("当前帧：第 2 帧 / 共 3 帧"), frame2Text);
            assertTrue(frame2Text.contains("帧尺寸：" + (isGif ? "40×30" : "48×32")), frame2Text);
            DocumentReadResult frame3 = ADAPTER.read(file, format, DocumentReadRequest.range("image:3", 2500));
            assertTrue(frame3.fragments().get(0).body().contains("当前帧：第 3 帧 / 共 3 帧"), frame3.fragments().get(0).body());
            assertTrue(error(() -> ADAPTER.read(file, format, DocumentReadRequest.range("frame:4", 2500))).contains("只有 3 帧"));

            DocumentVisualResult second = ADAPTER.renderVisual(file, format, new DocumentVisualRequest("frame:2", 4, 4_000_000, 12_000_000));
            assertEquals("frame:2", second.images().get(0).location());
            assertEquals(isGif ? 30 : 32, second.images().get(0).height());
            assertEquals(isGif ? 40 : 48, second.images().get(0).width());
            assertTrue(second.note().contains("取第 2/3 帧"), second.note());
            assertTrue(second.missing().stream().anyMatch(m -> m.contains("动图共 3 帧") && m.contains("其余 2 帧未输出")), second.missing().toString());
            BufferedImage decoded = readPng(second.images().get(0).data());
            assertTrue(near(decoded.getRGB(5, 5), 40, 180, 80, 12), "第 2 帧应为绿色，实际 " + Integer.toHexString(decoded.getRGB(5, 5)));
            DocumentVisualResult third = ADAPTER.renderVisual(file, format, DocumentVisualRequest.parse("image:3"));
            BufferedImage thirdImage = readPng(third.images().get(0).data());
            assertTrue(near(thirdImage.getRGB(5, 5), 40, 80, 220, 12), "第 3 帧应为蓝色");
            assertEquals("image:3", third.images().get(0).location());
            assertTrue(error(() -> ADAPTER.renderVisual(file, format, DocumentVisualRequest.parse("frame:4"))).contains("只有 3 帧"));
        }
    }

    @Test
    void jpegExifOrientationAndOtherStaticFormats(@TempDir Path dir) throws Exception {
        Path jpeg = resource(dir, "jpeg_exif6.jpg", "带方向.jpg");
        DocumentInspection inspection = ADAPTER.inspect(jpeg, DocumentFormat.JPEG);
        assertEquals("40×80 · JPEG · 1 帧", inspection.excerpt(), "宽高按 EXIF 方向 6 校正为 40×80");
        assertEquals(1, inspection.pageCount());
        assertTrue(inspection.warnings().stream().anyMatch(w -> w.contains("EXIF 方向 6") && w.contains("80×40")), inspection.warnings().toString());
        DocumentReadResult read = ADAPTER.read(jpeg, DocumentFormat.JPEG, DocumentReadRequest.overview(2500));
        String text = read.fragments().get(0).body();
        assertTrue(text.contains("宽高：40×80 像素（已按 EXIF 方向 6 校正；存储尺寸 80×40）"), text);
        assertTrue(text.contains("EXIF 方向：6（已应用）"), text);
        DocumentVisualResult visual = ADAPTER.renderVisual(jpeg, DocumentFormat.JPEG, DocumentVisualRequest.parse("image:1"));
        assertEquals(40, visual.images().get(0).width());
        assertEquals(80, visual.images().get(0).height());
        assertTrue(visual.note().contains("已按 EXIF 方向 6 校正"), visual.note());
        BufferedImage image = readPng(visual.images().get(0).data());
        // 存储 80×40：左红/右绿/左下蓝/右下黄；顺时针 90° 后：左上蓝、右上红、左下黄、右下绿。
        assertTrue(near(image.getRGB(5, 5), 30, 60, 220, 25), "左上应为蓝色: " + Integer.toHexString(image.getRGB(5, 5)));
        assertTrue(near(image.getRGB(35, 5), 220, 30, 30, 25), "右上应为红色: " + Integer.toHexString(image.getRGB(35, 5)));
        assertTrue(near(image.getRGB(5, 75), 240, 220, 30, 25), "左下应为黄色: " + Integer.toHexString(image.getRGB(5, 75)));
        assertTrue(near(image.getRGB(35, 75), 30, 200, 60, 25), "右下应为绿色: " + Integer.toHexString(image.getRGB(35, 75)));

        // PNG（含 alpha）、普通 JPEG、BMP 与静态 GIF 均可读取与可视化。
        Path alphaPng = transparentPng(dir, "alpha.png");
        DocumentInspection pngInspection = ADAPTER.inspect(alphaPng, DocumentFormat.PNG);
        assertEquals("20×10 · PNG · 1 帧", pngInspection.excerpt());
        assertTrue(pngInspection.missing().stream().noneMatch(m -> m.contains("动图")), "静态图不应有动图 missing");
        DocumentReadResult pngRead = ADAPTER.read(alphaPng, DocumentFormat.PNG, DocumentReadRequest.range("image:1", 2000));
        assertTrue(pngRead.fragments().get(0).body().contains("透明通道：有"), pngRead.fragments().get(0).body());
        assertTrue(pngRead.fragments().get(0).body().contains("文字层：无"), pngRead.fragments().get(0).body());
        BufferedImage pngVisual = readPng(ADAPTER.renderVisual(alphaPng, DocumentFormat.PNG, DocumentVisualRequest.parse("image:1"))
                .images().get(0).data());
        assertEquals(0x00000000, pngVisual.getRGB(15, 5) & 0xFFFFFFFF, "透明像素应保持透明");

        Path jpegPlain = dir.resolve("plain.jpg");
        ImageIO.write(new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB), "jpg", jpegPlain.toFile());
        assertEquals("30×20 · JPEG · 1 帧", ADAPTER.inspect(jpegPlain, DocumentFormat.JPEG).excerpt());
        assertTrue(ADAPTER.read(jpegPlain, DocumentFormat.JPEG, DocumentReadRequest.overview(2000)).fragments().get(0).body()
                .contains("30×20"));

        Path bmp = dir.resolve("plain.bmp");
        BufferedImage bmpImage = new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = bmpImage.createGraphics();
        try {
            g.setColor(new Color(20, 140, 60));
            g.fillRect(0, 0, 30, 20);
        } finally {
            g.dispose();
        }
        ImageIO.write(bmpImage, "bmp", bmp.toFile());
        DocumentInspection bmpInspection = ADAPTER.inspect(bmp, DocumentFormat.BMP);
        assertEquals("30×20 · BMP · 1 帧", bmpInspection.excerpt());
        BufferedImage bmpVisual = readPng(ADAPTER.renderVisual(bmp, DocumentFormat.BMP, DocumentVisualRequest.parse("image:1"))
                .images().get(0).data());
        assertTrue(near(bmpVisual.getRGB(5, 5), 20, 140, 60, 8));

        Path staticGif = resource(dir, "gif_static.gif", "静态.gif");
        DocumentInspection gifInspection = ADAPTER.inspect(staticGif, DocumentFormat.GIF);
        assertEquals("30×20 · GIF · 1 帧", gifInspection.excerpt());
        assertEquals(0, gifInspection.warnings().size());
    }

    @Test
    void rejectsDisguisedCorruptOversizedAndUnsupported(@TempDir Path dir) throws Exception {
        byte[] png = OdfFixturesBytes.validPng(20, 10, false);
        Path asPng = dir.resolve("real.png");
        Files.write(asPng, png);
        ADAPTER.inspect(asPng, DocumentFormat.PNG);

        Path pngAsJpg = dir.resolve("假的.jpg");
        Files.write(pngAsJpg, png);
        String mismatch = error(() -> ADAPTER.inspect(pngAsJpg, DocumentFormat.JPEG));
        assertTrue(mismatch.contains("扩展名与实际格式不符") && mismatch.contains("PNG"), mismatch);

        Path jpeg = resource(dir, "jpeg_exif6.jpg", "真.jpg");
        Path jpegAsPng = dir.resolve("真.png");
        Files.copy(jpeg, jpegAsPng);
        String mismatch2 = error(() -> ADAPTER.inspect(jpegAsPng, DocumentFormat.PNG));
        assertTrue(mismatch2.contains("扩展名与实际格式不符") && mismatch2.contains("JPEG"), mismatch2);

        Path textAsPng = dir.resolve("文本.png");
        Files.writeString(textAsPng, "这不是图片", StandardCharsets.UTF_8);
        assertTrue(error(() -> ADAPTER.inspect(textAsPng, DocumentFormat.PNG)).contains("无法识别图片内容"));
        Path empty = dir.resolve("空.png");
        Files.write(empty, new byte[0]);
        assertTrue(error(() -> ADAPTER.inspect(empty, DocumentFormat.PNG)).contains("为空"));
        Path truncated = dir.resolve("截断.png");
        Files.write(truncated, java.util.Arrays.copyOf(png, Math.min(30, png.length)));
        error(() -> ADAPTER.inspect(truncated, DocumentFormat.PNG));

        Path gifAsBmp = dir.resolve("真的.bmp");
        Files.copy(resource(dir, "gif_static.gif", "真.gif"), gifAsBmp);
        assertTrue(error(() -> ADAPTER.inspect(gifAsBmp, DocumentFormat.BMP)).contains("扩展名与实际格式不符"));

        // 构造 72MP 的 PNG 头（IHDR + IEND，合法 CRC）：解码前按像素上限拒绝，不实际分配像素。
        Path huge = dir.resolve("超大.png");
        Files.write(huge, hugePngHeader(9000, 8000));
        String hugeMessage = error(() -> ADAPTER.inspect(huge, DocumentFormat.PNG));
        assertTrue(hugeMessage.contains("64MP"), hugeMessage);

        assertTrue(error(() -> ADAPTER.inspect(asPng, DocumentFormat.PDF)).contains("仅支持"));
        assertTrue(error(() -> ADAPTER.mutate(null, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("", "", "convert", Map.of()), List.of())).contains("不支持新建"));
        assertTrue(error(() -> ADAPTER.inspect(dir.resolve("不存在.png"), DocumentFormat.PNG)).contains("不存在"));
    }

    @Test
    void renderVisualLimitsAndByteBudget(@TempDir Path dir) throws Exception {
        Path noisy = dir.resolve("noise.png");
        Files.write(noisy, noisyPng(300, 200));
        DocumentVisualResult normal = ADAPTER.renderVisual(noisy, DocumentFormat.PNG, DocumentVisualRequest.parse("image:1"));
        assertEquals(300, normal.images().get(0).width());
        assertEquals(200, normal.images().get(0).height());
        assertEquals("image/png", normal.images().get(0).mediaType());
        assertEquals("", normal.version());
        assertTrue(normal.images().get(0).data().length > 0);
        assertTrue(normal.note().contains("完整静态图"));
        assertEquals(300, readPng(normal.images().get(0).data()).getWidth());

        DocumentVisualRequest pixelLimited = new DocumentVisualRequest("image:1", 4, 2000, 12 * 1024 * 1024);
        DocumentVisualResult small = ADAPTER.renderVisual(noisy, DocumentFormat.PNG, pixelLimited);
        assertTrue((long) small.images().get(0).width() * small.images().get(0).height() <= 2000,
                "像素应缩到上限内: " + small.images().get(0).width() + "×" + small.images().get(0).height());
        assertTrue(small.note().contains("已按像素/字节上限缩小"), small.note());
        assertTrue(readPng(small.images().get(0).data()).getWidth() == small.images().get(0).width());

        DocumentVisualRequest byteLimited = new DocumentVisualRequest("image:1", 4, 4_000_000, 1500);
        DocumentVisualResult tiny = ADAPTER.renderVisual(noisy, DocumentFormat.PNG, byteLimited);
        assertTrue(tiny.images().get(0).data().length <= 1500, "总字节应不超过 maxTotalBytes: " + tiny.images().get(0).data().length);
        assertNotNull(readPng(tiny.images().get(0).data()));
        assertTrue(tiny.note().contains("已按像素/字节上限缩小"), tiny.note());

        assertTrue(error(() -> ADAPTER.renderVisual(noisy, DocumentFormat.PNG, DocumentVisualRequest.parse("page:1"))).contains("不支持"));
        assertTrue(error(() -> ADAPTER.renderVisual(noisy, DocumentFormat.PNG, DocumentVisualRequest.parse("frame:0"))).contains("不支持"));
        assertTrue(error(() -> ADAPTER.renderVisual(noisy, DocumentFormat.PNG, DocumentVisualRequest.parse("frame:2"))).contains("只有 1 帧"));
        assertTrue(error(() -> ADAPTER.renderVisual(noisy, DocumentFormat.PNG, DocumentVisualRequest.parse("image:2"))).contains("只有 1 帧"));
    }

    private static byte[] hugePngHeader(int width, int height) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        ByteArrayOutputStream ihdr = new ByteArrayOutputStream();
        java.io.DataOutputStream data = new java.io.DataOutputStream(ihdr);
        data.writeInt(width);
        data.writeInt(height);
        data.writeByte(8);
        data.writeByte(2);
        data.writeByte(0);
        data.writeByte(0);
        data.writeByte(0);
        data.flush();
        writeChunk(out, "IHDR", ihdr.toByteArray());
        writeChunk(out, "IDAT", new byte[]{0x78, (byte) 0x9C, 0x03, 0x00, 0x00, 0x00, 0x00, 0x01});
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writeChunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        out.write(ByteBuffer.allocate(4).putInt(data.length).array());
        out.write(typeBytes);
        out.write(data);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(typeBytes);
        crc.update(data);
        out.write(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    }

    private static final class OdfFixturesBytes {
        static byte[] validPng(int w, int h, boolean alpha) throws IOException {
            BufferedImage image = new BufferedImage(w, h, alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        }
    }
}
