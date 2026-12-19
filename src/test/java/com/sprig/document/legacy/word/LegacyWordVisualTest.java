package com.sprig.document.legacy.word;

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
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 旧版 DOC 视觉输入测试：HWPF 能稳定取出的内嵌 PNG 支持 image:N / images:N-M；page:N 明确拒绝；缺失/超预算列入 missing。
 */
class LegacyWordVisualTest {

    @TempDir
    Path tempDir;

    private final LegacyWordAdapter adapter = new LegacyWordAdapter();

    private DocumentVisualResult render(Path file, String location, int maxImages, int maxPixels, int maxTotalBytes) {
        return adapter.renderVisual(file, DocumentFormat.DOC,
                new DocumentVisualRequest(location, maxImages, maxPixels, maxTotalBytes));
    }

    @Test
    void extractsEmbeddedPngAndScalesByMaxPixels() throws Exception {
        Path doc = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        DocumentVisualResult result = render(doc, "image:1", 4, 4_000_000, 0);
        assertEquals(DocumentFormat.DOC, result.format());
        assertEquals("", result.version());
        assertEquals(1, result.images().size());
        assertTrue(result.missing().isEmpty(), result.missing().toString());
        DocumentVisualPayload payload = result.images().get(0);
        assertEquals("image:1", payload.location());
        assertEquals("image/png", payload.mediaType());
        assertEquals(120, payload.width());
        assertEquals(80, payload.height());
        assertTrue(payload.note().contains("旧版 DOC") && payload.note().contains("120×80"), payload.note());
        byte[] png = payload.data();
        assertTrue(png.length > 8 && png[0] == (byte) 0x89 && png[1] == 'P' && png[2] == 'N' && png[3] == 'G');
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(decoded);
        assertEquals(120, decoded.getWidth());
        assertEquals(80, decoded.getHeight());
        assertTrue(result.coverage().contains("image:1") && result.coverage().contains("HWPF 共识别 1 张"),
                result.coverage());
        assertTrue(result.note().contains("无排版引擎"), result.note());

        DocumentVisualResult scaled = render(doc, "image:1", 4, 2400, 0);
        assertEquals(1, scaled.images().size());
        DocumentVisualPayload small = scaled.images().get(0);
        assertEquals(60, small.width());
        assertEquals(40, small.height());
        assertTrue((long) small.width() * small.height() <= 2400);
        BufferedImage smallDecoded = ImageIO.read(new ByteArrayInputStream(small.data()));
        assertEquals(60, smallDecoded.getWidth());
        assertEquals(40, smallDecoded.getHeight());
        assertTrue(small.note().contains("缩放为 60×40"), small.note());

        // 空 location 默认尝试取全部内嵌图片
        DocumentVisualResult all = render(doc, "", 4, 4_000_000, 0);
        assertEquals(1, all.images().size());
    }

    @Test
    void rejectsPageLocationsRangesAndReportsMissingOrBudgetedImages() throws Exception {
        Path doc = LegacyWordTestDocuments.writeBase(tempDir, "legacy.doc");
        SprigException page = assertThrows(SprigException.class, () -> render(doc, "page:1", 4, 0, 0));
        assertTrue(page.getMessage().contains("旧版 DOC") && page.getMessage().contains("排版")
                && page.getMessage().contains("整页"), page.getMessage());
        assertTrue(page.getMessage().contains("page:1") && page.getMessage().contains("image:N"), page.getMessage());
        SprigException pages = assertThrows(SprigException.class, () -> render(doc, "pages:1-2", 4, 0, 0));
        assertTrue(pages.getMessage().contains("整页"), pages.getMessage());

        SprigException paragraph = assertThrows(SprigException.class, () -> render(doc, "paragraph:1", 4, 0, 0));
        assertTrue(paragraph.getMessage().contains("仅支持") && paragraph.getMessage().contains("image:N"),
                paragraph.getMessage());
        assertThrows(SprigException.class, () -> render(doc, "cover", 4, 0, 0));
        assertThrows(SprigException.class, () -> adapter.renderVisual(doc, DocumentFormat.DOCX,
                new DocumentVisualRequest("image:1", 4, 0, 0)));

        DocumentVisualResult partial = render(doc, "images:1-3", 4, 4_000_000, 0);
        assertEquals(1, partial.images().size());
        assertTrue(partial.missing().stream().anyMatch(text -> text.contains("image:2-3") && text.contains("不存在")),
                partial.missing().toString());
        assertTrue(partial.coverage().contains("image:1") || partial.coverage().contains("images:1-1"),
                partial.coverage());

        SprigException missing = assertThrows(SprigException.class, () -> render(doc, "image:2", 4, 0, 0));
        assertTrue(missing.getMessage().contains("不存在") && missing.getMessage().contains("1 张"),
                missing.getMessage());
        assertThrows(SprigException.class, () -> render(doc, "images:2-1", 4, 0, 0));
        assertThrows(SprigException.class, () -> render(doc, "image:0", 4, 0, 0));

        DocumentVisualResult noRoom = render(doc, "image:1", 4, 4_000_000, 50);
        assertTrue(noRoom.images().isEmpty(), "PNG 超出 maxTotalBytes 时不得返回超预算图片");
        assertTrue(noRoom.missing().stream().anyMatch(text -> text.contains("image:1") && text.contains("maxTotalBytes")),
                noRoom.missing().toString());
        assertTrue(noRoom.coverage().contains("返回 0 张"), noRoom.coverage());
    }

    @Test
    void extractsImagesFromMacroDocumentReadOnlyWithWarning() throws Exception {
        Path macro = LegacyWordTestDocuments.writeMacroVariant(tempDir, "legacy-macro.doc");
        DocumentVisualResult result = render(macro, "image:1", 4, 4_000_000, 0);
        assertEquals(1, result.images().size());
        assertEquals("image:1", result.images().get(0).location());
        assertTrue(result.missing().stream().anyMatch(text -> text.contains("宏或活动内容")),
                result.missing().toString());
        assertTrue(result.note().contains("未执行"), result.note());
        assertNotNull(ImageIO.read(new ByteArrayInputStream(result.images().get(0).data())));
    }
}
