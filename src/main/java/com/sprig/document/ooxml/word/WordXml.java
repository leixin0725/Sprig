package com.sprig.document.ooxml.word;

import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.xmlbeans.XmlCursor;
import org.apache.xmlbeans.XmlObject;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTR;

import javax.xml.namespace.QName;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OOXML 细粒度结构判断：标题级别、段落/run 复杂度、纯文本 run 替换。
 *
 * <p>严格写入只接受“直接子元素为 pPr/r/书签/校对标记”的段落与“rPr/t（及版式提示 lastRenderedPageBreak）”的 run；
 * 其余结构（超链接、域、批注、修订、图片、制表符、换行等）一律识别为复杂结构并拒绝，避免部分替换破坏结构。</p>
 */
final class WordXml {

    static final String W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    private static final Pattern HEADING_STYLE = Pattern.compile("^(?:heading|标题|h)\\s*([1-6])$", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMPLEX_TOKEN = Pattern.compile(
            "<(?:[A-Za-z_][\\w.-]*:)?(hyperlink|fldSimple|fldChar|instrText|sdt|ins|del|delText|delInstrText"
                    + "|moveFrom|moveTo|commentRangeStart|commentRangeEnd|commentReference"
                    + "|footnoteReference|endnoteReference|drawing|pict|object|oMath|oMathPara|smartTag|customXml"
                    + "|altChunk|subDoc|sym)\\b");
    private static final Map<String, String> COMPLEX_LABELS = Map.ofEntries(
            Map.entry("hyperlink", "超链接"),
            Map.entry("fldSimple", "域"), Map.entry("fldChar", "域"), Map.entry("instrText", "域"),
            Map.entry("sdt", "内容控件"),
            Map.entry("ins", "修订"), Map.entry("del", "修订"), Map.entry("delText", "修订"),
            Map.entry("delInstrText", "修订"), Map.entry("moveFrom", "修订"), Map.entry("moveTo", "修订"),
            Map.entry("commentRangeStart", "批注"), Map.entry("commentRangeEnd", "批注"),
            Map.entry("commentReference", "批注"),
            Map.entry("footnoteReference", "脚注/尾注引用"), Map.entry("endnoteReference", "脚注/尾注引用"),
            Map.entry("drawing", "图片/图形"), Map.entry("pict", "图片/图形"), Map.entry("object", "嵌入对象"),
            Map.entry("oMath", "公式"), Map.entry("oMathPara", "公式"),
            Map.entry("smartTag", "智能标记/自定义 XML"), Map.entry("customXml", "智能标记/自定义 XML"),
            Map.entry("altChunk", "外部内容块"), Map.entry("subDoc", "子文档"), Map.entry("sym", "符号"));
    private static final Map<String, String> ELEMENT_LABELS = Map.ofEntries(
            Map.entry("hyperlink", "超链接"), Map.entry("fldSimple", "域（w:fldSimple）"),
            Map.entry("fldChar", "域（w:fldChar）"), Map.entry("instrText", "域代码（w:instrText）"),
            Map.entry("sdt", "内容控件（w:sdt）"), Map.entry("ins", "修订插入（w:ins）"),
            Map.entry("del", "修订删除（w:del）"), Map.entry("moveFrom", "修订移动（w:moveFrom）"),
            Map.entry("moveTo", "修订移动（w:moveTo）"), Map.entry("delText", "删除修订文本"),
            Map.entry("commentRangeStart", "批注标记"), Map.entry("commentRangeEnd", "批注标记"),
            Map.entry("commentReference", "批注引用"), Map.entry("footnoteReference", "脚注引用"),
            Map.entry("endnoteReference", "尾注引用"), Map.entry("drawing", "图片/图形（w:drawing）"),
            Map.entry("pict", "图片/图形（w:pict）"), Map.entry("object", "嵌入对象（w:object）"),
            Map.entry("oMath", "公式"), Map.entry("oMathPara", "公式"), Map.entry("smartTag", "智能标记"),
            Map.entry("customXml", "自定义 XML"), Map.entry("altChunk", "外部内容块"), Map.entry("subDoc", "子文档"),
            Map.entry("tab", "制表符（w:tab）"), Map.entry("br", "换行（w:br）"), Map.entry("cr", "回车（w:cr）"),
            Map.entry("sym", "符号（w:sym）"), Map.entry("tbl", "嵌套表格（w:tbl）"),
            Map.entry("tcPrChange", "单元格属性修订"), Map.entry("pPrChange", "段落属性修订"),
            Map.entry("rPrChange", "run 属性修订"));

    private WordXml() {
    }

    record ParagraphShape(boolean simple, String reason, List<String> runTexts) {
        String joinedText() {
            return String.join("", runTexts);
        }
    }

    static List<QName> childElements(XmlObject object) {
        List<QName> names = new ArrayList<>();
        try (XmlCursor cursor = object.newCursor()) {
            cursor.selectPath("child::*");
            while (cursor.toNextSelection()) {
                names.add(cursor.getName());
            }
        }
        return names;
    }

    static List<String> childLocalNames(XmlObject object) {
        return childElements(object).stream().map(QName::getLocalPart).toList();
    }

    static boolean inWordNamespace(QName name) {
        return W_NS.equals(name.getNamespaceURI());
    }

    static String labelOf(String localName) {
        return ELEMENT_LABELS.getOrDefault(localName, "w:" + localName);
    }

    /**
     * 分析段落是否满足严格替换条件。复杂段落给出可执行的中文原因；纯文本段落返回各 run 文本供定位。
     */
    static ParagraphShape analyzeParagraph(XWPFParagraph paragraph) {
        List<String> problems = new ArrayList<>();
        for (QName name : childElements(paragraph.getCTP())) {
            String local = name.getLocalPart();
            if (!inWordNamespace(name)) {
                problems.add("含其他命名空间元素 " + local);
                continue;
            }
            if (local.equals("pPr") || local.equals("r") || local.equals("bookmarkStart")
                    || local.equals("bookmarkEnd") || local.equals("proofErr")
                    || local.equals("permStart") || local.equals("permEnd")) {
                continue;
            }
            problems.add("段落含" + labelOf(local));
        }
        List<XWPFRun> runs = paragraph.getRuns();
        List<String> runTexts = new ArrayList<>(runs.size());
        for (XWPFRun run : runs) {
            runTexts.add(run.text() == null ? "" : run.text());
            if (!problems.isEmpty()) {
                continue;
            }
            for (QName name : childElements(run.getCTR())) {
                String local = name.getLocalPart();
                if (!inWordNamespace(name)) {
                    problems.add("run 内含其他命名空间元素 " + local);
                    continue;
                }
                if (local.equals("rPr") || local.equals("t") || local.equals("lastRenderedPageBreak")) {
                    continue;
                }
                problems.add("run 内含" + labelOf(local));
                break;
            }
        }
        if (problems.isEmpty()) {
            return new ParagraphShape(true, "", List.copyOf(runTexts));
        }
        return new ParagraphShape(false, String.join("、", new LinkedHashSet<>(problems)), List.copyOf(runTexts));
    }

    /** 读取用的复杂度说明：按出现顺序识别超链接、域、批注、修订、图片、公式等对象。 */
    static List<String> complexityLabels(XmlObject part) {
        String xml = xmlOf(part);
        Map<String, String> labels = new LinkedHashMap<>();
        Matcher matcher = COMPLEX_TOKEN.matcher(xml);
        while (matcher.find()) {
            labels.putIfAbsent(matcher.group(1), COMPLEX_LABELS.getOrDefault(matcher.group(1), "复杂对象"));
        }
        return List.copyOf(labels.values());
    }

    static String readNoteForLabel(String label) {
        return switch (label) {
            case "超链接" -> "含超链接，已读取显示文字";
            case "域" -> "含域，仅读取显示结果文字，域代码未展开";
            case "内容控件" -> "含内容控件，仅读取其显示文字";
            case "修订" -> "含修订标记，仅读取当前可见文字（插入内容可能显示，删除内容不显示）";
            case "批注" -> "含批注标记，批注内容未读取";
            case "脚注/尾注引用" -> "含脚注/尾注引用，注释内容未读取";
            case "图片/图形" -> "含图片/图形对象，仅读取文字（图片可用 image:N 提取）";
            case "嵌入对象" -> "含嵌入对象，未读取其内容";
            case "公式" -> "含公式，仅读取可能不完整的文字";
            case "智能标记/自定义 XML" -> "含智能标记/自定义 XML，仅读取可见文字";
            case "外部内容块" -> "含外部内容块，未读取其中内容";
            case "子文档" -> "含子文档引用，未读取子文档内容";
            case "符号" -> "含符号字符，可能未按原字形显示";
            default -> "含" + label + "，仅读取可见文字";
        };
    }

    static int headingLevel(XWPFParagraph paragraph) {
        CTPPr ppr = paragraph.getCTP().getPPr();
        if (ppr != null && ppr.isSetOutlineLvl() && ppr.getOutlineLvl() != null
                && ppr.getOutlineLvl().getVal() != null) {
            int value = ppr.getOutlineLvl().getVal().intValue();
            if (value >= 0 && value <= 5) {
                return value + 1;
            }
        }
        int level = headingLevelFromStyle(styleId(paragraph));
        if (level == 0) {
            level = headingLevelFromStyle(styleName(paragraph));
        }
        return level;
    }

    static int headingLevelFromStyle(String style) {
        if (style == null || style.isBlank()) {
            return 0;
        }
        Matcher matcher = HEADING_STYLE.matcher(style.trim());
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
    }

    static String styleId(XWPFParagraph paragraph) {
        String style = paragraph.getStyleID();
        return style == null ? "" : style;
    }

    static String styleName(XWPFParagraph paragraph) {
        try {
            String style = paragraph.getStyle();
            return style == null ? "" : style;
        } catch (RuntimeException ex) {
            // 样式部件缺失或命名空间异常时仅放弃按样式名识别标题，不影响正文读取。
            return "";
        }
    }

    /**
     * 将简单 run 的文本整体替换为新文本：先清空全部 w:t 再写入单个 w:t（POI 会为前后空白补 xml:space="preserve"），
     * 不触碰 rPr，因此字符样式保留。注意 XWPFRun.setText(String) 是追加到末尾，不能直接用于替换。
     */
    static void replaceRunText(XWPFRun run, String newText) {
        CTR ctr = run.getCTR();
        while (ctr.sizeOfTArray() > 0) {
            ctr.removeT(0);
        }
        if (newText != null && !newText.isEmpty()) {
            run.setText(newText);
        }
    }

    static String xmlOf(XmlObject object) {
        return object == null ? "" : object.xmlText();
    }

    static Set<String> distinctMessages(List<String> messages) {
        return new LinkedHashSet<>(messages);
    }
}
