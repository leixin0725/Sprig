package com.sprig.document.pdf;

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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfVisualRenderTest {

    @TempDir
    Path dir;

    private final PdfAdapter adapter = new PdfAdapter();

    @Test
    void renderPngRespectsPixelBudgetAndReportsPdfBoxCoverage() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentVisualRequest request = new DocumentVisualRequest("pages:1-2", 4, 200_000, 12 * 1024 * 1024);
        DocumentVisualResult result = adapter.renderVisual(pdf, DocumentFormat.PDF, request);
        assertEquals(DocumentFormat.PDF, result.format());
        assertEquals("", result.version(), "version 由 DocumentService 填写");
        assertEquals(2, result.images().size());
        assertTrue(result.missing().isEmpty(), result.missing().toString());
        assertEquals(List.of("page:1", "page:2"),
                result.images().stream().map(DocumentVisualPayload::location).toList());
        assertTrue(result.coverage().contains("PDFBox"), result.coverage());
        assertTrue(result.coverage().contains("物理页 1-2 / 共 20 页"), result.coverage());
        assertTrue(result.coverage().contains("实际返回 2 张 PNG"), result.coverage());
        assertTrue(result.note().contains("PDFBox"));
        assertTrue(result.note().contains("仅用于本次模型输入"));
        assertTrue(result.note().contains("不写入缓存、日志或磁盘"));
        assertFalse(result.note().contains("扫描"), "有文字层的页不应误报扫描页: " + result.note());

        long totalBytes = 0;
        for (DocumentVisualPayload payload : result.images()) {
            assertEquals("image/png", payload.mediaType());
            assertTrue(payload.note().contains("模型输入"));
            assertTrue(payload.data().length > 0);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(payload.data()));
            assertNotNull(decoded, "返回的字节应是可解码 PNG");
            assertEquals(payload.width(), decoded.getWidth());
            assertEquals(payload.height(), decoded.getHeight());
            long pixels = (long) decoded.getWidth() * decoded.getHeight();
            assertTrue(pixels <= 200_000, "像素不应超过 maxPixelsPerImage: " + pixels);
            assertTrue(pixels > 150_000, "应按像素预算尽量渲染清晰: " + pixels);
            totalBytes += payload.data().length;
        }
        assertTrue(totalBytes <= 12 * 1024 * 1024);

        DocumentVisualResult fullDpi = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("page:1", 4, 4_000_000, 12 * 1024 * 1024));
        assertEquals(1, fullDpi.images().size());
        DocumentVisualPayload pageOne = fullDpi.images().get(0);
        assertTrue(pageOne.width() >= 1180 && pageOne.width() <= 1200, "A4 在 144 DPI 下宽度约 1190: " + pageOne.width());
        assertTrue(pageOne.height() >= 1670 && pageOne.height() <= 1690, "A4 在 144 DPI 下高度约 1683: " + pageOne.height());
        long fullPixels = (long) pageOne.width() * pageOne.height();
        assertTrue(fullPixels <= 4_000_000);
        assertTrue(fullDpi.coverage().contains("144 DPI"), fullDpi.coverage());
        BufferedImage decodedFull = ImageIO.read(new ByteArrayInputStream(pageOne.data()));
        assertEquals(pageOne.width(), decodedFull.getWidth());
        assertEquals(pageOne.height(), decodedFull.getHeight());
    }

    @Test
    void largePageLowersDpiToHonourPixelCap() throws Exception {
        Path pdf = PdfTestFixtures.largePagePdf(dir.resolve("large-page.pdf"), 2000f, 3000f);
        DocumentVisualResult result = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("page:1", 4, 500_000, 12 * 1024 * 1024));
        assertEquals(1, result.images().size());
        DocumentVisualPayload payload = result.images().get(0);
        long pixels = (long) payload.width() * payload.height();
        assertTrue(pixels <= 500_000, "大页面必须按像素上限降低 DPI: " + payload.width() + "x" + payload.height());
        assertTrue(pixels > 450_000, "应尽量利用像素预算: " + pixels);
        assertEquals(2.0 / 3.0, payload.width() / (double) payload.height(), 0.01, "应保持页面宽高比");
        assertFalse(result.coverage().contains("144 DPI"), "大页面不应仍报告 144 DPI: " + result.coverage());
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(payload.data()));
        assertEquals(payload.width(), decoded.getWidth());
        assertEquals(payload.height(), decoded.getHeight());
    }

    @Test
    void maxImagesAndOutOfRangePagesAreReportedInMissing() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentVisualResult capped = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("pages:18-22", 2, 4_000_000, 12 * 1024 * 1024));
        assertEquals(List.of("page:18", "page:19"),
                capped.images().stream().map(DocumentVisualPayload::location).toList());
        assertTrue(capped.missing().stream().anyMatch(text -> text.contains("第 21-22 页超出文档范围")),
                capped.missing().toString());
        assertTrue(capped.missing().stream().anyMatch(text -> text.contains("第 20 页超出本次最多 2 张的渲染上限")),
                capped.missing().toString());

        DocumentVisualResult beyond = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("page:99", 4, 4_000_000, 12 * 1024 * 1024));
        assertTrue(beyond.images().isEmpty());
        assertTrue(beyond.missing().stream().anyMatch(text -> text.contains("第 99 页超出文档范围（共 20 页）")),
                beyond.missing().toString());
        assertTrue(beyond.coverage().contains("超出范围"), beyond.coverage());

        DocumentVisualResult many = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("pages:1-10", 2, 4_000_000, 12 * 1024 * 1024));
        assertEquals(2, many.images().size());
        assertTrue(many.missing().stream().anyMatch(text -> text.contains("第 3-10 页超出本次最多 2 张的渲染上限")),
                many.missing().toString());

        DocumentVisualResult defaultPage = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("", 4, 4_000_000, 12 * 1024 * 1024));
        assertEquals(List.of("page:1"),
                defaultPage.images().stream().map(DocumentVisualPayload::location).toList());
    }

    @Test
    void totalByteBudgetIsNeverExceeded() throws Exception {
        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        DocumentVisualResult single = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("page:1", 4, 4_000_000, 12 * 1024 * 1024));
        int firstPageBytes = single.images().get(0).data().length;
        assertTrue(firstPageBytes > 1024);

        DocumentVisualResult exact = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("pages:1-2", 4, 4_000_000, firstPageBytes));
        assertEquals(1, exact.images().size(), "第二页放不下时应只返回第一页: " + exact.missing());
        assertEquals("page:1", exact.images().get(0).location());
        int total = exact.images().stream().mapToInt(payload -> payload.data().length).sum();
        assertTrue(total <= firstPageBytes, "总字节不应超过 maxTotalBytes: " + total + " > " + firstPageBytes);
        assertTrue(exact.missing().stream().anyMatch(text -> text.contains("总字节预算已用尽")),
                exact.missing().toString());
        assertTrue(exact.coverage().contains("计划渲染 2 张，实际返回 1 张"), exact.coverage());

        DocumentVisualResult tiny = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("page:1", 4, 4_000_000, 100));
        assertTrue(tiny.images().isEmpty(), "100 字节预算不可能容纳整页 PNG");
        assertTrue(tiny.missing().stream().anyMatch(text -> text.contains("总字节预算") && text.contains("未返回该页")),
                tiny.missing().toString());
    }

    @Test
    void scannedPagesNoteModelInputOnlyAndRenderWritesNothingToDisk() throws Exception {
        Path pdf = PdfTestFixtures.scannedPdf(dir.resolve("scan.pdf"));
        List<String> before = listDir();
        DocumentVisualResult result = adapter.renderVisual(pdf, DocumentFormat.PDF,
                new DocumentVisualRequest("pages:1-2", 2, 1_000_000, 12 * 1024 * 1024));
        List<String> after = listDir();
        assertEquals(before, after, "视觉渲染不得在本地留下任何持久文件");

        assertEquals(2, result.images().size());
        assertTrue(result.note().contains("无文字层"), result.note());
        assertTrue(result.note().contains("扫描"), result.note());
        assertTrue(result.note().contains("仅用于本次模型输入"), result.note());
        assertTrue(result.note().contains("不写入缓存、日志或磁盘"), result.note());
        assertTrue(result.coverage().contains("PDFBox"));
        assertTrue(result.coverage().contains("物理页 1-2 / 共 2 页"));
        for (DocumentVisualPayload payload : result.images()) {
            assertTrue(payload.note().contains("模型输入"), payload.note());
            assertTrue(payload.note().contains("扫描"), payload.note());
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(payload.data()));
            assertNotNull(decoded);
            assertEquals(payload.width(), decoded.getWidth());
            assertEquals(payload.height(), decoded.getHeight());
            assertTrue((long) decoded.getWidth() * decoded.getHeight() <= 1_000_000);
        }
    }

    @Test
    void signedPdfIsRenderableButInvalidEncryptedAndCorruptAreRejected() throws Exception {
        Path signed = PdfTestFixtures.signedPdf(dir.resolve("signed.pdf"));
        DocumentVisualResult signedResult = adapter.renderVisual(signed, DocumentFormat.PDF,
                new DocumentVisualRequest("page:1", 4, 400_000, 12 * 1024 * 1024));
        assertEquals(1, signedResult.images().size(), "只读视觉渲染不受签名限制");

        Path pdf = PdfTestFixtures.bookmarkedPdf(dir.resolve("book.pdf"));
        for (String location : List.of("chapter:1", "page:0", "pages:5-3", "pages:1-2-3")) {
            SprigException error = assertThrows(SprigException.class, () -> adapter.renderVisual(pdf,
                    DocumentFormat.PDF, new DocumentVisualRequest(location, 4, 4_000_000, 12 * 1024 * 1024)),
                    "location=" + location);
            assertNotNull(error.getMessage());
        }
        Path encrypted = PdfTestFixtures.encryptedPdf(dir.resolve("enc.pdf"), true);
        SprigException encryptedError = assertThrows(SprigException.class, () -> adapter.renderVisual(encrypted,
                DocumentFormat.PDF, DocumentVisualRequest.parse("page:1")));
        assertTrue(encryptedError.getMessage().contains("加密"), encryptedError.getMessage());
        Path corrupt = PdfTestFixtures.corruptPdf(dir.resolve("corrupt.pdf"));
        SprigException corruptError = assertThrows(SprigException.class, () -> adapter.renderVisual(corrupt,
                DocumentFormat.PDF, DocumentVisualRequest.parse("page:1")));
        assertTrue(corruptError.getMessage().contains("损坏") || corruptError.getMessage().contains("解析"),
                corruptError.getMessage());
    }

    private List<String> listDir() throws Exception {
        try (Stream<Path> paths = Files.list(dir)) {
            return paths.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }
}
