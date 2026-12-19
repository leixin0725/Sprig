package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DOCX 视觉输入测试：image:N / images:N-M 提取内嵌图片为 PNG、maxPixels 缩放、maxImages/maxTotalBytes 限额与 page:N 明确拒绝。
 */
class OoxmlWordVisualTest {

    @TempDir
    Path tempDir;

    private final OoxmlWordAdapter adapter = new OoxmlWordAdapter();

    private DocumentVisualResult render(Path file, String location, int maxImages, int maxPixels, int maxTotalBytes) {
        return adapter.renderVisual(file, DocumentFormat.DOCX,
                new DocumentVisualRequest(location, maxImages, maxPixels, maxTotalBytes));
    }

    @Test
    void extractsEmbeddedImageAsPngAndScalesByMaxPixels() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        byte[] sourceBefore = Files.readAllBytes(file);
        DocumentVisualResult result = render(file, "image:1", 4, 4_000_000, 0);

        assertEquals(DocumentFormat.DOCX, result.format());
        assertEquals("", result.version(), "version 留空，由 DocumentService 填充");
        assertEquals(1, result.images().size());
        assertTrue(result.missing().isEmpty(), result.missing().toString());
        DocumentVisualPayload payload = result.images().get(0);
        assertEquals("image:1", payload.location());
        assertEquals("image/png", payload.mediaType());
        assertEquals(120, payload.width());
        assertEquals(80, payload.height());
        assertTrue(payload.note().contains("image:1") && payload.note().contains("120×80"), payload.note());
        byte[] png = payload.data();
        assertTrue(png.length > 8 && png[0] == (byte) 0x89 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G',
                "输出必须是 PNG 字节");
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(decoded);
        assertEquals(120, decoded.getWidth());
        assertEquals(80, decoded.getHeight());
        assertTrue(result.coverage().contains("image:1") && result.coverage().contains("1 张"), result.coverage());
        assertTrue(result.note().contains("无排版引擎") || result.note().contains("不生成整页截图"), result.note());
        assertTrue(java.util.Arrays.equals(sourceBefore, Files.readAllBytes(file)), "视觉提取只读，不得改动源文件");
        // 只读提取不应在目录中留下缓存/图片文件
        try (var listing = Files.list(tempDir)) {
            assertEquals(1, listing.count(), "视觉提取不得写盘、缓存或生成新文件");
        }

        DocumentVisualResult scaled = render(file, "image:1", 4, 2400, 0);
        assertEquals(1, scaled.images().size());
        DocumentVisualPayload small = scaled.images().get(0);
        assertTrue(small.width() <= 120 && small.height() <= 80);
        assertTrue((long) small.width() * small.height() <= 2400, "缩放后像素数必须 <= maxPixelsPerImage");
        assertEquals(60, small.width());
        assertEquals(40, small.height());
        BufferedImage smallDecoded = ImageIO.read(new ByteArrayInputStream(small.data()));
        assertEquals(small.width(), smallDecoded.getWidth());
        assertEquals(small.height(), smallDecoded.getHeight());
        assertTrue(small.note().contains("缩放为 60×40"), small.note());
    }

    @Test
    void extractsImageRangesRespectsMaxImagesAndScaledImageBudget() throws Exception {
        Path file = WordTestDocuments.twoImages(tempDir, "two-images.docx");
        DocumentVisualResult both = render(file, "images:1-2", 4, 4_000_000, 0);
        assertEquals(2, both.images().size());
        assertEquals(java.util.List.of("image:1", "image:2"),
                both.images().stream().map(DocumentVisualPayload::location).toList());
        assertEquals(120, both.images().get(0).width());
        assertEquals(80, both.images().get(0).height());
        assertEquals(80, both.images().get(1).width());
        assertEquals(60, both.images().get(1).height());
        assertTrue(both.missing().isEmpty(), both.missing().toString());

        DocumentVisualResult second = render(file, "image:2", 4, 4_000_000, 0);
        assertEquals(1, second.images().size());
        assertEquals("image:2", second.images().get(0).location());
        assertEquals(80, second.images().get(0).width());

        // maxImages=1：只返回第一张，并明确说明剩余被跳过
        DocumentVisualResult limited = render(file, "images:1-2", 1, 4_000_000, 0);
        assertEquals(1, limited.images().size());
        assertEquals("image:1", limited.images().get(0).location());
        assertTrue(limited.missing().stream().anyMatch(text -> text.contains("maxImages=1") && text.contains("image:2")),
                limited.missing().toString());
        assertTrue(limited.coverage().contains("images:1-1") || limited.coverage().contains("image:1"), limited.coverage());

        // 范围越过已有图片数：返回存在的图片，缺失部分明确说明
        DocumentVisualResult partial = render(file, "images:1-5", 4, 4_000_000, 0);
        assertEquals(2, partial.images().size());
        assertTrue(partial.missing().stream().anyMatch(text -> text.contains("image:3-5") && text.contains("不存在")),
                partial.missing().toString());

        // 两张图都按 maxPixels 约束缩放
        DocumentVisualResult pixelBudget = render(file, "images:1-2", 4, 2400, 0);
        assertEquals(2, pixelBudget.images().size());
        for (DocumentVisualPayload payload : pixelBudget.images()) {
            assertTrue((long) payload.width() * payload.height() <= 2400,
                    payload.location() + " 像素超限: " + payload.width() + "x" + payload.height());
            assertTrue(payload.width() > 0 && payload.height() > 0);
            assertNotNull(ImageIO.read(new ByteArrayInputStream(payload.data())));
        }
        assertEquals(60, pixelBudget.images().get(0).width());
        assertEquals(40, pixelBudget.images().get(0).height());
        assertTrue(pixelBudget.images().get(1).width() < 80);

        // 空 location 默认取全部内嵌图片
        DocumentVisualResult all = render(file, "", 4, 4_000_000, 0);
        assertEquals(2, all.images().size());

        SprigException missingIndex = assertThrows(SprigException.class, () -> render(file, "image:3", 4, 0, 0));
        assertTrue(missingIndex.getMessage().contains("不存在") && missingIndex.getMessage().contains("2 张"),
                missingIndex.getMessage());
        assertThrows(SprigException.class, () -> render(file, "images:2-1", 4, 0, 0));
        assertThrows(SprigException.class, () -> render(file, "image:0", 4, 0, 0));
    }

    @Test
    void totalByteBudgetReportsMissingInsteadOfSilentDrop() throws Exception {
        Path file = WordTestDocuments.rich(tempDir, "rich.docx");
        DocumentVisualResult noRoom = render(file, "image:1", 4, 4_000_000, 50);
        assertTrue(noRoom.images().isEmpty(), "PNG 超出 maxTotalBytes 时不得返回超预算图片");
        assertTrue(noRoom.missing().stream().anyMatch(text -> text.contains("image:1") && text.contains("maxTotalBytes")),
                noRoom.missing().toString());
        assertTrue(noRoom.coverage().contains("返回 0 张"), noRoom.coverage());

        // 多图总量预算：第一张放得下、第二张放不下时明确列入 missing
        Path two = WordTestDocuments.twoImages(tempDir, "two-budget.docx");
        DocumentVisualResult all = render(two, "images:1-2", 4, 4_000_000, 0);
        int firstSize = all.images().get(0).data().length;
        DocumentVisualResult tight = render(two, "images:1-2", 4, 4_000_000, firstSize + 1);
        assertEquals(1, tight.images().size(), "只应返回预算内的第一张");
        assertTrue(tight.missing().stream().anyMatch(text -> text.contains("image:2") && text.contains("maxTotalBytes")),
                tight.missing().toString());
    }

    @Test
    void rejectsPageLocationsUnsupportedLocationsAndDocumentsWithoutImages() throws Exception {
        Path rich = WordTestDocuments.rich(tempDir, "rich.docx");
        SprigException page = assertThrows(SprigException.class, () -> render(rich, "page:1", 4, 0, 0));
        assertTrue(page.getMessage().contains("排版") && page.getMessage().contains("整页"), page.getMessage());
        assertTrue(page.getMessage().contains("page:1") && page.getMessage().contains("image:N"), page.getMessage());
        SprigException pages = assertThrows(SprigException.class, () -> render(rich, "pages:1-2", 4, 0, 0));
        assertTrue(pages.getMessage().contains("整页"), pages.getMessage());

        SprigException paragraph = assertThrows(SprigException.class, () -> render(rich, "paragraph:1", 4, 0, 0));
        assertTrue(paragraph.getMessage().contains("仅支持") && paragraph.getMessage().contains("image:N"),
                paragraph.getMessage());
        assertThrows(SprigException.class, () -> render(rich, "cover", 4, 0, 0));
        assertThrows(SprigException.class, () -> adapter.renderVisual(rich, DocumentFormat.DOC,
                new DocumentVisualRequest("image:1", 4, 0, 0)));

        Path noImage = WordTestDocuments.longDocument(tempDir, "no-image.docx");
        SprigException none = assertThrows(SprigException.class, () -> render(noImage, "image:1", 4, 0, 0));
        assertTrue(none.getMessage().contains("没有内嵌图片") || none.getMessage().contains("不存在"), none.getMessage());
        SprigException emptyAll = assertThrows(SprigException.class, () -> render(noImage, "", 4, 0, 0));
        assertTrue(emptyAll.getMessage().contains("没有内嵌图片"), emptyAll.getMessage());
        assertThrows(SprigException.class, () -> render(noImage, "page:1", 4, 0, 0));

        // 含活动内容的文档仍可只读提取图片，但 note/missing 明示未执行任何指令
        Path active = WordTestDocuments.withActiveContent(rich, tempDir.resolve("active-visual.docx"));
        DocumentVisualResult activeResult = render(active, "image:1", 4, 0, 0);
        assertEquals(1, activeResult.images().size());
        assertTrue(activeResult.missing().stream().anyMatch(text -> text.contains("活动内容")),
                activeResult.missing().toString());
        assertTrue(activeResult.note().contains("未执行"), activeResult.note());
    }
}
