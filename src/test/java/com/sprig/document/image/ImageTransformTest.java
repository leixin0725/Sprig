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
class ImageTransformTest {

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
    void transformOrderCropRotateResizeAndExactDimensions(@TempDir Path dir) throws Exception {
        Path source = quadrants(dir, "quad.png", 100, 60);
        byte[] original = Files.readAllBytes(source);

        // 顺序：crop → rotate → resize；输出 40×80 PNG（另存 targetPath）。
        Path temp = dir.resolve(".sprig-edit-x.png");
        Map<String, String> values = new LinkedHashMap<>();
        values.put("crop", "10,5,40,20");
        values.put("rotate", "90");
        values.put("width", "40");
        DocumentMutationDraft draft = ADAPTER.mutate(source, temp, DocumentFormat.PNG,
                transform("quad.png", "out.png", "transform", values), List.of());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("40×80")), draft.invariants().toString());
        assertTrue(draft.summary().contains("裁剪 x=10,y=5,w=40,h=20") && draft.summary().contains("顺时针旋转 90°")
                && draft.summary().contains("缩放至 40×80"), draft.summary());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("输出尺寸为 40×80")), draft.invariants().toString());
        assertTrue(draft.invariants().stream().anyMatch(i -> i.contains("源文件在变换期间字节未改动")), draft.invariants().toString());
        DocumentInspection out = ADAPTER.inspect(temp, DocumentFormat.PNG);
        assertEquals("40×80 · PNG · 1 帧", out.excerpt());
        BufferedImage outImage = ImageIO.read(temp.toFile());
        assertTrue(near(outImage.getRGB(20, 40), 220, 30, 30, 12), "裁剪区域为红色；旋转缩放后应仍为红色: "
                + Integer.toHexString(outImage.getRGB(20, 40)));
        assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(source)), "源文件不应被适配器改写");
        assertFalse(Files.exists(dir.resolve("out.png")), "适配器只写临时输出，目标提交由服务层负责");
        assertTrue(draft.warnings().stream().anyMatch(w -> w.contains("放大") && w.contains("可能变模糊")), draft.warnings().toString());

        // 仅给 height：按比例 100×60 → 50×30。
        Path scaled = dir.resolve("scaled.png");
        ADAPTER.mutate(source, scaled, DocumentFormat.PNG, transform("quad.png", "", "resize", Map.of("height", "30")), List.of());
        assertEquals("50×30 · PNG · 1 帧", ADAPTER.inspect(scaled, DocumentFormat.PNG).excerpt());
        // 双边精确缩放（允许改变宽高比）。
        Path exact = dir.resolve("exact.png");
        ADAPTER.mutate(source, exact, DocumentFormat.PNG, transform("quad.png", "", "resize",
                Map.of("width", "30", "height", "10")), List.of());
        assertEquals("30×10 · PNG · 1 帧", ADAPTER.inspect(exact, DocumentFormat.PNG).excerpt());

        // rotate=180 / 270 的方向核对。
        Path r180 = dir.resolve("r180.png");
        DocumentMutationDraft d180 = ADAPTER.mutate(source, r180, DocumentFormat.PNG,
                transform("quad.png", "", "rotate", Map.of("rotate", "180")), List.of());
        BufferedImage i180 = ImageIO.read(r180.toFile());
        assertEquals(100, i180.getWidth());
        assertEquals(60, i180.getHeight());
        assertTrue(near(i180.getRGB(5, 5), 240, 220, 30, 10), "180° 后左上应来自右下黄色");
        assertTrue(near(i180.getRGB(95, 55), 220, 30, 30, 10), "180° 后右下应来自左上红色");
        assertTrue(d180.invariants().stream().anyMatch(i -> i.contains("输出尺寸为 100×60")), d180.invariants().toString());

        Path r270 = dir.resolve("r270.png");
        ADAPTER.mutate(source, r270, DocumentFormat.PNG, transform("quad.png", "", "transform", Map.of("rotate", "270")), List.of());
        BufferedImage i270 = ImageIO.read(r270.toFile());
        assertEquals(60, i270.getWidth());
        assertEquals(100, i270.getHeight());
        assertTrue(near(i270.getRGB(5, 5), 30, 200, 60, 10), "270° 后左上应来自右上绿色: " + Integer.toHexString(i270.getRGB(5, 5)));
        assertTrue(near(i270.getRGB(5, 95), 220, 30, 30, 10), "270° 后左下应来自左上红色: " + Integer.toHexString(i270.getRGB(5, 95)));

        // 参数与上限校验。
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("crop", "90,50,20,20")), List.of())).contains("超出源图范围"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("crop", "1,2,3")), List.of())).contains("x,y,w,h"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("crop", "-1,0,10,10")), List.of())).contains("不能为负"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("rotate", "45")), List.of())).contains("90、180、270"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("width", "0")), List.of())).contains("正整数"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("width", "32", "height", "100000")), List.of())).contains("40000"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("width", "40000", "height", "40000")), List.of())).contains("40MP"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("quality", "90")), List.of())).contains("不支持"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of()), List.of())).contains("至少需要"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "convert", Map.of("width", "10")), List.of())).contains("不接受"));
        assertTrue(error(() -> ADAPTER.mutate(source, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("quad.png", "", "crop", Map.of("width", "10")), List.of())).contains("crop 操作必须"));
    }

    @Test
    void formatConversionTargetPathRulesAndWarnings(@TempDir Path dir) throws Exception {
        Path transparent = transparentPng(dir, "透明.png");
        Path gif = resource(dir, "gif_animated.gif", "动.gif");
        Path webpStatic = resource(dir, "webp_static.webp", "静.webp");
        Path webpAnimated = resource(dir, "webp_animated.webp", "动.webp");
        Path bmp = dir.resolve("图.bmp");
        ImageIO.write(new BufferedImage(30, 20, BufferedImage.TYPE_INT_RGB), "bmp", bmp.toFile());

        // PNG(alpha) → JPEG：有损 + 白底警告，透明处应为白色。
        Path jpgTemp = dir.resolve(".tmp-out.jpg");
        DocumentMutationDraft toJpeg = ADAPTER.mutate(transparent, jpgTemp, DocumentFormat.PNG,
                transform("透明.png", "输出.jpg", "convert", Map.of()), List.of());
        assertTrue(toJpeg.warnings().stream().anyMatch(w -> w.contains("有损") && w.contains("0.9")), toJpeg.warnings().toString());
        assertTrue(toJpeg.warnings().stream().anyMatch(w -> w.contains("JPEG 不支持透明通道") && w.contains("白色背景")), toJpeg.warnings().toString());
        DocumentInspection jpgInfo = ADAPTER.inspect(jpgTemp, DocumentFormat.JPEG);
        assertEquals("20×10 · JPEG · 1 帧", jpgInfo.excerpt());
        BufferedImage jpgImage = ImageIO.read(jpgTemp.toFile());
        int transparentCorner = jpgImage.getRGB(15, 5);
        assertTrue(near(transparentCorner, 255, 255, 255, 16), "透明区域应合成为白色: " + Integer.toHexString(transparentCorner));
        assertTrue(near(jpgImage.getRGB(5, 5), 220, 30, 30, 25), "不透明红色应保留");

        // JPEG → PNG 转存：无有损警告。
        Path pngTemp = dir.resolve(".tmp-out.png");
        DocumentMutationDraft toPng = ADAPTER.mutate(jpgTemp, pngTemp, DocumentFormat.JPEG,
                transform("输出.jpg", "转回.png", "convert", Map.of()), List.of());
        assertTrue(toPng.warnings().isEmpty(), toPng.warnings().toString());
        assertEquals("20×10 · PNG · 1 帧", ADAPTER.inspect(pngTemp, DocumentFormat.PNG).excerpt());

        // GIF/BMP/WebP 无 targetPath 必须拒绝，错误信息包含指定话术。
        for (Path src : List.of(gif, bmp, webpStatic, webpAnimated)) {
            DocumentFormat fmt = DocumentFormat.fromFileName(src.getFileName().toString()).orElseThrow();
            String message = error(() -> ADAPTER.mutate(src, dir.resolve("x.png"), fmt,
                    transform(src.getFileName().toString(), "", "convert", Map.of()), List.of()));
            assertTrue(message.contains("请指定 PNG/JPEG 输出路径"), message);
        }
        // 目标只能 PNG/JPEG。
        assertTrue(error(() -> ADAPTER.mutate(gif, dir.resolve("x.gif"), DocumentFormat.GIF,
                transform("动.gif", "x.gif", "convert", Map.of()), List.of())).contains("仅支持输出 PNG 或 JPEG"));
        assertTrue(error(() -> ADAPTER.mutate(transparent, dir.resolve("x.webp"), DocumentFormat.PNG,
                transform("透明.png", "x.webp", "convert", Map.of()), List.of())).contains("仅支持输出 PNG 或 JPEG"));
        assertTrue(error(() -> ADAPTER.mutate(transparent, dir.resolve("x.png"), DocumentFormat.PNG,
                transform("透明.png", "x.txt", "convert", Map.of()), List.of())).contains("仅支持输出 PNG 或 JPEG"));

        // GIF 动图 → PNG：仅首帧 + 动画未保留；→ JPEG：再叠加有损警告。
        Path gifPng = dir.resolve("gif-frame.png");
        DocumentMutationDraft gifDraft = ADAPTER.mutate(gif, gifPng, DocumentFormat.GIF,
                transform("动.gif", "帧.png", "convert", Map.of()), List.of());
        assertTrue(gifDraft.warnings().stream().anyMatch(w -> w.contains("仅处理首帧") && w.contains("动画未保留")), gifDraft.warnings().toString());
        BufferedImage gifOut = ImageIO.read(gifPng.toFile());
        assertTrue(near(gifOut.getRGB(5, 5), 220, 40, 40, 16), "首帧为红色");
        Path gifJpg = dir.resolve("gif-frame.jpg");
        DocumentMutationDraft gifJpgDraft = ADAPTER.mutate(gif, gifJpg, DocumentFormat.GIF,
                transform("动.gif", "帧.jpg", "convert", Map.of()), List.of());
        assertTrue(gifJpgDraft.warnings().stream().anyMatch(w -> w.contains("仅处理首帧")), gifJpgDraft.warnings().toString());
        assertTrue(gifJpgDraft.warnings().stream().anyMatch(w -> w.contains("有损")), gifJpgDraft.warnings().toString());
        assertEquals("40×30 · JPEG · 1 帧", ADAPTER.inspect(gifJpg, DocumentFormat.JPEG).excerpt());

        // WebP 静态/动图 → PNG；BMP → PNG。
        Path webpOut = dir.resolve("webp-out.png");
        DocumentMutationDraft webpDraft = ADAPTER.mutate(webpStatic, webpOut, DocumentFormat.WEBP,
                transform("静.webp", "webp-out.png", "convert", Map.of()), List.of());
        assertTrue(webpDraft.warnings().isEmpty(), webpDraft.warnings().toString());
        assertEquals("64×48 · PNG · 1 帧", ADAPTER.inspect(webpOut, DocumentFormat.PNG).excerpt());
        Path webpAnimOut = dir.resolve("webp-anim-out.png");
        DocumentMutationDraft webpAnimDraft = ADAPTER.mutate(webpAnimated, webpAnimOut, DocumentFormat.WEBP,
                transform("动.webp", "webp-anim-out.png", "convert", Map.of()), List.of());
        assertTrue(webpAnimDraft.warnings().stream().anyMatch(w -> w.contains("仅处理首帧") && w.contains("动画未保留")), webpAnimDraft.warnings().toString());
        assertEquals("48×32 · PNG · 1 帧", ADAPTER.inspect(webpAnimOut, DocumentFormat.PNG).excerpt());
        Path bmpOut = dir.resolve("bmp-out.png");
        DocumentMutationDraft bmpDraft = ADAPTER.mutate(bmp, bmpOut, DocumentFormat.BMP,
                transform("图.bmp", "bmp-out.png", "convert", Map.of()), List.of());
        assertTrue(bmpDraft.warnings().isEmpty(), bmpDraft.warnings().toString());
        assertEquals("30×20 · PNG · 1 帧", ADAPTER.inspect(bmpOut, DocumentFormat.PNG).excerpt());

        // PNG 源可原位（无 targetPath）执行 transform。
        Path quad = quadrants(dir, "quad.png", 50, 30);
        Path inPlaceTemp = dir.resolve(".tmp-inplace.png");
        DocumentMutationDraft inPlace = ADAPTER.mutate(quad, inPlaceTemp, DocumentFormat.PNG,
                transform("quad.png", "", "transform", Map.of("width", "25", "height", "15")), List.of());
        assertTrue(inPlace.summary().contains("原位写回 quad.png"), inPlace.summary());
        assertEquals("25×15 · PNG · 1 帧", ADAPTER.inspect(inPlaceTemp, DocumentFormat.PNG).excerpt());
    }

}
