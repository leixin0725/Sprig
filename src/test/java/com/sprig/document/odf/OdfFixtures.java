package com.sprig.document.odf;

import org.odftoolkit.odfdom.doc.OdfPresentationDocument;
import org.odftoolkit.odfdom.doc.OdfSpreadsheetDocument;
import org.odftoolkit.odfdom.doc.OdfTextDocument;
import org.odftoolkit.odfdom.dom.element.draw.DrawFrameElement;
import org.odftoolkit.odfdom.dom.element.draw.DrawImageElement;
import org.odftoolkit.odfdom.dom.element.draw.DrawPageElement;
import org.odftoolkit.odfdom.dom.element.draw.DrawTextBoxElement;
import org.odftoolkit.odfdom.dom.element.office.OfficePresentationElement;
import org.odftoolkit.odfdom.dom.element.office.OfficeSpreadsheetElement;
import org.odftoolkit.odfdom.dom.element.office.OfficeTextElement;
import org.odftoolkit.odfdom.dom.element.presentation.PresentationNotesElement;
import org.odftoolkit.odfdom.dom.element.table.TableCoveredTableCellElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableCellElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableColumnElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableRowElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 测试夹具：程序化生成包含重复行/列、合并单元格、嵌入图片、公式缓存、动画标记与损坏/加密/伪装容器的 ODF 样本。
 * 仅测试使用，不是运行时依赖。
 */
final class OdfFixtures {

    private OdfFixtures() {
    }

    // ---------------------------------------------------------------- 图片字节

    static byte[] png(int width, int height, boolean alpha) throws IOException {
        BufferedImage image = new BufferedImage(width, height,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            if (alpha) {
                graphics.setColor(new Color(0, 0, 0, 0));
                graphics.fillRect(0, 0, width, height);
                graphics.setColor(new Color(220, 30, 30, 255));
                graphics.fillRect(0, 0, Math.max(1, width / 2), height);
                graphics.setColor(new Color(30, 60, 220, 128));
                graphics.fillRect(width / 2, 0, width - width / 2, height);
            } else {
                graphics.setColor(new Color(20, 140, 60));
                graphics.fillRect(0, 0, width, height);
                graphics.setColor(new Color(230, 200, 40));
                graphics.fillRect(0, 0, Math.max(1, width / 2), height);
            }
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    static Path imageFile(Path dir, String name, int width, int height, boolean alpha) throws IOException {
        Path file = dir.resolve(name);
        Files.write(file, png(width, height, alpha));
        return file;
    }

    // ---------------------------------------------------------------- ODT 夹具

    static Path writeOdtWithSpan(Path dir) throws Exception {
        Path file = dir.resolve("span.odt");
        OdfTextDocument document = OdfTextDocument.newTextDocument();
        try {
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            clearChildren(root);
            TextPElement simple = dom.newOdfElement(TextPElement.class);
            simple.setTextStyleNameAttribute("Standard");
            simple.appendChild(dom.createTextNode("普通段落"));
            root.appendChild(simple);
            TextPElement complex = dom.newOdfElement(TextPElement.class);
            complex.setTextStyleNameAttribute("Standard");
            complex.appendChild(dom.createTextNode("前"));
            Element span = dom.createElementNS(OdfDom.NS_TEXT, "text:span");
            OdfDom.setAttr(span, OdfDom.NS_TEXT, "text", "style-name", "T1");
            span.appendChild(dom.createTextNode("强调"));
            complex.appendChild(span);
            complex.appendChild(dom.createTextNode("后"));
            root.appendChild(complex);
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    static Path writeOdtTables(Path dir) throws Exception {
        Path file = dir.resolve("tables.odt");
        OdfTextDocument document = OdfTextDocument.newTextDocument();
        try {
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            clearChildren(root);
            appendOdtParagraph(dom, root, "表格文档开头");
            // 表 1：重复行 + 重复列。
            TableTableElement repeated = newOdtTable(dom, root, "重复表", 3);
            TableTableRowElement repeatedRow = dom.newOdfElement(TableTableRowElement.class);
            OdfDom.setAttr(repeatedRow, OdfDom.NS_TABLE, "table", "number-rows-repeated", "2");
            TableTableCellElement repeatedCell = newOdtCell(dom, "重复");
            OdfDom.setAttr(repeatedCell, OdfDom.NS_TABLE, "table", "number-columns-repeated", "3");
            repeatedRow.appendChild(repeatedCell);
            repeated.appendChild(repeatedRow);
            TableTableRowElement third = dom.newOdfElement(TableTableRowElement.class);
            third.appendChild(newOdtCell(dom, "甲"));
            third.appendChild(newOdtCell(dom, "乙"));
            third.appendChild(newOdtCell(dom, "丙"));
            repeated.appendChild(third);
            // 表 2：跨列 + 跨行合并。
            TableTableElement merged = newOdtTable(dom, root, "合并表", 3);
            TableTableRowElement mergeRow1 = dom.newOdfElement(TableTableRowElement.class);
            TableTableCellElement title = newOdtCell(dom, "合并标题");
            OdfDom.setAttr(title, OdfDom.NS_TABLE, "table", "number-columns-spanned", "2");
            mergeRow1.appendChild(title);
            mergeRow1.appendChild(dom.newOdfElement(TableCoveredTableCellElement.class));
            mergeRow1.appendChild(newOdtCell(dom, "右列"));
            merged.appendChild(mergeRow1);
            TableTableRowElement mergeRow2 = dom.newOdfElement(TableTableRowElement.class);
            TableTableCellElement vertical = newOdtCell(dom, "纵向合并");
            OdfDom.setAttr(vertical, OdfDom.NS_TABLE, "table", "number-rows-spanned", "2");
            mergeRow2.appendChild(vertical);
            mergeRow2.appendChild(newOdtCell(dom, "B2"));
            mergeRow2.appendChild(newOdtCell(dom, "C2"));
            merged.appendChild(mergeRow2);
            TableTableRowElement mergeRow3 = dom.newOdfElement(TableTableRowElement.class);
            mergeRow3.appendChild(dom.newOdfElement(TableCoveredTableCellElement.class));
            mergeRow3.appendChild(newOdtCell(dom, "B3"));
            mergeRow3.appendChild(newOdtCell(dom, "C3"));
            merged.appendChild(mergeRow3);
            appendOdtParagraph(dom, root, "表格文档结尾");
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    static Path writeOdtOversizeTable(Path dir, int rowsRepeated, int colsRepeated) throws Exception {
        Path file = dir.resolve("oversize-" + rowsRepeated + "-" + colsRepeated + ".odt");
        OdfTextDocument document = OdfTextDocument.newTextDocument();
        try {
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            clearChildren(root);
            TableTableElement table = newOdtTable(dom, root, "超限表", 1);
            TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
            TableTableCellElement cell = newOdtCell(dom, "膨胀");
            if (rowsRepeated > 1) {
                OdfDom.setAttr(row, OdfDom.NS_TABLE, "table", "number-rows-repeated", String.valueOf(rowsRepeated));
            } else {
                OdfDom.setAttr(cell, OdfDom.NS_TABLE, "table", "number-columns-repeated", String.valueOf(colsRepeated));
            }
            row.appendChild(cell);
            table.appendChild(row);
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    /** 40 行 × 3 列的长表，用于测试表格分页续读与完整行切分。 */
    static Path writeOdtLongTable(Path dir, int rows) throws Exception {
        Path file = dir.resolve("long-table.odt");
        OdfTextDocument document = OdfTextDocument.newTextDocument();
        try {
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            clearChildren(root);
            TableTableElement table = newOdtTable(dom, root, "长表", 3);
            for (int r = 1; r <= rows; r++) {
                TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
                row.appendChild(newOdtCell(dom, "第" + r + "行甲列的内容"));
                row.appendChild(newOdtCell(dom, "第" + r + "行乙列的内容"));
                row.appendChild(newOdtCell(dom, "第" + r + "行丙列的内容"));
                table.appendChild(row);
            }
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    /** 单格超长文本表：A1 为 1200 个“字”组成的长文本，用于 @offset 与长单格续读。 */
    static Path writeOdtLongCell(Path dir, int length) throws Exception {
        Path file = dir.resolve("long-cell.odt");
        OdfTextDocument document = OdfTextDocument.newTextDocument();
        try {
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            clearChildren(root);
            TableTableElement table = newOdtTable(dom, root, "长单格", 1);
            TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
            row.appendChild(newOdtCell(dom, "字".repeat(length)));
            table.appendChild(row);
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    static Path writeOdtWithImage(Path dir, byte[] pngBytes) throws Exception {
        Path file = dir.resolve("with-image.odt");
        OdfTextDocument document = OdfTextDocument.newTextDocument();
        try {
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            clearChildren(root);
            appendOdtParagraph(dom, root, "含图片的文档");
            TextPElement paragraph = dom.newOdfElement(TextPElement.class);
            paragraph.appendChild(dom.createTextNode("图片说明："));
            DrawFrameElement frame = dom.newOdfElement(DrawFrameElement.class);
            frame.setSvgWidthAttribute("4cm");
            frame.setSvgHeightAttribute("2cm");
            DrawImageElement image = dom.newOdfElement(DrawImageElement.class);
            image.setXlinkHrefAttribute("Pictures/sample.png");
            frame.appendChild(image);
            paragraph.appendChild(frame);
            root.appendChild(paragraph);
            document.getPackage().insert(pngBytes, "Pictures/sample.png", "image/png");
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    private static TableTableElement newOdtTable(OdfFileDom dom, Element root, String name, int cols) {
        TableTableElement table = dom.newOdfElement(TableTableElement.class);
        OdfDom.setAttr(table, OdfDom.NS_TABLE, "table", "name", name);
        TableTableColumnElement column = dom.newOdfElement(TableTableColumnElement.class);
        OdfDom.setAttr(column, OdfDom.NS_TABLE, "table", "number-columns-repeated", String.valueOf(cols));
        table.appendChild(column);
        root.appendChild(table);
        return table;
    }

    private static TableTableCellElement newOdtCell(OdfFileDom dom, String text) {
        TableTableCellElement cell = dom.newOdfElement(TableTableCellElement.class);
        TextPElement paragraph = dom.newOdfElement(TextPElement.class);
        paragraph.appendChild(dom.createTextNode(text));
        cell.appendChild(paragraph);
        return cell;
    }

    private static void appendOdtParagraph(OdfFileDom dom, Element root, String text) {
        TextPElement paragraph = dom.newOdfElement(TextPElement.class);
        paragraph.setTextStyleNameAttribute("Standard");
        paragraph.appendChild(dom.createTextNode(text));
        root.appendChild(paragraph);
    }

    // ---------------------------------------------------------------- ODP 夹具

    /**
     * 一页 ODP：frame:1 标题；frame:2 正文文本框 + 2×2 表格；frame:3 嵌入图片；frame:4 独立文本框；
     * frame:5 图表对象（无嵌入数据，应标 missing）；presentation:notes 备注；可选 anim:par 动画标记。
     */
    static Path writeOdpRich(Path dir, byte[] pngBytes, boolean animation) throws Exception {
        Path file = dir.resolve(animation ? "rich-anim.odp" : "rich.odp");
        OdfPresentationDocument document = OdfPresentationDocument.newPresentationDocument();
        try {
            OfficePresentationElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_DRAW, "page")) {
                    root.removeChild(child);
                }
            }
            Element settings = OdfDom.firstChild(root, OdfDom.NS_PRESENTATION, "settings");
            DrawPageElement page = dom.newOdfElement(DrawPageElement.class);
            page.setDrawNameAttribute("page1");
            page.setDrawMasterPageNameAttribute("Default");
            page.setDrawStyleNameAttribute("dp1");
            page.appendChild(frameWithText(dom, "Title", "title", "1.5cm", "1.2cm", "25cm", "3cm", "总览"));
            DrawFrameElement body = frameWithText(dom, "Body", "body", "1.5cm", "4.5cm", "25cm", "5cm", "正文说明");
            TableTableElement table = dom.newOdfElement(TableTableElement.class);
            OdfDom.setAttr(table, OdfDom.NS_TABLE, "table", "name", "状态表");
            TableTableColumnElement columns = dom.newOdfElement(TableTableColumnElement.class);
            OdfDom.setAttr(columns, OdfDom.NS_TABLE, "table", "number-columns-repeated", "2");
            table.appendChild(columns);
            for (String[] rowText : new String[][]{{"项目", "状态"}, {"表格项", "完成"}}) {
                TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
                for (String value : rowText) {
                    TableTableCellElement cell = dom.newOdfElement(TableTableCellElement.class);
                    TextPElement p = dom.newOdfElement(TextPElement.class);
                    p.appendChild(dom.createTextNode(value));
                    cell.appendChild(p);
                    row.appendChild(cell);
                }
                table.appendChild(row);
            }
            body.appendChild(table);
            page.appendChild(body);
            DrawFrameElement imageFrame = dom.newOdfElement(DrawFrameElement.class);
            imageFrame.setDrawNameAttribute("Picture");
            imageFrame.setDrawLayerAttribute("layout");
            imageFrame.setSvgXAttribute("1.5cm");
            imageFrame.setSvgYAttribute("10cm");
            imageFrame.setSvgWidthAttribute("4cm");
            imageFrame.setSvgHeightAttribute("2cm");
            DrawImageElement image = dom.newOdfElement(DrawImageElement.class);
            image.setXlinkHrefAttribute("Pictures/sample.png");
            imageFrame.appendChild(image);
            page.appendChild(imageFrame);
            page.appendChild(frameWithText(dom, "Free", null, "12cm", "10cm", "8cm", "2cm", "独立文本框"));
            DrawFrameElement chart = dom.newOdfElement(DrawFrameElement.class);
            chart.setDrawNameAttribute("Chart");
            chart.setDrawLayerAttribute("layout");
            chart.setSvgXAttribute("12cm");
            chart.setSvgYAttribute("13cm");
            chart.setSvgWidthAttribute("8cm");
            chart.setSvgHeightAttribute("4cm");
            Element object = dom.createElementNS(OdfDom.NS_DRAW, "draw:object");
            OdfDom.setAttr(object, OdfDom.NS_XLINK, "xlink", "href", "./Object 9");
            OdfDom.setAttr(object, OdfDom.NS_XLINK, "xlink", "type", "simple");
            chart.appendChild(object);
            page.appendChild(chart);
            PresentationNotesElement notes = dom.newOdfElement(PresentationNotesElement.class);
            notes.appendChild(frameWithText(dom, "Notes", "notes", "1.5cm", "14cm", "25cm", "4cm", "演讲者备注"));
            page.appendChild(notes);
            if (animation) {
                page.appendChild(dom.createElementNS(OdfDom.NS_ANIM, "anim:par"));
            }
            if (settings != null) {
                root.insertBefore(page, settings);
            } else {
                root.appendChild(page);
            }
            document.getPackage().insert(pngBytes, "Pictures/sample.png", "image/png");
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    private static DrawFrameElement frameWithText(OdfFileDom dom, String name, String presentationClass,
                                                  String x, String y, String width, String height, String text) {
        DrawFrameElement frame = dom.newOdfElement(DrawFrameElement.class);
        frame.setDrawNameAttribute(name);
        frame.setDrawLayerAttribute("layout");
        if (presentationClass != null) {
            frame.setPresentationClassAttribute(presentationClass);
        }
        frame.setSvgXAttribute(x);
        frame.setSvgYAttribute(y);
        frame.setSvgWidthAttribute(width);
        frame.setSvgHeightAttribute(height);
        DrawTextBoxElement box = dom.newOdfElement(DrawTextBoxElement.class);
        TextPElement paragraph = dom.newOdfElement(TextPElement.class);
        paragraph.appendChild(dom.createTextNode(text));
        box.appendChild(paragraph);
        frame.appendChild(box);
        return frame;
    }

    // ---------------------------------------------------------------- 容器篡改

    static Path rewriteZip(Path source, Path target, Map<String, byte[]> replacements,
                           Set<String> removals, Map<String, byte[]> additions) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(source.toFile())) {
            Enumeration<? extends ZipEntry> iterator = zip.entries();
            while (iterator.hasMoreElements()) {
                ZipEntry entry = iterator.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                try (var in = zip.getInputStream(entry)) {
                    entries.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        entries.putAll(replacements);
        for (String remove : removals) {
            entries.remove(remove);
        }
        entries.putAll(additions);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return target;
    }

    static Path addActiveContent(Path source, Path target) throws IOException {
        return rewriteZip(source, target, Map.of(), Set.of(),
                Map.of("Basic/Standard/Module1.xml", "<script>evil()</script>".getBytes(StandardCharsets.UTF_8)));
    }

    static Path encryptManifest(Path source, Path target) throws IOException {
        String manifest = new String(zipEntry(source, "META-INF/manifest.xml"), StandardCharsets.UTF_8);
        String encrypted = manifest.replace("</manifest:manifest>",
                "<manifest:encryption-data manifest:checksum-type=\"SHA1/1K\" manifest:checksum=\"AAAA\"/></manifest:manifest>");
        return rewriteZip(source, target,
                Map.of("META-INF/manifest.xml", encrypted.getBytes(StandardCharsets.UTF_8)), Set.of(), Map.of());
    }

    static Path badMimetype(Path source, Path target, String mime) throws IOException {
        return rewriteZip(source, target, Map.of("mimetype", mime.getBytes(StandardCharsets.UTF_8)), Set.of(), Map.of());
    }

    static Path badContentXml(Path source, Path target) throws IOException {
        return rewriteZip(source, target,
                Map.of("content.xml", "<office:document-content><broken".getBytes(StandardCharsets.UTF_8)), Set.of(), Map.of());
    }

    static byte[] zipEntry(Path file, String name) throws IOException {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                return new byte[0];
            }
            try (var in = zip.getInputStream(entry)) {
                return in.readAllBytes();
            }
        }
    }

    private static void clearChildren(Element root) {
        List<Element> children = new ArrayList<>(OdfDom.childElements(root));
        for (Element child : children) {
            if (!OdfDom.is(child, OdfDom.NS_TEXT, "sequence-decls", "tracked-changes")) {
                root.removeChild(child);
            }
        }
    }
}
