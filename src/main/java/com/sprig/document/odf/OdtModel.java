package com.sprig.document.odf;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

/** ODT 正文模型：段落/标题（含段落序号与标题级别）、顶层表格与文档顺序；不含表格与文本框内段落。 */
final class OdtModel {

    record Paragraph(int index, Element element, String text, int headingLevel, String styleName) {
        boolean heading() {
            return headingLevel > 0;
        }
    }

    record TableItem(int index, Element element, OdfTable.Grid grid) {
    }

    record BodyItem(boolean table, int index) {
    }

    private final List<Paragraph> paragraphs = new ArrayList<>();
    private final List<TableItem> tables = new ArrayList<>();
    private final List<BodyItem> body = new ArrayList<>();
    private final OdfStyles styles;
    private final OdfImages images;

    private OdtModel(OdfStyles styles, OdfImages images) {
        this.styles = styles;
        this.images = images;
    }

    static OdtModel build(OdfContainer.Loaded loaded) {
        OdfImages images = OdfImages.collect(loaded.contentRoot());
        OdfStyles styles = new OdfStyles(loaded.document(), loaded.contentRoot());
        OdtModel model = new OdtModel(styles, images);
        model.walk(loaded.contentRoot(), 0);
        return model;
    }

    private void walk(Element container, int depth) {
        if (depth > 100) {
            throw new com.sprig.application.SprigException("文档结构嵌套过深，已拒绝解析正文");
        }
        for (Element child : OdfDom.childElements(container)) {
            if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                int index = tables.size() + 1;
                OdfTable.Grid grid = OdfTable.build(index, child);
                tables.add(new TableItem(index, child, grid));
                body.add(new BodyItem(true, index));
                continue;
            }
            if (OdfDom.isTextParagraph(child)) {
                int index = paragraphs.size() + 1;
                String text = OdfDom.paragraphText(child);
                int level = styles.headingLevel(child);
                String style = OdfDom.attr(child, OdfDom.NS_TEXT, "style-name");
                paragraphs.add(new Paragraph(index, child, text, level, style));
                body.add(new BodyItem(false, index));
                continue;
            }
            if (OdfDom.is(child, OdfDom.NS_DRAW, "frame", "custom-shape", "g", "rect", "circle", "ellipse",
                    "polygon", "polyline", "path", "connector", "line", "measure", "caption", "page-thumbnail")) {
                continue;
            }
            if (OdfDom.is(child, OdfDom.NS_OFFICE, "annotation")
                    || OdfDom.is(child, OdfDom.NS_TEXT, "tracked-changes", "note")) {
                continue;
            }
            walk(child, depth + 1);
        }
    }

    List<Paragraph> paragraphs() {
        return paragraphs;
    }

    List<TableItem> tables() {
        return tables;
    }

    List<BodyItem> body() {
        return body;
    }

    List<Paragraph> headings() {
        List<Paragraph> headings = new ArrayList<>();
        for (Paragraph paragraph : paragraphs) {
            if (paragraph.heading()) {
                headings.add(paragraph);
            }
        }
        return headings;
    }

    OdfStyles styles() {
        return styles;
    }

    OdfImages images() {
        return images;
    }

    Paragraph paragraph(int index) {
        if (index < 1 || index > paragraphs.size()) {
            throw new com.sprig.application.SprigException("段落序号 " + index + " 超出范围（共 " + paragraphs.size() + " 段）");
        }
        return paragraphs.get(index - 1);
    }

    TableItem table(int index) {
        if (index < 1 || index > tables.size()) {
            throw new com.sprig.application.SprigException("表格序号 " + index + " 超出范围（共 " + tables.size() + " 个表格）");
        }
        return tables.get(index - 1);
    }

    String excerpt() {
        for (Paragraph paragraph : paragraphs) {
            if (!paragraph.text().isBlank()) {
                return paragraph.text();
            }
        }
        for (TableItem table : tables) {
            for (int r = 1; r <= table.grid().rows(); r++) {
                for (OdfTable.GridCell cell : table.grid().row(r)) {
                    if (cell.hasContent() && !cell.text().isBlank()) {
                        return cell.text();
                    }
                }
            }
        }
        return "";
    }

    boolean hasText() {
        for (Paragraph paragraph : paragraphs) {
            if (!paragraph.text().isBlank()) {
                return true;
            }
        }
        for (TableItem table : tables) {
            for (int r = 1; r <= table.grid().rows(); r++) {
                for (OdfTable.GridCell cell : table.grid().row(r)) {
                    if (cell.hasContent() && !cell.text().isBlank()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
