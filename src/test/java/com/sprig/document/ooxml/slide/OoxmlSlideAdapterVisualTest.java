package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PPTX 视觉渲染：POI 绘制 PNG、144 DPI 上限、maxPixels/maxImages/maxTotalBytes、缺字体说明与源文件不被改写。 */
class OoxmlSlideAdapterVisualTest {

    @TempDir
    Path dir;

    private final OoxmlSlideAdapter adapter = new OoxmlSlideAdapter();
    private static final DocumentFormat PPTX = DocumentFormat.PPTX;
    private Path visual;

    @BeforeEach
    void setUp() throws IOException {
        visual = dir.resolve("visual.pptx");
        PptxTestFixtures.createVisualDeck(visual);
    }

    @Test
    void renderSingleSlideProducesPngAt144DpiEquivalent() throws IOException {
        byte[] before = Files.readAllBytes(visual);
        DocumentVisualResult result = adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slide:1", 1, 4_000_000, 12 * 1024 * 1024));
        assertEquals(1, result.images().size());
        assertTrue(result.missing().isEmpty(), result.missing().toString());
        DocumentVisualPayload payload = result.images().get(0);
        assertAll(
                () -> assertEquals("slide:1", payload.location()),
                () -> assertEquals("image/png", payload.mediaType()),
                () -> assertEquals(1440, payload.width()),
                () -> assertEquals(1080, payload.height()),
                () -> assertEquals(1440L * 1080L, (long) payload.width() * payload.height(), "不超过 maxPixels"),
                () -> assertTrue(payload.data().length > 1000),
                () -> assertTrue(payload.data().length <= 12 * 1024 * 1024),
                () -> assertEquals((byte) 0x89, payload.data()[0]),
                () -> assertEquals((byte) 'P', payload.data()[1]),
                () -> assertTrue(result.coverage().contains("slide:1")),
                () -> assertTrue(result.note().contains("POI 绘制，缺失字体/复杂效果可能不完整"), result.note()),
                () -> assertTrue(payload.note().contains("POI 绘制，缺失字体/复杂效果可能不完整"), payload.note()));

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(payload.data()));
        assertNotNull(image);
        assertEquals(1440, image.getWidth());
        assertEquals(1080, image.getHeight());
        int nonWhite = 0;
        for (int y = 0; y < image.getHeight(); y += 3) {
            for (int x = 0; x < image.getWidth(); x += 3) {
                Color color = new Color(image.getRGB(x, y));
                if (color.getRed() < 245 || color.getGreen() < 245 || color.getBlue() < 245) {
                    nonWhite++;
                }
            }
        }
        assertTrue(nonWhite > 1500, "渲染结果不应为空白页: nonWhite=" + nonWhite);
        assertTrue(result.note().contains("回退到本机字体") || result.note().contains("未找到可用中文字体"), result.note());
        assertEquals(sha256(before), sha256(Files.readAllBytes(visual)), "渲染不得改写源文件");
    }

    @Test
    void maxPixelsScalesDownUniformly() throws IOException {
        DocumentVisualResult result = adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slides:1-1", 1, 200_000, 12 * 1024 * 1024));
        assertEquals(1, result.images().size());
        DocumentVisualPayload payload = result.images().get(0);
        assertTrue((long) payload.width() * payload.height() <= 200_000);
        assertTrue((long) payload.width() * payload.height() > 150_000);
        assertTrue(payload.width() < 1440 && payload.height() < 1080);
        double ratio = (double) payload.width() / payload.height();
        assertTrue(Math.abs(ratio - 4.0 / 3.0) < 0.02, "应保持 4:3 页面比例: " + ratio);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(payload.data()));
        assertEquals(payload.width(), image.getWidth());
        assertEquals(payload.height(), image.getHeight());
    }

    @Test
    void maxImagesAndTotalBytesLimitsListMissingPages() throws IOException {
        DocumentVisualResult first = adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slide:1", 1, 4_000_000, 12 * 1024 * 1024));
        byte[] firstPng = first.images().get(0).data();
        int budget = firstPng.length + 10;
        DocumentVisualResult byteLimited = adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slides:1-3", 3, 4_000_000, budget));
        long total = byteLimited.images().stream().mapToLong(p -> p.data().length).sum();
        assertEquals(1, byteLimited.images().size());
        assertTrue(total <= budget, "总字节 " + total + " 不得超过 maxTotalBytes=" + budget);
        assertEquals("slide:1", byteLimited.images().get(0).location());
        assertTrue(byteLimited.missing().stream().anyMatch(m -> m.contains("slide:2") && m.contains("maxTotalBytes")));
        assertTrue(byteLimited.missing().stream().anyMatch(m -> m.contains("slide:3") && m.contains("maxTotalBytes")));

        DocumentVisualResult imageLimited = adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slides:1-3", 2, 4_000_000, 0));
        assertEquals(2, imageLimited.images().size());
        assertTrue(imageLimited.missing().stream().anyMatch(m -> m.contains("slide:3") && m.contains("maxImages")));
        long totalLimited = imageLimited.images().stream().mapToLong(p -> p.data().length).sum();
        assertTrue(totalLimited <= 12 * 1024 * 1024);
        assertFalse(imageLimited.coverage().isBlank());
    }

    @Test
    void richDeckNoteExplainsChartsNotDrawn() throws IOException {
        Path rich = dir.resolve("rich.pptx");
        PptxTestFixtures.createRichDeck(rich);
        DocumentVisualResult result = adapter.renderVisual(rich, PPTX,
                new DocumentVisualRequest("slide:1", 1, 4_000_000, 12 * 1024 * 1024));
        assertEquals(1, result.images().size());
        assertTrue(result.note().contains("POI 绘制，缺失字体/复杂效果可能不完整"), result.note());
        assertTrue(result.note().contains("图表") && result.note().contains("不会绘制"), result.note());
        assertTrue(result.missing().isEmpty());
    }

    @Test
    void invalidRenderLocationOrFormatRejected() {
        assertThrows(SprigException.class, () -> adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slide:9", 1, 500_000, 12 * 1024 * 1024)));
        assertThrows(SprigException.class, () -> adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("slides:3-1", 1, 500_000, 12 * 1024 * 1024)));
        assertThrows(SprigException.class, () -> adapter.renderVisual(visual, PPTX,
                new DocumentVisualRequest("page:1", 1, 500_000, 12 * 1024 * 1024)));
        assertThrows(SprigException.class, () -> adapter.renderVisual(visual, DocumentFormat.PPT,
                new DocumentVisualRequest("slide:1", 1, 500_000, 12 * 1024 * 1024)));
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
