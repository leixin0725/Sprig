package com.sprig.document.ooxml.word;

import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.util.Units;
import org.apache.poi.xwpf.model.XWPFHeaderFooterPolicy;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STHdrFtr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STMerge;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 程序化生成 DOCX 测试样本：全部由 POI 或原始 OOXML 片段在 @TempDir 中构造，不依赖外部 Office 或网络。
 */
final class WordTestDocuments {

    static final String TITLE = "项目报告";
    static final String P2 = "第一段：价格是 80 元。Hello World";
    static final String P3 = "第二段 Hello world again，多匹配测试 Hello。";
    static final String P4 = "小节 A";
    static final String P5 = "小节 A.1";
    static final String P6 = "带图片的段落：";
    static final String HEADER_TEXT = "页眉：Sprig 报告";
    static final String FOOTER_TEXT = "页脚：内部资料";
    static final int RICH_PARAGRAPHS = 6;
    static final int LONG_A_REPEAT = 180;
    static final String LONG_A_UNIT = "甲乙丙丁戊己庚辛壬癸";
    static final int LONG_B_REPEAT = 100;
    static final String LONG_B_UNIT = "子丑寅卯辰巳午未申酉";
    static final String LONG_A = "长段落A：" + LONG_A_UNIT.repeat(LONG_A_REPEAT) + "｜长段落A结束。";
    static final String LONG_B = "长段落B：" + LONG_B_UNIT.repeat(LONG_B_REPEAT) + "｜长段落B结束。";

    private WordTestDocuments() {
    }

    /** 生成 120×80 的渐变/色块 PNG，用于嵌图与视觉提取测试。 */
    static byte[] png(int width, int height, Color color) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.WHITE);
            graphics.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(10, height / 4)));
            graphics.drawString("S", Math.max(2, width / 8), Math.max(12, height / 2));
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    static Path rich(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        byte[] image = png(120, 80, new Color(200, 40, 60));
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph heading = doc.createParagraph();
            heading.setStyle("Heading1");
            heading.getCTP().getPPr().addNewOutlineLvl().setVal(BigInteger.ZERO);
            XWPFRun titleRun = heading.createRun();
            titleRun.setBold(true);
            titleRun.setText(TITLE);

            XWPFParagraph p2 = doc.createParagraph();
            p2.setAlignment(ParagraphAlignment.CENTER);
            p2.createRun().setText("第一段：价格是 ");
            XWPFRun priceRun = p2.createRun();
            priceRun.setBold(true);
            priceRun.setFontSize(14);
            priceRun.setColor("C00000");
            priceRun.setText("80");
            p2.createRun().setText(" 元。Hello World");

            doc.createParagraph().createRun().setText(P3);

            XWPFParagraph p4 = doc.createParagraph();
            p4.setStyle("Heading 2");
            p4.createRun().setText(P4);

            XWPFParagraph p5 = doc.createParagraph();
            CTPPr outlineProps = p5.getCTP().isSetPPr() ? p5.getCTP().getPPr() : p5.getCTP().addNewPPr();
            outlineProps.addNewOutlineLvl().setVal(BigInteger.valueOf(2));
            p5.createRun().setText(P5);

            XWPFParagraph p6 = doc.createParagraph();
            XWPFRun imageRun = p6.createRun();
            imageRun.setText(P6);
            try (InputStream in = new ByteArrayInputStream(image)) {
                imageRun.addPicture(in, XWPFDocument.PICTURE_TYPE_PNG, "pixel.png", Units.toEMU(120), Units.toEMU(80));
            }

            XWPFTable table = doc.createTable(3, 3);
            String[][] values = {{"姓名", "分数", "备注"}, {"张三", "80", "正常"}, {"李四", "90", "优秀"}};
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    XWPFTableCell cell = table.getRow(r).getCell(c);
                    XWPFParagraph paragraph = cell.getParagraphs().get(0);
                    XWPFRun run = paragraph.createRun();
                    if (r == 1 && c == 1) {
                        run.setBold(true);
                        run.setFontSize(14);
                        paragraph.setAlignment(ParagraphAlignment.CENTER);
                    }
                    run.setText(values[r][c]);
                }
            }
            XWPFHeaderFooterPolicy policy = doc.createHeaderFooterPolicy();
            XWPFHeader header = policy.createHeader(STHdrFtr.DEFAULT);
            header.createParagraph().createRun().setText(HEADER_TEXT);
            XWPFFooter footer = policy.createFooter(STHdrFtr.DEFAULT);
            footer.createParagraph().createRun().setText(FOOTER_TEXT);
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        return file;
    }

    /** 4 行 × 2 列合并表：A1 横向合并 A1:B1；A3 纵向合并 A3:A4；其余为普通单元格。 */
    static Path merged(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("合并表格测试");
            XWPFTable table = doc.createTable(4, 2);
            XWPFTableRow row0 = table.getRow(0);
            row0.getCell(0).getParagraphs().get(0).createRun().setText("合并表头");
            row0.getCell(0).getCTTc().addNewTcPr().addNewGridSpan().setVal(BigInteger.valueOf(2));
            row0.removeCell(1);
            fill(table.getRow(1), "姓名", "分数");
            fill(table.getRow(2), "跨行内容", "80");
            table.getRow(2).getCell(0).getCTTc().addNewTcPr().addNewVMerge().setVal(STMerge.RESTART);
            fill(table.getRow(3), "", "90");
            table.getRow(3).getCell(0).getCTTc().addNewTcPr().addNewVMerge();
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        return file;
    }

    private static void fill(XWPFTableRow row, String first, String second) {
        row.getCell(0).getParagraphs().get(0).createRun().setText(first);
        row.getCell(1).getParagraphs().get(0).createRun().setText(second);
    }

    /** 4 段：短开头 + 长段落 A（~1813 字）+ 长段落 B（~1008 字）+ 短结尾，用于续读与预算测试。 */
    static Path longDocument(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("开头");
            doc.createParagraph().createRun().setText(LONG_A);
            doc.createParagraph().createRun().setText(LONG_B);
            doc.createParagraph().createRun().setText("结尾");
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        return file;
    }

    /**
     * 5 段：1 普通段落 + 超链接段 + 域段 + 批注段 + 制表符段，用于“目标含复杂结构拒绝”测试。
     * 原始 XML 片段由 POI 基于同一 w 命名空间写入，可被 POI 重新打开。
     */
    static Path complexTargets(Path dir, String name) throws Exception {
        Path base = dir.resolve("complex-targets-base.docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("占位段落");
            try (OutputStream out = Files.newOutputStream(base)) {
                doc.write(out);
            }
        }
        String fragment = "<w:p><w:r><w:t>前缀 </w:t></w:r><w:hyperlink w:anchor=\"bm1\"><w:r><w:t>链接文字</w:t></w:r></w:hyperlink>"
                + "<w:r><w:t> 后缀</w:t></w:r></w:p>"
                + "<w:p><w:r><w:t>页码：</w:t></w:r><w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p>"
                + "<w:p><w:commentRangeStart w:id=\"0\"/><w:r><w:t>批注目标</w:t></w:r><w:commentRangeEnd w:id=\"0\"/>"
                + "<w:r><w:commentReference w:id=\"0\"/></w:r></w:p>"
                + "<w:p><w:r><w:t>含</w:t><w:tab/><w:t>制表符</w:t></w:r></w:p>";
        return appendBodyXml(base, dir.resolve(name), fragment);
    }

    /**
     * 1 个标题段 + 2×2 表格：A1 普通；B1 两个 run；A2 两个段落；B2 占位后经原始 XML 替换为 w:fldSimple 域，用于复杂单元格拒绝测试。
     */
    static Path complexTable(Path dir, String name) throws Exception {
        Path base = dir.resolve("complex-table-base.docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("复杂单元格表格");
            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).getParagraphs().get(0).createRun().setText("普通");
            XWPFRun multiRunA = table.getRow(0).getCell(1).getParagraphs().get(0).createRun();
            multiRunA.setText("多");
            table.getRow(0).getCell(1).getParagraphs().get(0).createRun().setText("run");
            XWPFTableCell twoParagraphs = table.getRow(1).getCell(0);
            twoParagraphs.getParagraphs().get(0).createRun().setText("第一段");
            twoParagraphs.addParagraph().createRun().setText("第二段");
            table.getRow(1).getCell(1).getParagraphs().get(0).createRun().setText("域占位");
            try (OutputStream out = Files.newOutputStream(base)) {
                doc.write(out);
            }
        }
        String replaced = "<w:fldSimple w:instr=\" PAGE \"><w:r><w:t>1</w:t></w:r></w:fldSimple>";
        return replaceDocumentXml(base, dir.resolve(name), xml -> {
            String needle = "<w:r><w:t>域占位</w:t></w:r>";
            if (!xml.contains(needle)) {
                throw new IllegalStateException("测试样本构造失败：未找到 B2 占位 run");
            }
            return xml.replace(needle, replaced);
        });
    }

    /** 两张不同尺寸内嵌图片：图 1 为 120×80，图 2 为 80×60。 */
    static Path twoImages(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        byte[] first = png(120, 80, new Color(30, 120, 200));
        byte[] second = png(80, 60, new Color(40, 170, 80));
        try (XWPFDocument doc = new XWPFDocument()) {
            XWPFParagraph paragraph = doc.createParagraph();
            XWPFRun run1 = paragraph.createRun();
            run1.setText("图一 ");
            try (InputStream in = new ByteArrayInputStream(first)) {
                run1.addPicture(in, XWPFDocument.PICTURE_TYPE_PNG, "one.png", Units.toEMU(120), Units.toEMU(80));
            }
            XWPFRun run2 = paragraph.createRun();
            run2.setText(" 图二 ");
            try (InputStream in = new ByteArrayInputStream(second)) {
                run2.addPicture(in, XWPFDocument.PICTURE_TYPE_PNG, "two.png", Units.toEMU(80), Units.toEMU(60));
            }
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        return file;
    }

    static Path withActiveContent(Path base, Path out) throws Exception {
        Map<String, byte[]> replacements = new LinkedHashMap<>();
        String contentTypes = new String(readEntry(base, "[Content_Types].xml"), StandardCharsets.UTF_8);
        if (!contentTypes.contains("</Types>")) {
            throw new IllegalStateException("测试样本构造失败：Content_Types 缺少 </Types>");
        }
        // 给新增的活动内容条目补内容类型，使 POI 能像打开普通 DOCX 一样打开它（活动内容仅存在于 ZIP 条目中，不被执行）。
        String overrides = "<Override PartName=\"/word/vbaProject.bin\" ContentType=\"application/vnd.ms-office.vbaProject\"/>"
                + "<Override PartName=\"/word/embeddings/oleObject1.bin\" "
                + "ContentType=\"application/vnd.openxmlformats-officedocument.oleObject\"/>";
        replacements.put("[Content_Types].xml", contentTypes.replace("</Types>", overrides + "</Types>")
                .getBytes(StandardCharsets.UTF_8));
        Map<String, byte[]> additions = new LinkedHashMap<>();
        additions.put("word/vbaProject.bin", new byte[]{0x01, 0x02, 0x03, 0x04});
        additions.put("word/embeddings/oleObject1.bin", new byte[]{0x05, 0x06, 0x07});
        patchZip(base, out, replacements, additions);
        return out;
    }

    /** 24 个 H1 标题 + 24 个短正文段，使概览超过 500 字以测试 OVERVIEW 的字符预算与 overview@offset 续读。 */
    static Path manyHeadings(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        try (XWPFDocument doc = new XWPFDocument()) {
            for (int i = 1; i <= 24; i++) {
                XWPFParagraph heading = doc.createParagraph();
                heading.setStyle("Heading1");
                CTPPr properties = heading.getCTP().isSetPPr() ? heading.getCTP().getPPr() : heading.getCTP().addNewPPr();
                properties.addNewOutlineLvl().setVal(BigInteger.ZERO);
                heading.createRun().setText("章节标题 " + i + "：用于测试概览预算的较长标题文本");
                doc.createParagraph().createRun().setText("正文 " + i);
            }
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        return file;
    }

    static Path withRevisions(Path base, Path out) throws Exception {
        String fragment = "<w:p><w:r><w:t>修订前文字 </w:t></w:r>"
                + "<w:ins w:id=\"901\" w:author=\"Tester\" w:date=\"2026-01-01T00:00:00Z\"><w:r><w:t>修订插入</w:t></w:r></w:ins>"
                + "<w:del w:id=\"902\" w:author=\"Tester\" w:date=\"2026-01-01T00:00:00Z\"><w:r><w:delText>修订删除</w:delText></w:r></w:del></w:p>";
        return appendBodyXml(base, out, fragment);
    }

    static Path withTrackRevisions(Path dir, String name) throws Exception {
        Path file = dir.resolve(name);
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("修订跟踪文档");
            doc.setTrackRevisions(true);
            try (OutputStream out = Files.newOutputStream(file)) {
                doc.write(out);
            }
        }
        return file;
    }

    /** 用 POI agile 加密生成 OLE/EncryptedPackage 容器，模拟受密码保护的加密 DOCX。 */
    static Path encrypted(Path source, Path out) throws Exception {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword("sprig-test-secret");
            try (OPCPackage opc = OPCPackage.open(source.toFile())) {
                try (OutputStream encrypted = encryptor.getDataStream(fs)) {
                    opc.save(encrypted);
                }
            }
            try (OutputStream file = Files.newOutputStream(out)) {
                fs.writeFilesystem(file);
            }
        }
        return out;
    }

    /** OLE 容器但无 EncryptedPackage：模拟旧版 DOC 改扩展名或非 DOCX 受保护容器。 */
    static Path oleDisguisedAsDocx(Path out) throws Exception {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            fs.createDocument(new ByteArrayInputStream(new byte[]{1, 2, 3, 4}), "WordDocument");
            try (OutputStream file = Files.newOutputStream(out)) {
                fs.writeFilesystem(file);
            }
        }
        return out;
    }

    static Path brokenZip(Path out) throws IOException {
        Files.write(out, new byte[]{'P', 'K', 3, 4, 9, 8, 7, 6, 5, 4, 3, 2, 1});
        return out;
    }

    static Path notOffice(Path out) throws IOException {
        Files.writeString(out, "这不是一个 Word 文档", StandardCharsets.UTF_8);
        return out;
    }

    static Path zipWithoutDocument(Path out) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(out), StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("hello.txt"));
            zip.write("not a docx".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out;
    }

    static byte[] readEntry(Path zipFile, String name) throws IOException {
        try (ZipFile zip = new ZipFile(zipFile.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                throw new IOException("missing zip entry: " + name);
            }
            try (InputStream in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        }
    }

    static Path appendBodyXml(Path base, Path out, String bodyXml) throws Exception {
        return replaceDocumentXml(base, out, xml -> {
            int sect = xml.lastIndexOf("<w:sectPr");
            int index = sect >= 0 ? sect : xml.lastIndexOf("</w:body>");
            if (index < 0) {
                throw new IllegalStateException("document.xml 缺少 </w:body>");
            }
            return xml.substring(0, index) + bodyXml + xml.substring(index);
        });
    }

    static Path replaceDocumentXml(Path base, Path out, UnaryOperator<String> transform) throws Exception {
        Map<String, byte[]> replacements = new LinkedHashMap<>();
        String xml = new String(readEntry(base, "word/document.xml"), StandardCharsets.UTF_8);
        replacements.put("word/document.xml", transform.apply(xml).getBytes(StandardCharsets.UTF_8));
        patchZip(base, out, replacements, Map.of());
        return out;
    }

    /** 复制 ZIP 全部条目，按名称替换指定条目并追加新条目（保持原顺序）。 */
    static void patchZip(Path source, Path out, Map<String, byte[]> replacements, Map<String, byte[]> additions)
            throws IOException {
        List<String> written = new ArrayList<>();
        try (ZipFile zip = new ZipFile(source.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream target = new ZipOutputStream(Files.newOutputStream(out), StandardCharsets.UTF_8)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                ZipEntry copy = new ZipEntry(name);
                if (entry.getTime() >= 0) {
                    copy.setTime(entry.getTime());
                }
                target.putNextEntry(copy);
                if (!entry.isDirectory()) {
                    byte[] content = replacements.containsKey(name)
                            ? replacements.get(name) : readAll(zip, entry);
                    target.write(content);
                    written.add(name);
                }
                target.closeEntry();
            }
            for (Map.Entry<String, byte[]> addition : additions.entrySet()) {
                if (written.contains(addition.getKey()) || replacements.containsKey(addition.getKey())) {
                    continue;
                }
                ZipEntry entry = new ZipEntry(addition.getKey());
                target.putNextEntry(entry);
                target.write(addition.getValue());
                target.closeEntry();
            }
        }
    }

    private static byte[] readAll(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }
}
