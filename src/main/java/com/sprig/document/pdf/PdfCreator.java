package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.document.support.TextSlicing;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯文本新建 A4 多页 PDF：按行与空行分段、自动折行，仅使用并子集嵌入 SprigSC400。
 * 写入前以实际编码检测缺字；写入后重新打开，抽取全部文字去空白比对输入，确保中文真实渲染而不是空成功。
 */
final class PdfCreator {

    private static final float MARGIN_X = 56f;
    private static final float MARGIN_Y = 56f;
    private static final float BODY_SIZE = 12f;
    private static final float TITLE_SIZE = 20f;
    private static final float BODY_LEADING = 19.2f;
    private static final float TITLE_LEADING = 30f;
    private static final float CONTENT_WIDTH = PDRectangle.A4.getWidth() - MARGIN_X * 2;

    DocumentMutationDraft create(Path tempOutput, DocumentMutationRequest request) {
        String rawText = request.newValue();
        if (rawText == null || rawText.isBlank()) {
            throw new SprigException("新建 PDF 需要提供非空的 newValue 纯文本内容");
        }
        String text = normalizeText(rawText);
        String title = normalizeTitle(request.values().get("title"));
        int pages;
        try (PDDocument document = new PDDocument()) {
            PDType0Font font = PdfFonts.loadSubset(document);
            validateGlyphs(font, title, text);
            pages = writeContent(document, font, title, text);
            if (!title.isEmpty()) {
                document.getDocumentInformation().setTitle(title);
            }
            document.getDocumentInformation().setCreator("Sprig");
            PdfFiles.save(document, tempOutput);
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, tempOutput);
        }
        return verify(tempOutput, request, title, text, pages);
    }

    private static String normalizeText(String raw) {
        String text = TextSlicing.normalizeNewlines(raw).replace("\t", "    ");
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (codePoint == '\n' || codePoint == '\r') {
                continue;
            }
            if (Character.isISOControl(codePoint)) {
                throw new SprigException("newValue 含不可打印控制字符 U+" + String.format("%04X", codePoint)
                        + "，无法排版；请先移除该字符");
            }
        }
        return text.strip();
    }

    private static String normalizeTitle(String raw) {
        if (raw == null) {
            return "";
        }
        String flat = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').strip();
        StringBuilder builder = new StringBuilder(flat.length());
        for (int index = 0; index < flat.length(); ) {
            int codePoint = flat.codePointAt(index);
            index += Character.charCount(codePoint);
            if (!Character.isISOControl(codePoint)) {
                builder.appendCodePoint(codePoint);
            }
        }
        return builder.toString().strip();
    }

    private static void validateGlyphs(PDType0Font font, String title, String text) {
        List<Integer> missing = new ArrayList<>(PdfFonts.missingCodePoints(font, title));
        for (Integer codePoint : PdfFonts.missingCodePoints(font, text)) {
            if (!missing.contains(codePoint)) {
                missing.add(codePoint);
            }
        }
        if (!missing.isEmpty()) {
            throw new SprigException("字体 SprigSC400 缺字，无法生成 PDF：" + PdfFonts.describeMissing(missing, 8)
                    + "；请移除或替换这些字符后重试");
        }
    }

    private static int writeContent(PDDocument document, PDType0Font font, String title, String text) {
        PageWriter writer = new PageWriter(document, font);
        try {
            if (!title.isEmpty()) {
                for (String line : wrap(title, font, TITLE_SIZE, CONTENT_WIDTH)) {
                    writer.writeLine(line, TITLE_SIZE, TITLE_LEADING);
                }
                writer.addGap(BODY_LEADING * 0.6f);
            }
            for (String paragraph : text.split("\n", -1)) {
                if (paragraph.isBlank()) {
                    writer.addGap(BODY_LEADING * 0.55f);
                    continue;
                }
                for (String line : wrap(paragraph, font, BODY_SIZE, CONTENT_WIDTH)) {
                    writer.writeLine(line, BODY_SIZE, BODY_LEADING);
                }
            }
        } finally {
            writer.close();
        }
        return writer.pageCount();
    }

    /** 中文逐字折行、拉丁词优先在空格处断；优先在句读后断、避免行首闭标点，并保护代理对。 */
    private static List<String> wrap(String paragraph, PDType0Font font, float fontSize, float maxWidth) {
        List<String> lines = new ArrayList<>();
        String rest = paragraph.stripTrailing();
        while (!rest.isEmpty()) {
            if (widthOf(font, fontSize, rest) <= maxWidth) {
                lines.add(rest);
                break;
            }
            int fit = fittingPrefix(rest, font, fontSize, maxWidth);
            if (fit <= 0) {
                fit = rest.offsetByCodePoints(0, 1);
            }
            if (fit >= rest.length()) {
                lines.add(rest);
                break;
            }
            int breakAt = chooseBreak(rest, fit);
            String head = rest.substring(0, breakAt).stripTrailing();
            if (head.isEmpty()) {
                breakAt = rest.offsetByCodePoints(0, 1);
                head = rest.substring(0, breakAt);
            }
            lines.add(head);
            rest = rest.substring(breakAt).stripLeading();
        }
        return lines;
    }

    private static int fittingPrefix(String text, PDType0Font font, float fontSize, float maxWidth) {
        int codePointCount = text.codePointCount(0, text.length());
        int low = 0;
        int high = codePointCount;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            int end = text.offsetByCodePoints(0, mid);
            if (widthOf(font, fontSize, text.substring(0, end)) <= maxWidth) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return low == 0 ? 0 : text.offsetByCodePoints(0, low);
    }

    private static int chooseBreak(String text, int fit) {
        int breakAt = Math.min(fit, text.length() - 1);
        while (breakAt > 1 && isClosingPunctuation(text.charAt(breakAt))) {
            breakAt--;
        }
        while (breakAt > 1 && isOpeningPunctuation(text.charAt(breakAt - 1))) {
            breakAt--;
        }
        int windowStart = Math.max(1, breakAt - 16);
        for (int index = breakAt - 1; index >= windowStart; index--) {
            if (isBreakable(text.charAt(index))) {
                return index + 1;
            }
        }
        return breakAt;
    }

    private static boolean isClosingPunctuation(char ch) {
        return "。，、；：！？）》」』】〉".indexOf(ch) >= 0;
    }

    private static boolean isOpeningPunctuation(char ch) {
        return "（《「『【〈".indexOf(ch) >= 0;
    }

    private static boolean isBreakable(char ch) {
        return ch == ' ' || ch == '\t' || ch == '。' || ch == '！' || ch == '？' || ch == '；' || ch == '，'
                || ch == '、' || ch == '：' || ch == ';' || ch == ',' || ch == ':';
    }

    private static float widthOf(PDType0Font font, float fontSize, String text) {
        try {
            return font.getStringWidth(text) / 1000f * fontSize;
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("计算文本宽度失败：" + PdfFiles.friendly(ex), ex);
        }
    }

    private DocumentMutationDraft verify(Path tempOutput, DocumentMutationRequest request, String title, String text,
                                         int expectedPages) {
        String expected = squash(title + text);
        int pages;
        try (PDDocument check = PdfFiles.open(tempOutput)) {
            pages = check.getNumberOfPages();
            if (pages != expectedPages) {
                throw new SprigException("新建 PDF 回读校验失败：写入 " + expectedPages + " 页，重新打开为 " + pages + " 页");
            }
            StringBuilder extracted = new StringBuilder();
            for (int page = 1; page <= pages; page++) {
                PdfText.PageText pageText = PdfText.extract(check, page);
                if (pageText.failed()) {
                    throw new SprigException("新建 PDF 回读校验失败：第 " + page + " 页无法抽取文字（"
                            + pageText.error() + "）");
                }
                extracted.append(pageText.text());
            }
            String actual = squash(extracted.toString());
            if (!actual.equals(expected)) {
                throw new SprigException("新建 PDF 回读校验失败：重新抽取的文字与输入不一致（可能字体缺字或编码异常）；期望 "
                        + expected.length() + " 字，实际 " + actual.length() + " 字");
            }
            requireEmbeddedFont(check);
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, tempOutput);
        }
        String target = request.effectiveTarget();
        String where = target.isBlank() ? "新建 PDF" : target;
        String summary = "已新建 PDF 并写入 " + where + "，共 " + pages + " 页"
                + (title.isEmpty() ? "" : "，标题『" + TextSlicing.singleLine(title, 40) + "』");
        List<String> warnings = List.of(
                "新建 PDF 为纯文本自动排版（按行与空行分段、自动折行），不还原表格、图片、公式排版或原字体；仅使用 SprigSC400 覆盖的字符");
        List<String> invariants = List.of(
                "重新打开核对：共 " + pages + " 页；逐页抽取文字并去除空白后与输入" + (title.isEmpty() ? "正文" : "标题及正文")
                        + "完全一致（" + expected.length() + " 字）",
                "页面字体资源含已嵌入的 SprigSC400 子集字体");
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    private static void requireEmbeddedFont(PDDocument document) {
        boolean embedded = false;
        for (PDPage page : document.getPages()) {
            PDResources resources = page.getResources();
            if (resources == null) {
                continue;
            }
            for (COSName name : resources.getFontNames()) {
                try {
                    PDFont font = resources.getFont(name);
                    if (font != null && font.getName() != null && font.getName().contains("SprigSC400")
                            && font.isEmbedded()) {
                        embedded = true;
                    }
                } catch (IOException | RuntimeException ex) {
                    throw new SprigException("新建 PDF 回读校验失败：无法读取页面字体资源（"
                            + PdfFiles.friendly(ex) + "）", ex);
                }
            }
        }
        if (!embedded) {
            throw new SprigException("新建 PDF 回读校验失败：未检测到已嵌入的 SprigSC400 子集字体");
        }
    }

    /** 去空白后比对：折行只插入换行与空格，不影响文本内容。 */
    private static String squash(String text) {
        StringBuilder builder = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint) || codePoint == 0x00A0 || codePoint == 0xFEFF) {
                continue;
            }
            builder.appendCodePoint(codePoint);
        }
        return builder.toString();
    }

    /** A4 纵向分页写入器：内容接近下边距时开新页，标题与正文共用一个字体子集。 */
    private static final class PageWriter {

        private final PDDocument document;
        private final PDType0Font font;
        private PDPageContentStream stream;
        private float baseline;
        private int pages;

        private PageWriter(PDDocument document, PDType0Font font) {
            this.document = document;
            this.font = font;
        }

        int pageCount() {
            return pages;
        }

        void writeLine(String line, float fontSize, float leading) {
            if (stream == null || baseline - leading < MARGIN_Y) {
                newPage();
            }
            try {
                stream.beginText();
                stream.setFont(font, fontSize);
                stream.newLineAtOffset(MARGIN_X, baseline);
                stream.showText(line);
                stream.endText();
            } catch (IOException ex) {
                throw new SprigException("写入 PDF 正文失败：" + PdfFiles.friendly(ex), ex);
            }
            baseline -= leading;
        }

        void addGap(float gap) {
            baseline -= gap;
        }

        private void newPage() {
            closeCurrentStream();
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try {
                stream = new PDPageContentStream(document, page);
            } catch (IOException ex) {
                throw new SprigException("创建 PDF 页面失败：" + PdfFiles.friendly(ex), ex);
            }
            baseline = PDRectangle.A4.getHeight() - MARGIN_Y - BODY_SIZE;
            pages++;
        }

        private void closeCurrentStream() {
            if (stream == null) {
                return;
            }
            try {
                stream.close();
            } catch (IOException ex) {
                throw new SprigException("关闭 PDF 页面失败：" + PdfFiles.friendly(ex), ex);
            } finally {
                stream = null;
            }
        }

        void close() {
            if (stream == null) {
                return;
            }
            try {
                stream.close();
            } catch (IOException ignored) {
                // 主流程已经失败或即将保存；此处关闭失败不覆盖原始异常。
            } finally {
                stream = null;
            }
        }
    }
}
