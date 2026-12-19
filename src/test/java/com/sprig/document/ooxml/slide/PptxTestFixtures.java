package com.sprig.document.ooxml.slide;

import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.sl.usermodel.ShapeType;
import org.apache.poi.xddf.usermodel.chart.AxisCrosses;
import org.apache.poi.xddf.usermodel.chart.AxisPosition;
import org.apache.poi.xddf.usermodel.chart.BarDirection;
import org.apache.poi.xddf.usermodel.chart.ChartTypes;
import org.apache.poi.xddf.usermodel.chart.XDDFBarChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFCategoryAxis;
import org.apache.poi.xddf.usermodel.chart.XDDFChartData;
import org.apache.poi.xddf.usermodel.chart.XDDFDataSourcesFactory;
import org.apache.poi.xddf.usermodel.chart.XDDFValueAxis;
import org.apache.poi.xslf.usermodel.SlideLayout;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFAutoShape;
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFSlideLayout;
import org.apache.poi.xslf.usermodel.XSLFSlideMaster;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xslf.usermodel.XSLFTextBox;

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
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** 测试夹具：用 POI 在 @TempDir 中程序生成 PPTX（含中文、多段、表格、图片、图表、组合、备注）。 */
final class PptxTestFixtures {

    static final String SIMPLE_OLD = "可替换的原始文本";
    static final String SIMPLE_NEW = "更新后的文本";
    static final String MULTI_RUN_OLD = "旧文本加粗强调";
    static final String MULTI_PARA_OLD = "第一段 Alpha\n第二段内容";
    static final String OVERFLOW_OLD = "短";

    private PptxTestFixtures() {
    }

    static void createRichDeck(Path out) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow()) {
            XSLFSlideLayout content = layout(show, SlideLayout.TITLE_AND_CONTENT);
            XSLFSlide s1 = show.createSlide(content);
            title(s1).setText("年度总结");
            fillBullets(body(s1), List.of("营收同比增长 20%", "Alpha 项目按期交付", "成本保持稳定"));
            XSLFNotes notes = show.getNotesSlide(s1);
            notesBody(notes).setText("第一页备注：Alpha 关键字出现在备注中\n第二行备注");
            XSLFTable table = s1.createTable(2, 3);
            table.setAnchor(new Rectangle2D.Double(40, 300, 360, 90));
            String[][] cells = {{"项目", "Q1", "Q2"}, {"营收 Alpha", "120", "150"}};
            for (int r = 0; r < 2; r++) {
                for (int c = 0; c < 3; c++) {
                    table.getCell(r, c).setText(cells[r][c]);
                }
            }
            XSLFPictureData picture = show.addPicture(png(160, 100), PictureData.PictureType.PNG);
            XSLFPictureShape pictureShape = s1.createPicture(picture);
            pictureShape.setAnchor(new Rectangle2D.Double(540, 30, 160, 100));
            addChart(show, s1);

            XSLFSlide s2 = show.createSlide(content);
            title(s2).setText("第二页 · 表格与文本");
            fillBullets(body(s2), List.of("Alpha 关键字在正文中", "多段文本示例"));
            XSLFTextBox simple = s2.createTextBox();
            simple.setAnchor(new Rectangle2D.Double(60, 400, 400, 70));
            XSLFTextRun simpleRun = firstRun(simple);
            simpleRun.setText(SIMPLE_OLD);
            simpleRun.setFontSize(24.0);
            simpleRun.setBold(true);
            simpleRun.setFontColor(new Color(10, 90, 180));
            simpleRun.setFontFamily("Microsoft YaHei");

            XSLFSlide s3 = show.createSlide(content);
            title(s3).setText("第三页 · 样式与溢出");
            fillBullets(body(s3), List.of("第三页正文"));
            XSLFTextBox multiRun = s3.createTextBox();
            multiRun.setAnchor(new Rectangle2D.Double(60, 170, 360, 70));
            XSLFTextParagraph multiParagraph = firstParagraph(multiRun);
            XSLFTextRun runOne = firstRun(multiRun);
            runOne.setText("旧文本");
            runOne.setFontSize(28.0);
            runOne.setBold(true);
            runOne.setFontColor(new Color(10, 90, 180));
            runOne.setFontFamily("Microsoft YaHei");
            XSLFTextRun runTwo = multiParagraph.addNewTextRun();
            runTwo.setText("加粗强调");
            runTwo.setFontSize(16.0);
            runTwo.setItalic(true);
            runTwo.setFontColor(Color.RED);

            XSLFTextBox multiPara = s3.createTextBox();
            multiPara.setAnchor(new Rectangle2D.Double(60, 260, 360, 110));
            XSLFTextRun first = firstRun(multiPara);
            first.setText("第一段 Alpha");
            first.setFontSize(18.0);
            XSLFTextParagraph paraTwo = multiPara.addNewTextParagraph();
            XSLFTextRun second = paraTwo.addNewTextRun();
            second.setText("第二段内容");
            second.setFontSize(16.0);
            second.setItalic(true);

            XSLFTextBox tiny = s3.createTextBox();
            tiny.setAnchor(new Rectangle2D.Double(60, 400, 120, 30));
            XSLFTextRun tinyRun = firstRun(tiny);
            tinyRun.setText(OVERFLOW_OLD);
            tinyRun.setFontSize(12.0);

            XSLFGroupShape group = s3.createGroup();
            group.setAnchor(new Rectangle2D.Double(460, 250, 220, 120));
            group.setInteriorAnchor(new Rectangle2D.Double(0, 0, 220, 120));
            XSLFTextBox groupText = group.createTextBox();
            groupText.setAnchor(new Rectangle2D.Double(10, 10, 200, 50));
            groupText.setText("组合内文字 GroupWord");

            write(show, out);
        }
    }

    private static void addChart(XMLSlideShow show, XSLFSlide slide) {
        XSLFChart chart = show.createChart();
        slide.addChart(chart, new Rectangle2D.Double(430, 210, 260, 150));
        chart.setTitleText("季度营收");
        XDDFCategoryAxis category = chart.createCategoryAxis(AxisPosition.BOTTOM);
        XDDFValueAxis value = chart.createValueAxis(AxisPosition.LEFT);
        value.setCrosses(AxisCrosses.AUTO_ZERO);
        XDDFChartData data = chart.createData(ChartTypes.BAR, category, value);
        ((XDDFBarChartData) data).setBarDirection(BarDirection.COL);
        String[] categories = {"一季度", "二季度", "三季度"};
        data.addSeries(XDDFDataSourcesFactory.fromArray(categories),
                XDDFDataSourcesFactory.fromArray(new Double[]{120.0, 150.0, 130.0})).setTitle("营收");
        data.addSeries(XDDFDataSourcesFactory.fromArray(categories),
                XDDFDataSourcesFactory.fromArray(new Double[]{80.0, 90.5, 85.0})).setTitle("成本");
        chart.plot(data);
        // POI 默认会把 Excel 数据工作簿写进 ppt/embeddings（会被 ContainerSecurity 判为活动内容）；清空后仅保留图表缓存。
        chart.setWorkbook(null);
    }

    /** 5 页：第 1 页很长（单页即超 500 字符），第 2-5 页中等长度，用于整页优先/字符偏移/页边界续读。 */
    static void createPagedDeck(Path out) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow()) {
            XSLFSlideLayout content = layout(show, SlideLayout.TITLE_AND_CONTENT);
            XSLFSlide first = show.createSlide(content);
            title(first).setText("长页标题");
            List<String> longBullets = new ArrayList<>();
            for (int i = 1; i <= 16; i++) {
                longBullets.add("第 " + i + " 条要点：这是一段用于字符预算续读测试的中文正文内容，确保单页明显超过五百字符。");
            }
            fillBullets(body(first), longBullets);
            notesBody(show.getNotesSlide(first)).setText("长页备注：Alpha 关键字在这里。");

            for (int n = 2; n <= 5; n++) {
                XSLFSlide slide = show.createSlide(content);
                title(slide).setText("第 " + n + " 页标题");
                fillBullets(body(slide), List.of(
                        "第 " + n + " 页要点一：用于分页与续读测试的说明文字内容",
                        "第 " + n + " 页要点二：Alpha 关键字只在正文出现",
                        "第 " + n + " 页要点三：继续补充一些正文以便占用字符预算"));
                notesBody(show.getNotesSlide(slide)).setText("第 " + n + " 页备注：页面边界续读样例");
            }
            write(show, out);
        }
    }

    /** 1 页：只有标题与一个没有系列数据的图表，用于验证图表缓存缺失进入 missing。 */
    static void createEmptyChartDeck(Path out) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow()) {
            XSLFSlide slide = show.createSlide(layout(show, SlideLayout.TITLE_AND_CONTENT));
            title(slide).setText("空图表页");
            fillBullets(body(slide), List.of("图表没有可读系列"));
            XSLFChart chart = show.createChart();
            slide.addChart(chart, new Rectangle2D.Double(80, 250, 500, 220));
            chart.setTitleText("空数据图表");
            chart.setWorkbook(null);
            write(show, out);
        }
    }

    /** 14 页仅标题页，概览文本超过 500 字符，用于验证概览续读。 */
    static void createManyTitlesDeck(Path out) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow()) {
            XSLFSlideLayout titleOnly = layout(show, SlideLayout.TITLE_ONLY);
            for (int n = 1; n <= 14; n++) {
                XSLFSlide slide = show.createSlide(titleOnly);
                title(slide).setText("第 " + n + " 页概览标题");
            }
            write(show, out);
        }
    }

    /** 3 页中文视觉样本：默认主题字体（未显式指定中文字体）+ 一个带填充与中文的矩形，用于渲染回退验证。 */
    static void createVisualDeck(Path out) throws IOException {
        try (XMLSlideShow show = new XMLSlideShow()) {
            XSLFSlideLayout content = layout(show, SlideLayout.TITLE_AND_CONTENT);
            for (int n = 1; n <= 3; n++) {
                XSLFSlide slide = show.createSlide(content);
                title(slide).setText(n == 1 ? "中文视觉标题" : "第 " + n + " 页视觉标题");
                fillBullets(body(slide), List.of("第 " + n + " 页中文正文，用于检查中文字体回退渲染", "第二行要点文字"));
                if (n == 1) {
                    XSLFAutoShape shape = slide.createAutoShape();
                    shape.setShapeType(ShapeType.RECT);
                    shape.setAnchor(new Rectangle2D.Double(440, 300, 200, 100));
                    shape.setFillColor(new Color(30, 120, 200));
                    shape.setLineColor(new Color(10, 60, 120));
                    shape.setText("中文形状");
                }
            }
            write(show, out);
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

    static XSLFSlideLayout layout(XMLSlideShow show, SlideLayout type) {
        for (XSLFSlideMaster master : show.getSlideMasters()) {
            for (XSLFSlideLayout candidate : master.getSlideLayouts()) {
                if (candidate.getType() == type) {
                    return candidate;
                }
            }
        }
        return null;
    }

    static XSLFTextShape title(XSLFSlide slide) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && isTitle(text.getPlaceholder())) {
                return text;
            }
        }
        throw new IllegalStateException("no title placeholder");
    }

    static XSLFTextShape body(XSLFSlide slide) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && (text.getPlaceholder() == Placeholder.BODY
                    || text.getPlaceholder() == Placeholder.CONTENT)) {
                return text;
            }
        }
        throw new IllegalStateException("no body placeholder");
    }

    static boolean isTitle(Placeholder placeholder) {
        return placeholder == Placeholder.TITLE || placeholder == Placeholder.CENTERED_TITLE
                || placeholder == Placeholder.VERTICAL_TEXT_TITLE;
    }

    static XSLFTextShape notesBody(XSLFNotes notes) {
        for (XSLFShape shape : notes.getShapes()) {
            if (shape instanceof XSLFTextShape text && text.getPlaceholder() == Placeholder.BODY) {
                return text;
            }
        }
        throw new IllegalStateException("no notes body placeholder");
    }

    /** createTextBox() 已带一个空段落；复用该段落才能构造「单段单 run」样本。 */
    static XSLFTextParagraph firstParagraph(XSLFTextShape shape) {
        List<XSLFTextParagraph> paragraphs = shape.getTextParagraphs();
        return paragraphs.isEmpty() ? shape.addNewTextParagraph() : paragraphs.get(0);
    }

    /** createTextBox() 的首段已带一个空 run；复用它才能构造单 run 样本。 */
    static XSLFTextRun firstRun(XSLFTextShape shape) {
        XSLFTextParagraph paragraph = firstParagraph(shape);
        return paragraph.getTextRuns().isEmpty() ? paragraph.addNewTextRun() : paragraph.getTextRuns().get(0);
    }

    static void fillBullets(XSLFTextShape body, List<String> bullets) {
        body.clearText();
        for (String bullet : bullets) {
            XSLFTextParagraph paragraph = body.addNewTextParagraph();
            paragraph.setBullet(true);
            paragraph.addNewTextRun().setText(bullet);
        }
    }

    static void write(XMLSlideShow show, Path out) throws IOException {
        try (OutputStream stream = Files.newOutputStream(out)) {
            show.write(stream);
        }
    }

    /** 复制 ZIP 并追加条目（或按 remove 删除），用于构造宏/ActiveX/嵌入对象等安全检查样本。 */
    static void rewriteZip(Path source, Path target, String extraName, byte[] extraBytes, String removeName)
            throws IOException {
        try (ZipFile zip = new ZipFile(source.toFile());
             ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || entry.getName().equals(removeName)) {
                    continue;
                }
                ZipEntry copy = new ZipEntry(entry.getName());
                out.putNextEntry(copy);
                try (var in = zip.getInputStream(entry)) {
                    if (extraName != null && entry.getName().equals("[Content_Types].xml")) {
                        // 新增的 ZIP 条目必须带 ContentType，否则 POI 打开时会以 OPC 规则 M.1.14 拒绝整个包。
                        String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        String override = "<Override PartName=\"/" + extraName + "\" ContentType=\""
                                + contentTypeFor(extraName) + "\"/>";
                        if (!xml.contains("PartName=\"/" + extraName + "\"")) {
                            xml = xml.replace("</Types>", override + "</Types>");
                        }
                        out.write(xml.getBytes(StandardCharsets.UTF_8));
                    } else {
                        in.transferTo(out);
                    }
                }
                out.closeEntry();
            }
            if (extraName != null) {
                ZipEntry extra = new ZipEntry(extraName);
                out.putNextEntry(extra);
                out.write(extraBytes == null ? new byte[]{1, 2, 3, 4} : extraBytes);
                out.closeEntry();
            }
        }
    }

    private static String contentTypeFor(String extraName) {
        if (extraName.contains("vba")) {
            return "application/vnd.ms-office.vbaProject";
        }
        if (extraName.contains("activeX")) {
            return "application/vnd.ms-office.activeX+xml";
        }
        if (extraName.contains("embeddings")) {
            return "application/vnd.openxmlformats-officedocument.oleObject";
        }
        return "application/octet-stream";
    }

    static void writeMacroCopy(Path sourceDeck, Path target) throws IOException {
        rewriteZip(sourceDeck, target, "ppt/vbaProject.bin", new byte[]{'V', 'B', 'A', 1, 2, 3}, null);
    }

    static void writeActiveXCopy(Path sourceDeck, Path target) throws IOException {
        rewriteZip(sourceDeck, target, "ppt/activeX/activeX1.xml", "<ax/>".getBytes(StandardCharsets.UTF_8), null);
    }

    static void writeEmbeddingCopy(Path sourceDeck, Path target) throws IOException {
        rewriteZip(sourceDeck, target, "ppt/embeddings/oleObject1.bin", new byte[]{1, 2, 3, 4, 5}, null);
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

    static void writePlainZip(Path target) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            out.putNextEntry(new ZipEntry("hello.txt"));
            out.write("not a presentation".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    static void writeTruncated(Path source, Path target) throws IOException {
        byte[] bytes = Files.readAllBytes(source);
        Files.write(target, java.util.Arrays.copyOf(bytes, Math.max(8, bytes.length / 2)));
    }
}
