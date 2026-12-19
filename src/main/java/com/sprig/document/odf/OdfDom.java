package com.sprig.document.odf;

import com.sprig.application.SprigException;
import org.odftoolkit.odfdom.pkg.OdfElement;
import org.odftoolkit.odfdom.pkg.OdfName;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * ODFDOM DOM 的只读遍历与文本抽取工具。
 *
 * <p>只使用 ODFDOM/Xerces 已经解析好的 DOM，不自行解析 ZIP/XML；正文文本按 ODF 语义处理
 * text:s、text:tab、text:line-break，并排除批注、脚注、绘图对象和表格。</p>
 */
final class OdfDom {

    static final String NS_OFFICE = "urn:oasis:names:tc:opendocument:xmlns:office:1.0";
    static final String NS_TEXT = "urn:oasis:names:tc:opendocument:xmlns:text:1.0";
    static final String NS_TABLE = "urn:oasis:names:tc:opendocument:xmlns:table:1.0";
    static final String NS_DRAW = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0";
    static final String NS_STYLE = "urn:oasis:names:tc:opendocument:xmlns:style:1.0";
    static final String NS_FO = "urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0";
    static final String NS_SVG = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0";
    static final String NS_XLINK = "http://www.w3.org/1999/xlink";
    static final String NS_PRESENTATION = "urn:oasis:names:tc:opendocument:xmlns:presentation:1.0";
    static final String NS_MANIFEST = "urn:oasis:names:tc:opendocument:xmlns:manifest:1.0";
    static final String NS_ANIM = "urn:oasis:names:tc:opendocument:xmlns:animation:1.0";
    static final String NS_CHART = "urn:oasis:names:tc:opendocument:xmlns:chart:1.0";
    static final String NS_MATH = "http://www.w3.org/1998/Math/MathML";

    private static final int MAX_DEPTH = 200;
    private static final int MAX_SPACE_REPEAT = 10_000;
    private static final int MAX_COL_INDEX = 100_000;

    private OdfDom() {
    }

    static String local(Node node) {
        String name = node.getLocalName();
        return name != null ? name : node.getNodeName();
    }

    static String namespace(Node node) {
        String uri = node.getNamespaceURI();
        return uri == null ? "" : uri;
    }

    static boolean is(Node node, String namespace, String local) {
        return node != null && node.getNodeType() == Node.ELEMENT_NODE
                && local.equals(local(node)) && namespace.equals(namespace(node));
    }

    static boolean is(Node node, String namespace, String local, String... moreLocals) {
        if (node == null || node.getNodeType() != Node.ELEMENT_NODE || !namespace.equals(namespace(node))) {
            return false;
        }
        String name = local(node);
        if (local.equals(name)) {
            return true;
        }
        for (String candidate : moreLocals) {
            if (candidate.equals(name)) {
                return true;
            }
        }
        return false;
    }

    static String attr(Element element, String namespace, String local) {
        if (element == null || !element.hasAttributeNS(namespace, local)) {
            return null;
        }
        return element.getAttributeNS(namespace, local);
    }

    static String attrOr(Element element, String namespace, String local, String fallback) {
        String value = attr(element, namespace, local);
        return value == null ? fallback : value;
    }

    /** 通过 ODFDOM 设置带命名空间的属性（自动注册前缀），用于写入 ODF 值/公式/样式等属性。 */
    static void setAttr(Element element, String namespace, String prefix, String local, String value) {
        if (element instanceof OdfElement odf) {
            odf.setOdfAttributeValue(OdfName.newName(namespace, prefix + ":" + local), value);
        } else {
            element.setAttributeNS(namespace, prefix + ":" + local, value);
        }
    }

    static void removeAttr(Element element, String namespace, String local) {
        element.removeAttributeNS(namespace, local);
    }

    /**
     * 解析重复次数/行号等非负整数属性：缺省返回 fallback，非法或超过 max 时抛出中文拒绝原因。
     * 用于把恶意 number-rows-repeated 等属性挡在展开之前。
     */
    static int countAttr(Element element, String namespace, String local, int fallback, int max, String what) {
        String raw = attr(element, namespace, local);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        long value;
        try {
            value = Long.parseLong(raw.trim());
        } catch (NumberFormatException ex) {
            throw new SprigException(what + "数值非法（" + local + "=" + raw + "），文档可能已损坏", ex);
        }
        if (value < 0) {
            throw new SprigException(what + "不能为负数（" + local + "=" + raw + "），文档可能已损坏");
        }
        if (value > max) {
            throw new SprigException(what + "超过上限 " + max + "（" + local + "=" + raw + "），已拒绝展开以防资源耗尽");
        }
        return (int) value;
    }

    static List<Element> childElements(Node parent) {
        List<Element> result = new ArrayList<>();
        if (parent == null) {
            return result;
        }
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.ELEMENT_NODE) {
                result.add((Element) child);
            }
        }
        return result;
    }

    static List<Element> childElements(Node parent, String namespace, String local) {
        List<Element> result = new ArrayList<>();
        for (Element child : childElements(parent)) {
            if (is(child, namespace, local)) {
                result.add(child);
            }
        }
        return result;
    }

    static Element firstChild(Node parent, String namespace, String local) {
        for (Element child : childElements(parent)) {
            if (is(child, namespace, local)) {
                return child;
            }
        }
        return null;
    }

    static Element parentElement(Node node) {
        Node parent = node == null ? null : node.getParentNode();
        return parent instanceof Element element ? element : null;
    }

    /** 文档顺序的全部后代元素（不含 root），使用显式栈避免恶意深层嵌套导致栈溢出。 */
    static List<Element> descendants(Element root) {
        List<Element> result = new ArrayList<>();
        if (root == null) {
            return result;
        }
        Deque<Node> stack = new ArrayDeque<>();
        pushChildrenReversed(root, stack);
        while (!stack.isEmpty()) {
            Node node = stack.pop();
            if (node.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            result.add((Element) node);
            pushChildrenReversed(node, stack);
        }
        return result;
    }

    private static void pushChildrenReversed(Node parent, Deque<Node> stack) {
        NodeList children = parent.getChildNodes();
        for (int i = children.getLength() - 1; i >= 0; i--) {
            stack.push(children.item(i));
        }
    }

    static boolean isTextParagraph(Element element) {
        return is(element, NS_TEXT, "p", "h");
    }

    /** 解析段落/标题的可见文本；不含批注、脚注、图片与锚定在段内的文本框。 */
    static String paragraphText(Element paragraph) {
        StringBuilder builder = new StringBuilder();
        appendInlineText(paragraph, builder, 0);
        return builder.toString();
    }

    private static void appendInlineText(Node node, StringBuilder builder, int depth) {
        if (depth > MAX_DEPTH) {
            throw new SprigException("文档文本嵌套层级过深，已拒绝解析");
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            short type = child.getNodeType();
            if (type == Node.TEXT_NODE || type == Node.CDATA_SECTION_NODE) {
                builder.append(child.getNodeValue());
                continue;
            }
            if (type != Node.ELEMENT_NODE) {
                continue;
            }
            Element element = (Element) child;
            String ns = namespace(element);
            String name = local(element);
            if (NS_OFFICE.equals(ns)) {
                continue;
            }
            if (NS_TEXT.equals(ns)) {
                switch (name) {
                    case "s" -> builder.append(" ".repeat(spaceCount(element)));
                    case "tab" -> builder.append('\t');
                    case "line-break" -> builder.append('\n');
                    case "soft-page-break", "note", "note-body", "note-citation" -> {
                        // 脚注正文不属于当前段落文本。
                    }
                    default -> appendInlineText(element, builder, depth + 1);
                }
                continue;
            }
            if (NS_DRAW.equals(ns) || NS_TABLE.equals(ns) || NS_MATH.equals(ns)) {
                continue;
            }
            appendInlineText(element, builder, depth + 1);
        }
    }

    private static int spaceCount(Element element) {
        String raw = attr(element, NS_TEXT, "c");
        if (raw == null || raw.isBlank()) {
            return 1;
        }
        try {
            int count = Integer.parseInt(raw.trim());
            return Math.max(0, Math.min(MAX_SPACE_REPEAT, count));
        } catch (NumberFormatException ex) {
            return 1;
        }
    }

    /** 按顺序收集 root 下的段落/标题文本；skipTables 用于表格单元格与文本框，避免把表格内容重复计入。 */
    static List<String> paragraphTexts(Element root, boolean skipTables, boolean skipDraw) {
        List<String> parts = new ArrayList<>();
        collectParagraphs(root, parts, skipTables, skipDraw, 0);
        return parts;
    }

    private static void collectParagraphs(Node node, List<String> parts, boolean skipTables,
                                          boolean skipDraw, int depth) {
        if (depth > MAX_DEPTH) {
            throw new SprigException("文档文本嵌套层级过深，已拒绝解析");
        }
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element element = (Element) child;
            if (isTextParagraph(element)) {
                parts.add(paragraphText(element));
                continue;
            }
            if (is(element, NS_OFFICE, "annotation", "annotation-end")) {
                continue;
            }
            if (is(element, NS_TEXT, "note")) {
                continue;
            }
            if (skipTables && is(element, NS_TABLE, "table")) {
                continue;
            }
            String ns = namespace(element);
            String name = local(element);
            if (skipDraw && (NS_DRAW.equals(ns) || "urn:oasis:names:tc:opendocument:xmlns:dr3d:1.0".equals(ns))) {
                continue;
            }
            if (NS_DRAW.equals(ns) && SetOf.NON_TEXT_DRAW.contains(name)) {
                continue;
            }
            collectParagraphs(element, parts, skipTables, skipDraw, depth + 1);
        }
    }

    /** 表格单元格显示文本：单元格内段落按换行拼接；忽略嵌套表格、绘图对象与脚注。 */
    static String cellText(Element cell) {
        List<String> parts = paragraphTexts(cell, true, true);
        return String.join("\n", parts);
    }

    /** 取一个元素内全部段落文本（用于文本框/备注），不跳过表格；备注里的表格文字也按行返回。 */
    static String bodyText(Element root, boolean skipTables) {
        return String.join("\n", paragraphTexts(root, skipTables, false));
    }

    static int parseOutlineLevel(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        try {
            int level = Integer.parseInt(raw.trim());
            return level >= 1 && level <= 10 ? level : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    static String colName(int col) {
        if (col < 1) {
            throw new IllegalArgumentException("列号必须从 1 开始");
        }
        StringBuilder builder = new StringBuilder();
        int current = col;
        while (current > 0) {
            int remainder = (current - 1) % 26;
            builder.append((char) ('A' + remainder));
            current = (current - 1) / 26;
        }
        return builder.reverse().toString();
    }

    static String coord(int row, int col) {
        return colName(col) + row;
    }

    record CellRef(int row, int col) {
    }

    /** 解析 A1 形式坐标；仅接受字母列 + 正数行，范围上限由调用方按格式预算校验。 */
    static CellRef parseCellRef(String raw) {
        if (raw == null) {
            throw new SprigException("缺少单元格坐标（示例：A1）");
        }
        String text = raw.trim().toUpperCase(Locale.ROOT);
        int split = 0;
        while (split < text.length() && Character.isLetter(text.charAt(split))) {
            split++;
        }
        if (split == 0 || split > 3 || split == text.length()) {
            throw new SprigException("单元格坐标不合法: " + raw + "（示例：A1、B2）");
        }
        long col = 0;
        for (int i = 0; i < split; i++) {
            col = col * 26 + (text.charAt(i) - 'A' + 1);
            if (col > MAX_COL_INDEX) {
                throw new SprigException("单元格列号超出支持范围: " + raw);
            }
        }
        long row;
        try {
            row = Long.parseLong(text.substring(split));
        } catch (NumberFormatException ex) {
            throw new SprigException("单元格坐标不合法: " + raw + "（示例：A1、B2）");
        }
        if (row < 1 || row > 1_048_576) {
            throw new SprigException("单元格行号超出支持范围: " + raw);
        }
        return new CellRef((int) row, (int) col);
    }

    private static final class SetOf {
        private static final java.util.Set<String> NON_TEXT_DRAW = java.util.Set.of(
                "image", "page-thumbnail", "object", "object-ole", "plugin", "applet",
                "floating-frame", "control", "connector", "line", "measure", "caption");

        private SetOf() {
        }
    }
}
