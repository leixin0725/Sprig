package com.sprig.document.pdf;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class PdfAdaptiveReadingTest {
    @Test
    void symbolRecoveryIsFontSpecific() {
        assertEquals("χ", PdfReadingStripper.symbol("SymbolMT", '\uf063'));
        assertEquals("σ", PdfReadingStripper.symbol("SymbolMT", '\uf073'));
        assertEquals("α", PdfReadingStripper.symbol("SymbolMT", '\uf061'));
        assertEquals("⋯", PdfReadingStripper.symbol("MT-Extra", '\uf04c'));
        assertEquals("\uf04c", PdfReadingStripper.symbol("Calibri", '\uf04c'));
        assertEquals("μ", PdfReadingStripper.symbol("SymbolMT", '\uf06d'));
        assertEquals("χ", PdfReadingStripper.symbol("SymbolMT", 'χ'));
    }

    @Test
    void scriptsBindRegardlessOfDrawingOrderAndRawTextIsUnchanged() throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            try (var stream = new PDPageContentStream(document, page)) {
                draw(stream, "2", 12, 124, 714);
                draw(stream, "1", 12, 115, 693);
                draw(stream, "X", 20, 100, 700);
                draw(stream, "=", 20, 145, 700);
                draw(stream, "12", 20, 170, 700);
            }
            String original = PdfText.extract(document, 1).text();
            String read = PdfText.read(document, 1).text();
            assertTrue(read.contains("X_1^2"), read);
            assertTrue(read.contains("12"));
            assertFalse(original.contains("X_1^2"));
            assertEquals(original, PdfText.extract(document, 1).text());
        }
    }

    @Test
    void blankAndScannedPagesAreDistinct() throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage();
            document.addPage(page);
            assertFalse(PdfText.read(document, 1).drawing());
            try (var stream = new PDPageContentStream(document, page)) {
                var image = new java.awt.image.BufferedImage(20, 20, java.awt.image.BufferedImage.TYPE_INT_RGB);
                stream.drawImage(org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(document, image),
                        20, 20, 400, 400);
            }
            var read = PdfText.read(document, 1);
            assertTrue(read.drawing());
            assertFalse(read.hasText());
            assertTrue(read.caution().contains("图形"));
        }
    }

    @Test
    void compressesOnlyConsecutivePageNumbers() {
        var hints = new PdfPageHints();
        for (int n : new int[]{4, 5, 6, 11}) {
            hints.add(new PdfText.PageText(n, "x", null, false, "公式结构待核对", true));
        }
        assertEquals(1, hints.messages().size());
        assertTrue(hints.messages().getFirst().contains("4-6,11"));
    }

    private void draw(PDPageContentStream stream, String text, int size, int x, int y) throws IOException {
        stream.beginText();
        stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), size);
        stream.newLineAtOffset(x, y);
        stream.showText(text);
        stream.endText();
    }
}
