package com.sprig.document.odf;

import org.odftoolkit.odfdom.doc.OdfDocument;
import org.odftoolkit.odfdom.pkg.OdfPackage;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * ODP 演示文稿模型：draw:page 顺序、页内顶层形状（frame:M 编号，不含备注内形状）、
 * 文本框/表格/图片/图表数据、备注与动画标记。图表数据从嵌入对象 content.xml 尽力提取，取不到标 missing。
 */
final class OdpModel {

    private static final Set<String> SHAPE_TAGS = Set.of(
            "frame", "custom-shape", "g", "rect", "circle", "ellipse", "polygon", "polyline", "path",
            "connector", "line", "measure", "caption", "control");
    private static final int MAX_CHART_CHARS = 4000;

    record Frame(int number, Element element, boolean title, boolean body, String text,
                 List<OdfTable.Grid> tables, List<OdfImages.Ref> images,
                 String chartText, boolean chartMissing, Map<String, String> geometry) {
        String kindLabel() {
            if (title) {
                return "标题";
            }
            if (body) {
                return "正文";
            }
            if (!tables.isEmpty()) {
                return "表格";
            }
            if (!images.isEmpty()) {
                return "图片";
            }
            if (chartMissing || !chartText.isEmpty()) {
                return "图表";
            }
            return "形状";
        }
    }

    record Slide(int number, Element page, String name, List<Frame> frames, String notes,
                 List<OdfImages.Ref> notesImages, boolean animation, boolean chartMissing) {
        Frame titleFrame() {
            for (Frame frame : frames) {
                if (frame.title()) {
                    return frame;
                }
            }
            return null;
        }

        Frame bodyFrame() {
            for (Frame frame : frames) {
                if (frame.body()) {
                    return frame;
                }
            }
            for (Frame frame : frames) {
                if (!frame.title() && !frame.text().isEmpty()) {
                    return frame;
                }
            }
            return null;
        }

        String titleText() {
            Frame frame = titleFrame();
            return frame == null ? "" : frame.text();
        }
    }

    private final List<Slide> slides;
    private final OdfImages images;
    private final OdfStyles styles;

    private OdpModel(List<Slide> slides, OdfImages images, OdfStyles styles) {
        this.slides = slides;
        this.images = images;
        this.styles = styles;
    }

    static OdpModel build(OdfContainer.Loaded loaded) {
        Element root = loaded.contentRoot();
        OdfImages images = OdfImages.collect(root);
        OdfStyles styles = new OdfStyles(loaded.document(), root);
        List<Slide> slides = new ArrayList<>();
        int pageNumber = 0;
        for (Element child : OdfDom.childElements(root)) {
            if (!OdfDom.is(child, OdfDom.NS_DRAW, "page")) {
                continue;
            }
            pageNumber++;
            slides.add(buildSlide(loaded.document(), child, pageNumber, images, styles));
        }
        return new OdpModel(slides, images, styles);
    }

    private static Slide buildSlide(OdfDocument document, Element page, int number, OdfImages images, OdfStyles styles) {
        List<Frame> frames = new ArrayList<>();
        boolean animation = hasAnimation(page);
        boolean chartMissing = false;
        String name = OdfDom.attrOr(page, OdfDom.NS_DRAW, "name", "page" + number);
        for (Element child : OdfDom.childElements(page)) {
            if (!OdfDom.NS_DRAW.equals(OdfDom.namespace(child)) || !SHAPE_TAGS.contains(OdfDom.local(child))) {
                continue;
            }
            int frameNumber = frames.size() + 1;
            boolean title = isTitleFrame(child, styles);
            boolean body = isBodyFrame(child);
            String text = OdfDom.bodyText(child, true);
            List<OdfTable.Grid> tables = new ArrayList<>();
            int tableIndex = 0;
            for (Element table : topLevelTables(child)) {
                tableIndex++;
                tables.add(OdfTable.build(tableIndex, table));
            }
            List<OdfImages.Ref> frameImages = new ArrayList<>();
            for (Element descendant : OdfDom.descendants(child)) {
                if (OdfDom.is(descendant, OdfDom.NS_DRAW, "image")) {
                    OdfImages.Ref ref = images.byElement(descendant);
                    if (ref != null) {
                        frameImages.add(ref);
                    }
                }
            }
            boolean[] missing = new boolean[]{false};
            String chartText = chartText(document, child, missing);
            chartMissing |= missing[0];
            Map<String, String> geometry = new LinkedHashMap<>();
            copyAttr(geometry, child, "x", OdfDom.NS_SVG);
            copyAttr(geometry, child, "y", OdfDom.NS_SVG);
            copyAttr(geometry, child, "width", OdfDom.NS_SVG);
            copyAttr(geometry, child, "height", OdfDom.NS_SVG);
            copyAttr(geometry, child, "name", OdfDom.NS_DRAW);
            copyAttr(geometry, child, "style-name", OdfDom.NS_DRAW);
            copyAttr(geometry, child, "class", OdfDom.NS_PRESENTATION);
            frames.add(new Frame(frameNumber, child, title, body, text, tables, frameImages, chartText, chartMissing, geometry));
        }
        String title = "";
        for (Frame frame : frames) {
            if (frame.title()) {
                title = frame.text();
                break;
            }
        }
        if (title.isBlank()) {
            // 个别生成器只用标题样式而不写 presentation:class="title"：首个标题样式文本框提升为标题。
            for (int i = 0; i < frames.size(); i++) {
                Frame frame = frames.get(i);
                if (!frame.text().isBlank() && looksLikeTitleStyle(frame.element())) {
                    frames.set(i, new Frame(frame.number(), frame.element(), true, frame.body(), frame.text(),
                            frame.tables(), frame.images(), frame.chartText(), frame.chartMissing(), frame.geometry()));
                    break;
                }
            }
        }
        StringBuilder notesText = new StringBuilder();
        List<OdfImages.Ref> notesImages = new ArrayList<>();
        for (Element child : OdfDom.childElements(page)) {
            if (!OdfDom.is(child, OdfDom.NS_PRESENTATION, "notes")) {
                continue;
            }
            String part = OdfDom.bodyText(child, false);
            if (!part.isEmpty()) {
                if (notesText.length() > 0) {
                    notesText.append('\n');
                }
                notesText.append(part);
            }
            for (Element descendant : OdfDom.descendants(child)) {
                if (OdfDom.is(descendant, OdfDom.NS_DRAW, "image")) {
                    OdfImages.Ref ref = images.byElement(descendant);
                    if (ref != null) {
                        notesImages.add(ref);
                    }
                }
            }
        }
        return new Slide(number, page, name, frames, notesText.toString(), notesImages, animation, chartMissing);
    }

    private static boolean hasAnimation(Element page) {
        for (Element descendant : OdfDom.descendants(page)) {
            if (OdfDom.NS_ANIM.equals(OdfDom.namespace(descendant))) {
                return true;
            }
            if (OdfDom.is(descendant, OdfDom.NS_PRESENTATION, "animations")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTitleFrame(Element frame, OdfStyles styles) {
        String klass = OdfDom.attr(frame, OdfDom.NS_PRESENTATION, "class");
        if (klass != null && "title".equalsIgnoreCase(klass.trim())) {
            return true;
        }
        return looksLikeTitleStyle(frame);
    }

    private static boolean looksLikeTitleStyle(Element frame) {
        for (Element paragraph : OdfDom.descendants(frame)) {
            if (!OdfDom.isTextParagraph(paragraph)) {
                continue;
            }
            String style = OdfDom.attr(paragraph, OdfDom.NS_TEXT, "style-name");
            if (style != null) {
                String lower = style.toLowerCase(Locale.ROOT);
                boolean containsTitle = lower.contains("title") && !lower.contains("subtitle");
                if (containsTitle || style.contains("标题")) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    private static boolean isBodyFrame(Element frame) {
        String klass = OdfDom.attr(frame, OdfDom.NS_PRESENTATION, "class");
        return klass != null && ("body".equalsIgnoreCase(klass.trim()) || "outline".equalsIgnoreCase(klass.trim()));
    }

    private static List<Element> topLevelTables(Element root) {
        List<Element> tables = new ArrayList<>();
        collectTopLevelTables(root, tables, 0);
        return tables;
    }

    private static void collectTopLevelTables(Element container, List<Element> tables, int depth) {
        if (depth > 100) {
            throw new com.sprig.application.SprigException("幻灯片结构嵌套过深，已拒绝解析");
        }
        for (Element child : OdfDom.childElements(container)) {
            if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                tables.add(child);
                continue;
            }
            if (OdfDom.is(child, OdfDom.NS_PRESENTATION, "notes")) {
                continue;
            }
            collectTopLevelTables(child, tables, depth + 1);
        }
    }

    private static void copyAttr(Map<String, String> target, Element element, String local, String namespace) {
        String value = OdfDom.attr(element, namespace, local);
        if (value != null) {
            target.put(local, value);
        }
    }

    /**
     * 尽力读取嵌入图表对象：解析 Object N/content.xml 中的表格数据与 chart:series 引用。
     * 解析失败、外部链接或找不到数据时返回空并把 missing[0] 置 true。
     */
    private static String chartText(OdfDocument document, Element frame, boolean[] missing) {
        StringBuilder out = new StringBuilder();
        int objects = 0;
        for (Element descendant : OdfDom.descendants(frame)) {
            if (!OdfDom.is(descendant, OdfDom.NS_DRAW, "object", "object-ole")) {
                continue;
            }
            objects++;
            if (objects > 5) {
                missing[0] = true;
                break;
            }
            String href = OdfDom.attrOr(descendant, OdfDom.NS_XLINK, "href", "");
            if (href.isBlank() || OdfMedia.isExternal(href)) {
                missing[0] = true;
                continue;
            }
            String path = OdfMedia.normalize(href) + "/content.xml";
            try {
                OdfPackage pkg = document.getPackage();
                if (!pkg.contains(path)) {
                    missing[0] = true;
                    continue;
                }
                Document chartDocument = pkg.getDom(path);
                Element chartRoot = chartDocument == null ? null : chartDocument.getDocumentElement();
                if (chartRoot == null) {
                    missing[0] = true;
                    continue;
                }
                String extracted = extractChart(chartRoot, href);
                if (extracted.isEmpty()) {
                    missing[0] = true;
                } else {
                    if (out.length() > 0) {
                        out.append('\n');
                    }
                    out.append(extracted);
                }
            } catch (Exception ex) {
                missing[0] = true;
            }
        }
        if (out.length() > MAX_CHART_CHARS) {
            out.setLength(MAX_CHART_CHARS);
            out.append("…（图表数据过长，已截断）");
        }
        return out.toString();
    }

    private static String extractChart(Element chartRoot, String href) {
        StringBuilder out = new StringBuilder();
        out.append("图表对象（嵌入对象 ").append(href).append("）：");
        List<String> parts = new ArrayList<>();
        int tableIndex = 0;
        for (Element descendant : OdfDom.descendants(chartRoot)) {
            if (OdfDom.is(descendant, OdfDom.NS_TABLE, "table")) {
                tableIndex++;
                OdfTable.Grid grid = OdfTable.build(tableIndex, descendant);
                List<String> rows = new ArrayList<>();
                for (int r = 1; r <= Math.min(grid.rows(), 50); r++) {
                    List<String> cells = new ArrayList<>();
                    for (OdfTable.GridCell cell : grid.row(r)) {
                        if (!cell.covered() && cell.hasContent()) {
                            cells.add(OdfDom.coord(r, cell.col()) + "=" + cell.text());
                        }
                    }
                    if (!cells.isEmpty()) {
                        rows.add(String.join(" | ", cells));
                    }
                }
                if (!rows.isEmpty()) {
                    parts.add("数据表：" + String.join("；", rows));
                }
            }
        }
        for (Element descendant : OdfDom.descendants(chartRoot)) {
            if (!OdfDom.is(descendant, OdfDom.NS_CHART, "series")) {
                continue;
            }
            String values = OdfDom.attr(descendant, OdfDom.NS_CHART, "values-cell-range-address");
            String label = OdfDom.attr(descendant, OdfDom.NS_CHART, "label-cell-address");
            if (values != null || label != null) {
                parts.add("系列（值范围=" + values + "，标签=" + label + "）");
            }
        }
        for (Element descendant : OdfDom.descendants(chartRoot)) {
            if (OdfDom.is(descendant, OdfDom.NS_CHART, "title")) {
                String title = OdfDom.bodyText(descendant, false).replace('\n', ' ').trim();
                if (!title.isEmpty()) {
                    parts.add(0, "标题：" + title);
                    break;
                }
            }
        }
        if (parts.isEmpty()) {
            return "";
        }
        return out.append(String.join("；", parts)).toString();
    }

    List<Slide> slides() {
        return slides;
    }

    int slideCount() {
        return slides.size();
    }

    Slide slide(int number) {
        if (number < 1 || number > slides.size()) {
            throw new com.sprig.application.SprigException("幻灯片序号 " + number + " 超出范围（共 " + slides.size() + " 页）");
        }
        return slides.get(number - 1);
    }

    OdfImages images() {
        return images;
    }

    OdfStyles styles() {
        return styles;
    }
}
