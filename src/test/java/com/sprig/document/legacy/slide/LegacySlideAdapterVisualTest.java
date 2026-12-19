package com.sprig.document.legacy.slide;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 旧版 PPT 视觉渲染：HSLFSlide.draw PNG 输出、144 DPI 等效上限、像素/字节/图片数限制与缺字体说明。 */
class LegacySlideAdapterVisualTest {

    @TempDir
    Path dir;

    private final LegacySlideAdapter adapter = new LegacySlideAdapter();
    private static final DocumentFormat PPT = DocumentFormat.PPT;
    private Path deck;

    @BeforeEach
    void setUp() throws IOException {
        deck = dir.resolve("legacy.ppt");
        LegacyPptFixtures.createDeck(deck);
    }

    @Test
    void renderSingleSlideProducesPngAt144DpiEquivalent() throws IOException {
        byte[] before = Files.readAllBytes(deck);
        DocumentVisualResult result = adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slide:1", 1, 4_000_000, 12 * 1024 * 1024));
        assertEquals(1, result.images().size());
        assertTrue(result.missing().isEmpty(), result.missing().toString());
        DocumentVisualPayload payload = result.images().get(0);
        assertEquals("slide:1", payload.location());
        assertEquals("image/png", payload.mediaType());
        assertEquals(1440, payload.width());
        assertEquals(1080, payload.height());
        assertTrue(payload.data().length > 1000 && payload.data().length <= 12 * 1024 * 1024);
        assertEquals((byte) 0x89, payload.data()[0]);
        assertTrue(result.note().contains("POI 绘制，缺失字体/复杂效果可能不完整"), result.note());
        assertTrue(payload.note().contains("POI 绘制，缺失字体/复杂效果可能不完整"), payload.note());
        assertTrue(result.coverage().contains("slide:1"));
        assertTrue(result.note().contains("回退到本机字体") || result.note().contains("未找到可用中文字体"), result.note());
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
        assertTrue(nonWhite > 1500, "旧版 PPT 渲染结果不应为空白页: nonWhite=" + nonWhite);
        assertEquals(sha256(before), sha256(Files.readAllBytes(deck)), "渲染不得改写源文件");
    }

    @Test
    void maxPixelsScalesDownUniformly() throws IOException {
        DocumentVisualResult result = adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slides:1-1", 1, 200_000, 12 * 1024 * 1024));
        assertEquals(1, result.images().size());
        DocumentVisualPayload payload = result.images().get(0);
        assertTrue((long) payload.width() * payload.height() <= 200_000);
        assertTrue((long) payload.width() * payload.height() > 150_000);
        double ratio = (double) payload.width() / payload.height();
        assertTrue(Math.abs(ratio - 4.0 / 3.0) < 0.02, "应保持 4:3 页面比例: " + ratio);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(payload.data()));
        assertEquals(payload.width(), image.getWidth());
        assertEquals(payload.height(), image.getHeight());
    }

    @Test
    void maxImagesAndTotalBytesLimitsListMissingPages() throws IOException {
        DocumentVisualResult first = adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slide:1", 1, 4_000_000, 12 * 1024 * 1024));
        int budget = first.images().get(0).data().length + 10;
        DocumentVisualResult byteLimited = adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slides:1-3", 3, 4_000_000, budget));
        long total = byteLimited.images().stream().mapToLong(p -> p.data().length).sum();
        assertEquals(1, byteLimited.images().size());
        assertTrue(total <= budget, "总字节 " + total + " 不得超过 maxTotalBytes=" + budget);
        assertEquals("slide:1", byteLimited.images().get(0).location());
        assertTrue(byteLimited.missing().stream().anyMatch(m -> m.contains("slide:2") && m.contains("maxTotalBytes")));
        assertTrue(byteLimited.missing().stream().anyMatch(m -> m.contains("slide:3") && m.contains("maxTotalBytes")));

        DocumentVisualResult imageLimited = adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slides:1-3", 2, 4_000_000, 0));
        assertEquals(2, imageLimited.images().size());
        assertTrue(imageLimited.missing().stream().anyMatch(m -> m.contains("slide:3") && m.contains("maxImages")));
        assertTrue(imageLimited.images().stream().mapToLong(p -> p.data().length).sum() <= 12 * 1024 * 1024);
    }

    @Test
    void embeddedNotesFixtureRenders() throws IOException {
        Path notes = dir.resolve("notes.ppt");
        LegacyNotesFixture.writeTo(notes);
        DocumentVisualResult result = adapter.renderVisual(notes, PPT,
                new DocumentVisualRequest("slides:1-2", 2, 4_000_000, 12 * 1024 * 1024));
        assertEquals(2, result.images().size());
        assertTrue(result.missing().isEmpty(), result.missing().toString());
        assertTrue(result.note().contains("POI 绘制，缺失字体/复杂效果可能不完整"), result.note());
        for (DocumentVisualPayload payload : result.images()) {
            assertNotNull(ImageIO.read(new ByteArrayInputStream(payload.data())));
            assertTrue(payload.data().length > 1000);
        }
    }

    @Test
    void invalidRenderLocationOrFormatRejected() {
        assertThrows(SprigException.class, () -> adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slide:9", 1, 500_000, 12 * 1024 * 1024)));
        assertThrows(SprigException.class, () -> adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("slides:3-1", 1, 500_000, 12 * 1024 * 1024)));
        assertThrows(SprigException.class, () -> adapter.renderVisual(deck, PPT,
                new DocumentVisualRequest("page:1", 1, 500_000, 12 * 1024 * 1024)));
        assertThrows(SprigException.class, () -> adapter.renderVisual(deck, DocumentFormat.PPTX,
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
