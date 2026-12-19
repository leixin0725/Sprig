package com.sprig.document.pdf;

import com.sprig.document.support.TextSlicing;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;

/**
 * 文字层抽取与提示语。单页抽取失败只影响该页，由调用方写入 missing，不把整个文档判成损坏。
 */
final class PdfText {

    private static final String CONTROL_CHARS = "[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F\\u007F]";

    record PageText(int page, String text, String error, boolean garbled, String caution, boolean drawing) {
        boolean failed() {
            return error != null;
        }

        boolean hasText() {
            return error == null && !text.isEmpty();
        }
    }

    private PdfText() {
    }

    static PageText extract(PDDocument document, int page) {
        return extract(document, page, new PDFTextStripper());
    }

    static PageText read(PDDocument document, int page) {
        return extract(document, page, new PdfReadingStripper());
    }

    private static PageText extract(PDDocument document, int page, PDFTextStripper stripper) {
        try {
            stripper.setSortByPosition(true);
            stripper.setStartPage(page);
            stripper.setEndPage(page);
            String raw = stripper.getText(document);
            String normalized = TextSlicing.normalizeNewlines(raw == null ? "" : raw);
            boolean garbled = looksGarbled(normalized);
            String cleaned = normalized.replaceAll(CONTROL_CHARS, "").strip();
            if (stripper instanceof PdfReadingStripper reading) {
                return new PageText(page, cleaned, null,
                        garbled || cleaned.codePoints().anyMatch(PdfReadingStripper::privateUse),
                        reading.caution(), reading.hasDrawing());
            }
            return new PageText(page, cleaned, null, garbled, "", false);
        } catch (IOException | RuntimeException ex) {
            return new PageText(page, "", PdfFiles.friendly(ex), false, "", false);
        }
    }

    /** 有文字层的页若含替换符、私有区字符或异常控制字符，提示可能乱码；是否命中由调用方决定。 */
    static boolean looksGarbled(String text) {
        int replacement = 0;
        int controls = 0;
        int privateUse = 0;
        int visible = 0;
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint)) {
                continue;
            }
            visible++;
            if (codePoint == 0xFFFD) {
                replacement++;
            } else if (codePoint >= 0xE000 && codePoint <= 0xF8FF) {
                privateUse++;
            } else if (Character.isISOControl(codePoint)) {
                controls++;
            }
        }
        return replacement > 0 || controls > 0 || (privateUse > 0 && (privateUse >= 3 || privateUse * 5 >= visible));
    }

    static String noTextMessage(int page) {
        return "第 " + page + " 页无文字层，可用 mode=visual, location=page:" + page + " 进一步识别";
    }

    static String extractFailedMessage(int page) {
        return "第 " + page + " 页文字抽取失败（可能乱码或字体缺少 Unicode 映射），可用 mode=visual, location=page:" + page
                + " 进一步识别";
    }

    static String garbledMessage(int page) {
        return "第 " + page + " 页抽取文本含替换字符或异常字符，可能乱码；可用 mode=visual, location=page:" + page + " 核对";
    }
}
