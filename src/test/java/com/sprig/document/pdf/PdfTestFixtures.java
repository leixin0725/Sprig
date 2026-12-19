package com.sprig.document.pdf;

import com.sprig.domain.document.BackupMode;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.apache.pdfbox.pdmodel.common.PDPageLabels;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDPushButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 程序化生成 PDF 样本与构造变更请求；只依赖 PDFBox 与测试临时目录，不依赖仓库外资源。 */
final class PdfTestFixtures {

    private PdfTestFixtures() {
    }

    static PDType0Font font(PDDocument document, boolean subset) throws IOException {
        InputStream stream = PdfAdapter.class.getResourceAsStream("/reading/fonts/SprigSC400.ttf");
        assertNotNull(stream, "测试需要类路径字体 /reading/fonts/SprigSC400.ttf");
        try (InputStream in = stream) {
            return PDType0Font.load(document, in, subset);
        }
    }

    /** 用 SprigSC400 子集字体写多页文本 PDF；每页字符串按行绘制，字体大小随行数自动缩小以落在页面内。 */
    static Path textPdf(Path out, String title, List<String> pageTexts) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDType0Font font = font(document, true);
            for (String pageText : pageTexts) {
                PDPage page = new PDPage(PDRectangle.A4);
                document.addPage(page);
                drawLines(document, page, font, pageText);
            }
            if (title != null && !title.isBlank()) {
                document.getDocumentInformation().setTitle(title);
            }
            document.save(out.toFile());
        }
        return out;
    }

    private static void drawLines(PDDocument document, PDPage page, PDType0Font font, String pageText)
            throws IOException {
        String[] lines = pageText == null ? new String[0] : pageText.split("\n", -1);
        List<String> visible = new ArrayList<>();
        for (String line : lines) {
            if (!line.isEmpty()) {
                visible.add(line);
            }
        }
        if (visible.isEmpty()) {
            return;
        }
        float leading = Math.min(12f, 760f / visible.size());
        float fontSize = Math.min(10f, leading * 0.82f);
        float y = 800f;
        try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
            for (String line : visible) {
                stream.beginText();
                stream.setFont(font, fontSize);
                stream.newLineAtOffset(40f, y);
                stream.showText(line);
                stream.endText();
                y -= leading;
            }
        }
    }

    /** 20 页、中文正文、9 个书签（含嵌套）、印刷页标签 P1-P20 的样本。 */
    static Path bookmarkedPdf(Path out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDType0Font font = font(document, true);
            for (int page = 1; page <= 20; page++) {
                PDPage pdfPage = new PDPage(PDRectangle.A4);
                document.addPage(pdfPage);
                String line;
                if (page == 12) {
                    line = "第 12 页 实验数据 第六章 结论 公式";
                } else if (page == 13) {
                    line = "第 13 页 后续正文 实验数据";
                } else {
                    line = "第 " + page + " 页 普通章节内容";
                }
                drawLines(document, pdfPage, font, line);
            }
            document.getDocumentInformation().setTitle("测试文档：第六章样本");
            document.getDocumentInformation().setAuthor("Sprig 测试");
            PDPageLabels labels = new PDPageLabels(document);
            PDPageLabelRange range = new PDPageLabelRange();
            range.setStyle(PDPageLabelRange.STYLE_DECIMAL);
            range.setStart(1);
            range.setPrefix("P");
            labels.setLabelItem(0, range);
            document.getDocumentCatalog().setPageLabels(labels);
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            PDOutlineItem chapter1 = bookmark(document, "第一章 绪论", 1);
            outline.addLast(chapter1);
            PDOutlineItem chapter6 = bookmark(document, "第六章 结论", 12);
            chapter6.addLast(bookmark(document, "6.1 实验数据", 13));
            outline.addLast(chapter6);
            outline.addLast(bookmark(document, "附录 公式表", 20));
            document.save(out.toFile());
        }
        return out;
    }

    private static PDOutlineItem bookmark(PDDocument document, String title, int physicalPage) {
        PDPageFitDestination destination = new PDPageFitDestination();
        destination.setPage(document.getPage(physicalPage - 1));
        PDOutlineItem item = new PDOutlineItem();
        item.setTitle(title);
        item.setDestination(destination);
        return item;
    }

    /** 一个有效书签 + 一个没有目标页的坏书签，用于验证目录解析容错。 */
    static Path outlineWithProblemsPdf(Path out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDType0Font font = font(document, true);
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            drawLines(document, page, font, "第一页 正文 有效书签目标");
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            outline.addLast(bookmark(document, "有效书签", 1));
            PDOutlineItem broken = new PDOutlineItem();
            broken.setTitle("坏书签 无目标");
            outline.addLast(broken);
            document.save(out.toFile());
        }
        return out;
    }

    /** 大量书签样本，用于验证概览在预算内截断书签并明确标记未列全。 */
    static Path manyBookmarksPdf(Path out, int count) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDType0Font font = font(document, true);
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            drawLines(document, page, font, "第一页 多书签样本文本");
            PDDocumentOutline outline = new PDDocumentOutline();
            document.getDocumentCatalog().setDocumentOutline(outline);
            for (int index = 1; index <= count; index++) {
                outline.addLast(bookmark(document, "目录条目" + index + " 这是一个用于验证概览书签预算的较长标题", 1));
            }
            document.save(out.toFile());
        }
        return out;
    }

    /** 600 页长文档：第 12、112、589 页含“第六章”，其余页只含各自页码与“普通内容”。 */
    static Path largeSearchPdf(Path out) throws IOException {
        List<String> pages = new ArrayList<>();
        for (int page = 1; page <= 600; page++) {
            String tail = (page == 12 || page == 112 || page == 589) ? "第六章 结论" : "其他章节";
            pages.add("第" + page + "页 普通内容 " + tail);
        }
        return textPdf(out, "六百页样本", pages);
    }

    static String longLine(int index) {
        return "第" + index + "段 " + "实验数据".repeat(10) + "公式。";
    }

    /** 单页超长正文：140 行，约 6600+ 字符，用于验证按字符偏移续读。 */
    static Path longPagePdf(Path out) throws IOException {
        StringBuilder builder = new StringBuilder();
        for (int index = 1; index <= 140; index++) {
            if (index > 1) {
                builder.append('\n');
            }
            builder.append(longLine(index));
        }
        return textPdf(out, "长页样本", List.of(builder.toString()));
    }

    /** 90 行受控文本，不依赖自动换行，便于精确比较续读拼接结果。 */
    static Path multiPageLongPdf(Path out, int pageCount, int linesPerPage) throws IOException {
        List<String> pages = new ArrayList<>();
        for (int page = 1; page <= pageCount; page++) {
            StringBuilder builder = new StringBuilder();
            for (int line = 1; line <= linesPerPage; line++) {
                if (line > 1) {
                    builder.append('\n');
                }
                builder.append("P").append(page).append("-L").append(line).append(" 实验数据与公式说明用于续读测试。");
            }
            pages.add(builder.toString());
        }
        return textPdf(out, "多页长文", pages);
    }

    /** 只有图片、没有文字层的两页样本。 */
    static Path scannedPdf(Path out) throws IOException {
        BufferedImage image = new BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(238, 242, 250));
            graphics.fillRect(0, 0, 320, 200);
            graphics.setColor(new Color(40, 70, 130));
            graphics.fillOval(40, 40, 120, 90);
            graphics.fillRect(180, 60, 100, 30);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        try (PDDocument document = new PDDocument()) {
            for (int page = 1; page <= 2; page++) {
                PDPage pdfPage = new PDPage(PDRectangle.A4);
                document.addPage(pdfPage);
                PDImageXObject xObject = PDImageXObject.createFromByteArray(document, png.toByteArray(), "scan-" + page);
                try (PDPageContentStream stream = new PDPageContentStream(document, pdfPage)) {
                    stream.drawImage(xObject, 80, 500, 420, 260);
                }
            }
            document.getDocumentInformation().setTitle("扫描件样本");
            document.save(out.toFile());
        }
        return out;
    }

    /** 大页面样本（2000 x 3000 pt），用于验证像素上限会压低 DPI。 */
    static Path largePagePdf(Path out, float widthPt, float heightPt) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(widthPt, heightPt));
            document.addPage(page);
            PDType0Font font = font(document, true);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(font, 24f);
                stream.newLineAtOffset(60f, heightPt - 80f);
                stream.showText("大页面实验数据");
                stream.endText();
            }
            document.save(out.toFile());
        }
        return out;
    }

    static Path encryptedPdf(Path out, boolean userPassword) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDType0Font font = font(document, true);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(font, 12f);
                stream.newLineAtOffset(56f, 780f);
                stream.showText("加密文档不应被读取");
                stream.endText();
            }
            document.protect(new StandardProtectionPolicy("owner-secret", userPassword ? "user-secret" : "",
                    new AccessPermission()));
            document.save(out.toFile());
        }
        return out;
    }

    /** 带真实签名字典（PDFBox addSignature + 占位签名内容）的样本。 */
    static Path signedPdf(Path out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDType0Font font = font(document, true);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(font, 12f);
                stream.newLineAtOffset(56f, 780f);
                stream.showText("已签名样本 实验数据");
                stream.endText();
            }
            PDSignature signature = new PDSignature();
            signature.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            signature.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            signature.setName("测试签署人");
            signature.setReason("单元测试签名样本");
            document.addSignature(signature, content -> "签名占位内容".getBytes(StandardCharsets.UTF_8));
            document.save(out.toFile());
        }
        return out;
    }

    /** 仅有未签名签名域的表单样本。 */
    static Path unsignedSignaturePdf(Path out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDType0Font font = font(document, true);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(font, 12f);
                stream.newLineAtOffset(56f, 780f);
                stream.showText("含未签名签名域的样本");
                stream.endText();
            }
            PDAcroForm form = new PDAcroForm(document);
            document.getDocumentCatalog().setAcroForm(form);
            PDSignatureField field = new PDSignatureField(form);
            field.setPartialName("签名栏");
            form.getFields().add(field);
            PDAnnotationWidget widget = field.getWidgets().get(0);
            widget.setRectangle(new PDRectangle(360, 60, 150, 40));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            document.save(out.toFile());
        }
        return out;
    }

    /**
     * 普通 AcroForm 样本：文本“姓名”（空）、“备注”（keep me）、“只读备注”（只读 fixed）、
     * 复选框“同意”（/AP /N 含 Yes/Off，未勾选）、按钮“提交按钮”（不支持填写的类型）。默认字体 Helvetica。
     */
    static Path formPdf(Path out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 14f);
                stream.newLineAtOffset(56f, 790f);
                stream.showText("PDF form sample");
                stream.endText();
            }
            document.getDocumentInformation().setTitle("表单样本");
            PDAcroForm form = new PDAcroForm(document);
            document.getDocumentCatalog().setAcroForm(form);
            PDResources resources = new PDResources();
            resources.put(COSName.getPDFName("Helv"), new PDType1Font(Standard14Fonts.FontName.HELVETICA));
            form.setDefaultResources(resources);
            form.setDefaultAppearance("/Helv 0 Tf 0 g");
            addTextField(document, form, page, "姓名", 100, 700, 220, 24);
            PDTextField note = addTextField(document, form, page, "备注", 100, 650, 220, 24);
            note.setValue("keep me");
            PDTextField readOnly = addTextField(document, form, page, "只读备注", 100, 600, 220, 24);
            readOnly.setValue("fixed");
            readOnly.setReadOnly(true);
            addCheckBox(document, form, page, "同意", 100, 550, 24, 24);
            PDPushButton button = new PDPushButton(form);
            button.setPartialName("提交按钮");
            form.getFields().add(button);
            document.save(out.toFile());
        }
        return out;
    }

    private static PDTextField addTextField(PDDocument document, PDAcroForm form, PDPage page, String name,
                                            float x, float y, float width, float height) throws IOException {
        PDTextField field = new PDTextField(form);
        field.setPartialName(name);
        form.getFields().add(field);
        PDAnnotationWidget widget = field.getWidgets().get(0);
        widget.setRectangle(new PDRectangle(x, y, width, height));
        widget.setPage(page);
        page.getAnnotations().add(widget);
        return field;
    }

    /** 最小表单：只有一个文本字段，未设置 /DR 与 /DA，用于验证填写器自行注入字体与外观。 */
    static Path formWithoutAppearancePdf(Path out) throws IOException {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText();
                stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f);
                stream.newLineAtOffset(56f, 780f);
                stream.showText("No DA form sample");
                stream.endText();
            }
            PDAcroForm form = new PDAcroForm(document);
            document.getDocumentCatalog().setAcroForm(form);
            PDTextField field = new PDTextField(form);
            field.setPartialName("姓名");
            form.getFields().add(field);
            PDAnnotationWidget widget = field.getWidgets().get(0);
            widget.setRectangle(new PDRectangle(100, 700, 220, 24));
            widget.setPage(page);
            page.getAnnotations().add(widget);
            document.save(out.toFile());
        }
        return out;
    }

    private static void addCheckBox(PDDocument document, PDAcroForm form, PDPage page, String name,
                                    float x, float y, float width, float height) throws IOException {
        PDCheckBox box = new PDCheckBox(form);
        box.setPartialName(name);
        form.getFields().add(box);
        PDAnnotationWidget widget = box.getWidgets().get(0);
        widget.setRectangle(new PDRectangle(x, y, width, height));
        widget.setPage(page);
        page.getAnnotations().add(widget);
        PDAppearanceDictionary appearance = new PDAppearanceDictionary();
        COSDictionary normal = new COSDictionary();
        COSStream on = document.getDocument().createCOSStream();
        COSStream off = document.getDocument().createCOSStream();
        normal.setItem(COSName.getPDFName("Yes"), on);
        normal.setItem(COSName.Off, off);
        appearance.getCOSObject().setItem(COSName.N, normal);
        widget.setAppearance(appearance);
    }

    /** 有 %PDF- 魔数但 trailer/根对象缺失的损坏文件。 */
    static Path corruptPdf(Path out) throws IOException {
        return Files.writeString(out, "%PDF-1.7\nthis is not a real pdf body\n");
    }

    static Path notPdf(Path out) throws IOException {
        return Files.writeString(out, "这不是 PDF 文件");
    }

    static Path emptyPdf(Path out) throws IOException {
        return Files.write(out, new byte[0]);
    }

    static Path emptyTemp(Path dir, String name) throws IOException {
        return Files.write(dir.resolve(name), new byte[0]);
    }

    /** 与 DocumentService 一致：先创建空的临时输出文件，适配器可覆盖写入。 */
    static Path tempOutput(Path dir, String name) throws IOException {
        return Files.write(dir.resolve(name), new byte[0]);
    }

    static List<String> pageTexts(Path pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            List<String> texts = new ArrayList<>();
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setSortByPosition(true);
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                texts.add(stripper.getText(document).replace("\r\n", "\n").replace('\r', '\n').strip());
            }
            return texts;
        }
    }

    static String allText(Path pdf) throws IOException {
        return String.join("\n", pageTexts(pdf));
    }

    static String withoutWhitespace(String text) {
        StringBuilder builder = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (Character.isWhitespace(codePoint) || codePoint == 0x00A0) {
                continue;
            }
            builder.appendCodePoint(codePoint);
        }
        return builder.toString();
    }

    static DocumentMutationRequest createRequest(String targetPath, String title, String text) {
        return new DocumentMutationRequest("", "create", "", "", null, text,
                title == null ? Map.of() : Map.of("title", title), List.of(), List.of(), List.of(),
                targetPath, BackupMode.AUTO, false);
    }

    static DocumentMutationRequest extractRequest(String path, String targetPath, List<String> pages) {
        return new DocumentMutationRequest(path, "extract_pages", "", "", null, null, Map.of(), pages,
                List.of(), List.of(), targetPath, BackupMode.AUTO, false);
    }

    static DocumentMutationRequest mergeRequest(String path, String targetPath, List<String> sourcePaths) {
        return new DocumentMutationRequest(path, "merge_pages", "", "", null, null, Map.of(), List.of(),
                sourcePaths, List.of(), targetPath, BackupMode.AUTO, false);
    }

    static DocumentMutationRequest reorderRequest(String path, String targetPath, List<String> pages) {
        return new DocumentMutationRequest(path, "reorder_pages", "", "", null, null, Map.of(), pages,
                List.of(), List.of(), targetPath, BackupMode.AUTO, false);
    }

    static DocumentMutationRequest fillRequest(String path, String location, String newValue,
                                               String expectedOldValue, Map<String, String> values) {
        return new DocumentMutationRequest(path, "fill_form", "", location, expectedOldValue, newValue,
                values, List.of(), List.of(), List.of(), "", BackupMode.AUTO, false);
    }
}
