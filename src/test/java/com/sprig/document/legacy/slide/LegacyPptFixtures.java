package com.sprig.document.legacy.slide;

import org.apache.poi.hslf.usermodel.HSLFGroupShape;
import org.apache.poi.hslf.usermodel.HSLFPictureData;
import org.apache.poi.hslf.usermodel.HSLFPictureShape;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTable;
import org.apache.poi.hslf.usermodel.HSLFTextParagraph;
import org.apache.poi.hslf.usermodel.HSLFTextBox;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.sl.usermodel.PictureData;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 测试夹具：用 HSLF 在 @TempDir 中生成简单旧版 PPT（中文标题/正文/表格/图片/组合），并构造损坏/加密/宏样本。 */
final class LegacyPptFixtures {

    static final String SLIDE1_BODY = "要点一：旧版正文 Alpha\n要点二：表格与图片\n要点三：用于搜索定位";
    static final String SLIDE2_BODY = "Alpha 关键字在第二页正文中\n普通文本段落";
    static final String GROUP_TEXT = "组合内文字 GroupWord";

    private LegacyPptFixtures() {
    }

    static void createDeck(Path out) throws IOException {
        try (HSLFSlideShow show = new HSLFSlideShow()) {
            HSLFSlide s1 = show.createSlide();
            title(s1, "旧版标题一");
            body(s1, 60, 120, 500, 230, SLIDE1_BODY);
            s1.getTextParagraphs();
            HSLFTable table = s1.createTable(2, 3);
            table.setAnchor(new Rectangle2D.Double(40, 370, 400, 100));
            String[][] cells = {{"项目", "Q1", "Q2"}, {"营收", "120", "150"}};
            for (int r = 0; r < 2; r++) {
                for (int c = 0; c < 3; c++) {
                    table.getCell(r, c).setText(cells[r][c]);
                }
            }
            HSLFPictureData picture = show.addPicture(png(160, 100), PictureData.PictureType.PNG);
            HSLFPictureShape pictureShape = s1.createPicture(picture);
            pictureShape.setAnchor(new Rectangle2D.Double(520, 40, 160, 100));

            HSLFGroupShape group = s1.createGroup();
            group.setAnchor(new Rectangle2D.Double(480, 300, 220, 120));
            group.setInteriorAnchor(new Rectangle2D.Double(0, 0, 220, 120));
            HSLFTextBox groupText = group.createTextBox();
            groupText.setAnchor(new Rectangle2D.Double(10, 10, 200, 50));
            groupText.setText(GROUP_TEXT);

            HSLFSlide s2 = show.createSlide();
            title(s2, "第二页 · Alpha 检索");
            body(s2, 60, 120, 500, 200, SLIDE2_BODY);

            HSLFSlide s3 = show.createSlide();
            title(s3, "第三页 · 空页");
            try (OutputStream stream = Files.newOutputStream(out)) {
                show.write(stream);
            }
        }
    }

    static void createPagedDeck(Path out) throws IOException {
        try (HSLFSlideShow show = new HSLFSlideShow()) {
            HSLFSlide first = show.createSlide();
            title(first, "长页旧版标题");
            StringBuilder longBody = new StringBuilder();
            for (int i = 1; i <= 14; i++) {
                if (i > 1) {
                    longBody.append('\n');
                }
                longBody.append("第 ").append(i).append(" 条旧版要点：这是一段用于字符预算续读测试的中文正文内容，确保单页明显超过五百字符。");
            }
            body(first, 50, 120, 620, 390, longBody.toString());
            for (int n = 2; n <= 4; n++) {
                HSLFSlide slide = show.createSlide();
                title(slide, "旧版第 " + n + " 页标题");
                body(slide, 60, 120, 560, 260,
                        "第 " + n + " 页要点一：用于分页与续读测试的说明文字内容\n"
                                + "第 " + n + " 页要点二：继续补充一些正文以便占用字符预算\n"
                                + "第 " + n + " 页要点三：Alpha 关键字只在正文出现\n"
                                + "第 " + n + " 页要点四：再补充一行用于触发页边界续读的正文");
            }
            try (OutputStream stream = Files.newOutputStream(out)) {
                show.write(stream);
            }
        }
    }

    private static void title(HSLFSlide slide, String text) {
        HSLFTextBox title = slide.addTitle();
        title.setAnchor(new Rectangle2D.Double(36, 20, 648, 80));
        title.setText(text);
    }

    private static void body(HSLFSlide slide, double x, double y, double width, double height, String text) {
        HSLFTextBox box = slide.createTextBox();
        box.setAnchor(new Rectangle2D.Double(x, y, width, height));
        box.setText(text);
        for (HSLFTextParagraph paragraph : box.getTextParagraphs()) {
            if (!paragraph.getTextRuns().isEmpty()) {
                paragraph.getTextRuns().get(0).setFontSize(20.0);
            }
        }
    }

    static byte[] png(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(40, 120, 200));
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.WHITE);
            graphics.fillRect(width / 5, height / 4, width / 3, height / 3);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static void writeMacroCopy(Path source, Path target) throws IOException {
        // POIFSFileSystem(File, false) 会在原文件上就地分配块；先复制到临时文件，避免把源样本也改成宏文档。
        Path work = Files.createTempFile("sprig-legacy-macro-", ".ppt");
        try {
            Files.copy(source, work, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            try (POIFSFileSystem fs = new POIFSFileSystem(work.toFile(), false)) {
                fs.getRoot().createDirectory("_VBA_PROJECT_CUR");
                try (OutputStream out = Files.newOutputStream(target)) {
                    fs.writeFilesystem(out);
                }
            }
        } finally {
            Files.deleteIfExists(work);
        }
    }

    static void writeFakeEncryptedOle(Path target) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.getRoot().createDocument("EncryptionInfo", new ByteArrayInputStream(new byte[64]));
            fs.getRoot().createDocument("EncryptedPackage", new ByteArrayInputStream("not really encrypted".getBytes(StandardCharsets.UTF_8)));
            try (OutputStream out = Files.newOutputStream(target)) {
                fs.writeFilesystem(out);
            }
        }
    }

    static void writeTruncated(Path source, Path target) throws IOException {
        byte[] bytes = Files.readAllBytes(source);
        Files.write(target, java.util.Arrays.copyOf(bytes, Math.max(16, bytes.length / 3)));
    }
}
