package com.sprig.document.odf;

import org.odftoolkit.odfdom.doc.OdfDocument;
import org.odftoolkit.odfdom.pkg.OdfElement;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 样式解析：把 text:h 的 outline-level 与段落样式的 default-outline-level/样式名统一成 1..10 的标题级别。
 * 样式定义来自 content.xml 与 styles.xml 的 style:style；解析失败时退回样式名启发式。
 */
final class OdfStyles {

    private static final Pattern HEADING_PATTERN = Pattern.compile("(?i)^heading[\\s_-]*(\\d{1,2})$");
    private static final Pattern CHINESE_HEADING_PATTERN = Pattern.compile("^标题[\\s_-]*(\\d{1,2})$");
    private static final Pattern TITLE_PATTERN = Pattern.compile("(?i)^(title|标题)$");
    private static final Pattern SUBTITLE_PATTERN = Pattern.compile("(?i)^(subtitle|副标题)$");

    private final Map<String, Element> paragraphStyles = new HashMap<>();
    private final Map<String, Element> allStyles = new HashMap<>();
    private Element stylesRoot;

    OdfStyles(OdfDocument document, Element contentRoot) {
        if (contentRoot != null) {
            indexStyles(contentRoot);
        }
        try {
            OdfElement stylesRoot = document.getStylesDom() == null ? null : document.getStylesDom().getRootElement();
            if (stylesRoot != null) {
                this.stylesRoot = stylesRoot;
                indexStyles(stylesRoot);
            }
        } catch (Exception ex) {
            // styles.xml 缺失或损坏时仍可用 text:h 的 outline-level 与样式名启发式，不阻断正文读取。
        }
    }

    private void indexStyles(Element root) {
        for (Element element : OdfDom.descendants(root)) {
            if (!OdfDom.is(element, OdfDom.NS_STYLE, "style")) {
                continue;
            }
            String name = OdfDom.attr(element, OdfDom.NS_STYLE, "name");
            if (name == null || name.isBlank()) {
                continue;
            }
            allStyles.put(name, element);
            String family = OdfDom.attr(element, OdfDom.NS_STYLE, "family");
            if (family == null || "paragraph".equals(family)) {
                paragraphStyles.put(name, element);
            }
        }
    }

    boolean hasStyle(String name) {
        return name != null && allStyles.containsKey(name);
    }

    boolean hasMasterPage(String name) {
        if (stylesRoot == null) {
            return false;
        }
        for (Element element : OdfDom.descendants(stylesRoot)) {
            if (OdfDom.is(element, OdfDom.NS_STYLE, "master-page") && name.equals(OdfDom.attr(element, OdfDom.NS_STYLE, "name"))) {
                return true;
            }
        }
        return false;
    }

    boolean hasListStyle(String name) {
        if (stylesRoot == null) {
            return false;
        }
        for (Element element : OdfDom.descendants(stylesRoot)) {
            if (OdfDom.is(element, OdfDom.NS_TEXT, "list-style")
                    && name.equals(OdfDom.attr(element, OdfDom.NS_STYLE, "name"))) {
                return true;
            }
        }
        return false;
    }

    /** 返回 1..10 的标题级别；0 表示普通段落。 */
    int headingLevel(Element paragraph) {
        boolean headingElement = OdfDom.is(paragraph, OdfDom.NS_TEXT, "h");
        if (headingElement) {
            int direct = OdfDom.parseOutlineLevel(OdfDom.attr(paragraph, OdfDom.NS_TEXT, "outline-level"));
            if (direct > 0) {
                return direct;
            }
        }
        String styleName = OdfDom.attr(paragraph, OdfDom.NS_TEXT, "style-name");
        int fromStyle = levelFromStyleChain(styleName);
        if (fromStyle > 0) {
            return fromStyle;
        }
        int fromName = levelFromName(styleName);
        if (fromName > 0) {
            return fromName;
        }
        return headingElement ? 1 : 0;
    }

    private int levelFromStyleChain(String styleName) {
        String current = styleName;
        for (int depth = 0; depth < 10 && current != null && !current.isBlank(); depth++) {
            Element style = paragraphStyles.get(current);
            if (style == null) {
                return levelFromName(current);
            }
            int level = outlineLevelOf(style);
            if (level > 0) {
                return level;
            }
            level = levelFromName(current);
            if (level > 0) {
                return level;
            }
            level = levelFromName(OdfDom.attr(style, OdfDom.NS_STYLE, "display-name"));
            if (level > 0) {
                return level;
            }
            current = OdfDom.attr(style, OdfDom.NS_STYLE, "parent-style-name");
        }
        return 0;
    }

    private static int outlineLevelOf(Element style) {
        int level = OdfDom.parseOutlineLevel(OdfDom.attr(style, OdfDom.NS_STYLE, "default-outline-level"));
        if (level > 0) {
            return level;
        }
        for (Element properties : OdfDom.childElements(style)) {
            if (!OdfDom.is(properties, OdfDom.NS_STYLE, "paragraph-properties")) {
                continue;
            }
            level = OdfDom.parseOutlineLevel(OdfDom.attr(properties, OdfDom.NS_STYLE, "default-outline-level"));
            if (level == 0) {
                level = OdfDom.parseOutlineLevel(OdfDom.attr(properties, OdfDom.NS_TEXT, "outline-level"));
            }
            if (level > 0) {
                return level;
            }
        }
        return 0;
    }

    private static int levelFromName(String name) {
        if (name == null || name.isBlank()) {
            return 0;
        }
        String trimmed = name.trim();
        Matcher matcher = HEADING_PATTERN.matcher(trimmed);
        if (matcher.matches()) {
            return clampLevel(Integer.parseInt(matcher.group(1)));
        }
        matcher = CHINESE_HEADING_PATTERN.matcher(trimmed);
        if (matcher.matches()) {
            return clampLevel(Integer.parseInt(matcher.group(1)));
        }
        if (TITLE_PATTERN.matcher(trimmed).matches()) {
            return 1;
        }
        if (SUBTITLE_PATTERN.matcher(trimmed).matches()) {
            return 2;
        }
        return 0;
    }

    private static int clampLevel(int level) {
        return level >= 1 && level <= 10 ? level : 0;
    }
}
