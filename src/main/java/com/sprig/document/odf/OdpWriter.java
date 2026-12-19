package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.dom.element.draw.DrawTextBoxElement;
import org.odftoolkit.odfdom.dom.element.text.TextListItemElement;
import org.odftoolkit.odfdom.dom.element.text.TextListElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODP 写入：对顶层文本框（frame:M / title / body）整体替换文字，并核对几何、其余框、页数、备注与媒体。 */
final class OdpWriter {

    private static final int MAX_TEXT_CHARS = 100_000;
    private static final Pattern FRAME_LOCATION = Pattern.compile(
            "^slide:([1-9]\\d{0,6})!(frame:([1-9]\\d{0,6})|title|body|notes)$");

    private OdpWriter() {
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentMutationRequest request) {
        String operation = request.operation().trim().toLowerCase(Locale.ROOT);
        return switch (operation) {
            case "create" -> OdpCreator.create(source, tempOutput, request);
            case "set_frame_text" -> setFrameText(source, tempOutput, request);
            default -> throw new SprigException("ODP 不支持操作 " + request.operation()
                    + "（支持 create、set_frame_text）");
        };
    }

    // ---------------------------------------------------------------- set_frame_text

    private record FrameTarget(int slideNumber, int frameNumber, String label) {
        boolean byFrame() {
            return frameNumber > 0;
        }
    }

    private static FrameTarget parseTarget(String location, OdpModel model) {
        Matcher matcher = FRAME_LOCATION.matcher(location == null ? "" : location.trim());
        if (!matcher.matches()) {
            throw new SprigException("set_frame_text 需要 location=slide:N!frame:M、slide:N!title 或 slide:N!body，当前: " + location);
        }
        int slideNumber = Integer.parseInt(matcher.group(1));
        String selector = matcher.group(2);
        if ("notes".equals(selector)) {
            throw new SprigException("set_frame_text 不支持修改备注（slide:N!notes）；仅支持 slide:N!frame:M、slide:N!title、slide:N!body");
        }
        OdpModel.Slide slide = model.slide(slideNumber);
        if (selector.startsWith("frame:")) {
            int frameNumber = Integer.parseInt(matcher.group(3));
            if (frameNumber < 1 || frameNumber > slide.frames().size()) {
                throw new SprigException("第 " + slideNumber + " 页没有 frame:" + frameNumber + "（共 " + slide.frames().size()
                        + " 个顶层形状/文本框）");
            }
            return new FrameTarget(slideNumber, frameNumber, "frame:" + frameNumber);
        }
        if ("title".equals(selector)) {
            OdpModel.Frame frame = slide.titleFrame();
            if (frame == null) {
                throw new SprigException("第 " + slideNumber + " 页没有标题框（presentation:class=title 或标题样式）；可用 slide:"
                        + slideNumber + "!frame:M 定位具体文本框");
            }
            return new FrameTarget(slideNumber, frame.number(), "title（frame:" + frame.number() + "）");
        }
        OdpModel.Frame frame = slide.bodyFrame();
        if (frame == null) {
            throw new SprigException("第 " + slideNumber + " 页没有正文框（presentation:class=body 或无文本正文形状）；可用 slide:"
                    + slideNumber + "!frame:M 定位具体文本框");
        }
        return new FrameTarget(slideNumber, frame.number(), "body（frame:" + frame.number() + "）");
    }

    private record FrameTextPlan(FrameTarget target, String oldText, DeckState before) {
    }

    private static DocumentMutationDraft setFrameText(Path source, Path tempOutput, DocumentMutationRequest request) {
        if (request.expectedOldValue() == null) {
            throw new SprigException("set_frame_text 必须提供 expectedOldValue 以核对目标文本框原文，已拒绝修改");
        }
        if (request.newValue() == null) {
            throw new SprigException("set_frame_text 必须提供 newValue");
        }
        String expectedOld = TextSlicing.normalizeNewlines(request.expectedOldValue());
        String normalizedNew = TextSlicing.normalizeNewlines(request.newValue());
        if (normalizedNew.length() > MAX_TEXT_CHARS) {
            throw new SprigException("newValue 超过 " + MAX_TEXT_CHARS + " 字符上限，请拆分为多个文本框或分页");
        }
        List<String> warnings = new ArrayList<>();
        String[] newLines = normalizedNew.split("\n", -1);
        FrameTextPlan plan;
        try (OdfContainer.Loaded loaded = OdfContainer.open(source, OdfKind.ODP)) {
            if (loaded.activeContent()) {
                throw new SprigException("ODP 文档包含宏、脚本或其他活动内容，禁止写入；请先移除活动内容后再试");
            }
            OdpModel model = OdpModel.build(loaded);
            FrameTarget target = parseTarget(request.location(), model);
            plan = applyFrameText(loaded, model, target, source, tempOutput, request.location(), expectedOld,
                    normalizedNew, newLines, warnings);
        }
        try (OdfContainer.Loaded reopened = OdfContainer.open(tempOutput, OdfKind.ODP)) {
            verifyFrameText(reopened, tempOutput, plan.target(), normalizedNew, plan.before());
        }
        return frameTextDraft(plan, normalizedNew, newLines, warnings);
    }

    /** 校验原文/目标框结构、生成替换警告，重建文本框并保存临时输出，返回替换前快照。 */
    private static FrameTextPlan applyFrameText(OdfContainer.Loaded loaded, OdpModel model, FrameTarget target,
                                                Path source, Path tempOutput, String location, String expectedOld,
                                                String normalizedNew, String[] newLines, List<String> warnings) {
        OdpModel.Slide slide = model.slide(target.slideNumber());
        OdpModel.Frame frame = slide.frames().get(target.frameNumber() - 1);
        String oldText = frame.text();
        if (!oldText.equals(expectedOld)) {
            throw new SprigException("目标文本框 " + location + " 的当前内容与 expectedOldValue 不一致，已拒绝修改（当前内容: "
                    + snippet(oldText) + "）");
        }
        Element box = singleTextBox(frame);
        List<Element> textChildren = validateTextBoxChildren(box, location);
        TextBoxTemplate template = captureTemplate(textChildren);
        if (template.paragraphCount() > 1 || template.inlineComplex()) {
            warnings.add("目标文本框原有 " + template.paragraphCount() + " 段" + (template.inlineComplex() ? "或内联字符样式" : "")
                    + "，已整体替换为纯文本；保留" + (template.listMode() ? "原列表与首段的基本样式" : "首段段落样式") + "，局部字符格式未保留");
        }
        if (normalizedNew.length() > Math.max(oldText.length() * 3L / 2 + 20, oldText.length() + 60L)
                || newLines.length > Math.max(template.paragraphCount() * 2 + 2, template.paragraphCount() + 4)) {
            warnings.add("新文本较原文明显变长（" + oldText.length() + " → " + normalizedNew.length() + " 字符，"
                    + template.paragraphCount() + " → " + newLines.length + " 段），可能超出文本框导致溢出；请在演示软件中检查排版");
        }
        DeckState before = DeckState.of(model, source);
        rebuildTextBox(loaded.contentDom(), box, template, newLines);
        OdfContainer.save(loaded.document(), tempOutput, OdfKind.ODP);
        return new FrameTextPlan(target, oldText, before);
    }

    /** 重开核对页数、各页名称/备注/形状、几何样式、表格图片、目标文本与其他框文本、媒体摘要。 */
    private static void verifyFrameText(OdfContainer.Loaded reopened, Path tempOutput, FrameTarget target,
                                        String normalizedNew, DeckState before) {
        OdpModel after = OdpModel.build(reopened);
        if (after.slideCount() != before.slides().size()) {
            throw new SprigException("修改后校验失败：幻灯片页数发生变化");
        }
        for (int s = 0; s < after.slideCount(); s++) {
            verifySlideAfter(after.slide(s + 1), before.slides().get(s), s + 1, target, normalizedNew);
        }
        OdfContainer.MediaDigest mediaAfter = OdfContainer.mediaDigest(tempOutput);
        if (mediaAfter.count() != before.media().count() || !mediaAfter.digest().equals(before.media().digest())) {
            throw new SprigException("修改后校验失败：ZIP 媒体/嵌入对象条目发生变化");
        }
    }

    private static void verifySlideAfter(OdpModel.Slide slideAfter, SlideState slideBefore, int page,
                                         FrameTarget target, String normalizedNew) {
        if (!Objects.equals(slideBefore.name(), slideAfter.name())) {
            throw new SprigException("修改后校验失败：第 " + page + " 页的 draw:name 发生变化");
        }
        if (!slideBefore.notes().equals(slideAfter.notes())
                || !slideBefore.notesImages().equals(imageIndexes(slideAfter.notesImages()))) {
            throw new SprigException("修改后校验失败：第 " + page + " 页备注或备注图片发生变化");
        }
        if (slideBefore.frames().size() != slideAfter.frames().size()) {
            throw new SprigException("修改后校验失败：第 " + page + " 页形状数量发生变化");
        }
        for (int f = 0; f < slideAfter.frames().size(); f++) {
            verifyFrameAfter(slideAfter.frames().get(f), slideBefore.frames().get(f), page, target, normalizedNew);
        }
    }

    private static void verifyFrameAfter(OdpModel.Frame frameAfter, FrameState frameBefore, int page,
                                         FrameTarget target, String normalizedNew) {
        FrameState frameNow = FrameState.of(frameAfter);
        boolean isTarget = page == target.slideNumber() && frameAfter.number() == target.frameNumber();
        if (!frameBefore.attrs().equals(frameNow.attrs())) {
            throw new SprigException("修改后校验失败：第 " + page + " 页 frame:" + frameAfter.number()
                    + " 的几何或样式属性发生变化");
        }
        if (!frameBefore.tables().equals(frameNow.tables()) || !frameBefore.images().equals(frameNow.images())) {
            throw new SprigException("修改后校验失败：第 " + page + " 页 frame:" + frameAfter.number()
                    + " 的表格或图片发生变化");
        }
        if (isTarget) {
            if (!normalizedNew.equals(frameAfter.text())) {
                throw new SprigException("修改后校验失败：目标文本框文字与新值不一致");
            }
        } else if (!frameBefore.text().equals(frameAfter.text())) {
            throw new SprigException("修改后校验失败：非目标文本框 第 " + page + " 页 frame:" + frameAfter.number()
                    + " 的文字发生变化");
        }
    }

    private static DocumentMutationDraft frameTextDraft(FrameTextPlan plan, String normalizedNew, String[] newLines,
                                                        List<String> warnings) {
        FrameTarget target = plan.target();
        DeckState before = plan.before();
        String oldText = plan.oldText();
        SlideState targetSlide = before.slides().get(target.slideNumber() - 1);
        FrameState targetState = targetSlide.frames().get(target.frameNumber() - 1);
        String geometry = geometryText(targetState.attrs());
        int otherFrames = -1;
        for (SlideState slide : before.slides()) {
            otherFrames += slide.frames().size();
        }
        List<String> invariants = new ArrayList<>();
        invariants.add("目标文本框 slide:" + target.slideNumber() + "!" + target.label() + " 文本已更新为新值（"
                + newLines.length + " 段，保留" + (targetState != null ? "基本段样式" : "基本样式") + "）");
        invariants.add("目标框几何与样式属性未变化（" + geometry + "）");
        invariants.add("其余 " + otherFrames + " 个文本框的文字、几何与内联内容未变化");
        invariants.add("幻灯片页数仍为 " + before.slides().size() + "，其它页内容与全部备注未变化");
        invariants.add("ZIP 媒体与嵌入对象条目未变化（" + before.media().count() + " 个，摘要一致）");
        String summary = "已将第 " + target.slideNumber() + " 页 " + target.label() + " 的文本由「" + snippet(oldText)
                + "」替换为「" + snippet(normalizedNew) + "」（" + oldText.length() + " → " + normalizedNew.length()
                + " 字符，" + newLines.length + " 段），保留文本框几何与基本样式；其余框、页数与媒体未变化";
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    // ---------------------------------------------------------------- 文本框结构与模板

    private record TextBoxTemplate(boolean listMode, Map<String, String> listAttrs, Map<String, String> itemAttrs,
                                   Map<String, String> paragraphAttrs, int paragraphCount, boolean inlineComplex) {
    }

    private static String snippet(String text) {
        return TextSlicing.singleLine(text, 30);
    }

    private static Element singleTextBox(OdpModel.Frame frame) {
        List<Element> boxes = new ArrayList<>();
        collectTextBoxes(frame.element(), boxes, true);
        if (boxes.isEmpty()) {
            throw new SprigException("目标形状 " + "frame:" + frame.number() + " 不是文本框（没有 draw:text-box），无法替换文字；"
                    + "表格/图片/图表请用 read 查看");
        }
        if (boxes.size() > 1) {
            throw new SprigException("目标形状 frame:" + frame.number() + " 包含 " + boxes.size()
                    + " 个文本框，无法安全整体替换；请先用 slide:N!frame:M 精确定位单个文本框，或在演示软件中拆分");
        }
        return boxes.get(0);
    }

    private static void collectTextBoxes(Element container, List<Element> boxes, boolean top) {
        for (Element child : OdfDom.childElements(container)) {
            if (OdfDom.is(child, OdfDom.NS_DRAW, "text-box")) {
                boxes.add(child);
                continue;
            }
            if (OdfDom.is(child, OdfDom.NS_DRAW, "image", "object", "object-ole", "plugin", "applet")
                    || OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                continue;
            }
            collectTextBoxes(child, boxes, false);
        }
    }

    private static List<Element> validateTextBoxChildren(Element box, String location) {
        List<Element> children = OdfDom.childElements(box);
        for (Element child : children) {
            boolean plain = OdfDom.is(child, OdfDom.NS_TEXT, "p", "h");
            boolean list = OdfDom.is(child, OdfDom.NS_TEXT, "list");
            if (!plain && !list) {
                throw new SprigException("目标文本框 " + location + " 包含非文本内容或复杂结构（" + OdfDom.local(child)
                        + "），无法安全整体替换文字；表格/图片/嵌入对象请保留原样");
            }
            if (list) {
                for (Element item : OdfDom.childElements(child)) {
                    if (!OdfDom.is(item, OdfDom.NS_TEXT, "list-item")) {
                        throw new SprigException("目标文本框 " + location + " 的列表含嵌套或复杂结构（" + OdfDom.local(item)
                                + "），无法安全整体替换；请在演示软件中简化后重试");
                    }
                    for (Element inner : OdfDom.childElements(item)) {
                        if (!OdfDom.is(inner, OdfDom.NS_TEXT, "p", "h")) {
                            throw new SprigException("目标文本框 " + location + " 的列表项含非段落内容（" + OdfDom.local(inner)
                                    + "），无法安全整体替换；请在演示软件中简化后重试");
                        }
                    }
                }
            }
        }
        for (Node child = box.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.TEXT_NODE && !child.getNodeValue().isBlank()) {
                throw new SprigException("目标文本框 " + location + " 含直接文本节点而非段落结构，无法安全替换");
            }
        }
        return children;
    }

    private static TextBoxTemplate captureTemplate(List<Element> children) {
        boolean listMode = children.size() == 1 && OdfDom.is(children.get(0), OdfDom.NS_TEXT, "list");
        Element firstParagraph = null;
        Element firstList = null;
        Element firstItem = null;
        int paragraphCount = 0;
        boolean inlineComplex = false;
        for (Element child : children) {
            if (OdfDom.is(child, OdfDom.NS_TEXT, "p", "h")) {
                paragraphCount++;
                if (firstParagraph == null) {
                    firstParagraph = child;
                }
                if (!OdfDom.childElements(child).isEmpty()) {
                    inlineComplex = true;
                }
                continue;
            }
            if (OdfDom.is(child, OdfDom.NS_TEXT, "list")) {
                if (firstList == null) {
                    firstList = child;
                }
                for (Element item : OdfDom.childElements(child)) {
                    if (firstItem == null) {
                        firstItem = item;
                    }
                    for (Element paragraph : OdfDom.childElements(item)) {
                        paragraphCount++;
                        if (firstParagraph == null) {
                            firstParagraph = paragraph;
                        }
                        if (!OdfDom.childElements(paragraph).isEmpty()) {
                            inlineComplex = true;
                        }
                    }
                }
            }
        }
        return new TextBoxTemplate(listMode, attrsOf(firstList), attrsOf(firstItem), attrsOf(firstParagraph),
                paragraphCount, inlineComplex);
    }

    private static void rebuildTextBox(OdfFileDom dom, Element box, TextBoxTemplate template, String[] lines) {
        while (box.getFirstChild() != null) {
            box.removeChild(box.getFirstChild());
        }
        if (template.listMode()) {
            TextListElement list = dom.newOdfElement(TextListElement.class);
            copyAttributes(template.listAttrs(), list);
            for (String line : lines) {
                TextListItemElement item = dom.newOdfElement(TextListItemElement.class);
                copyAttributes(template.itemAttrs(), item);
                TextPElement paragraph = dom.newOdfElement(TextPElement.class);
                copyAttributes(template.paragraphAttrs(), paragraph);
                if (!line.isEmpty()) {
                    paragraph.appendChild(dom.createTextNode(line));
                }
                item.appendChild(paragraph);
                list.appendChild(item);
            }
            box.appendChild(list);
            return;
        }
        for (String line : lines) {
            TextPElement paragraph = dom.newOdfElement(TextPElement.class);
            copyAttributes(template.paragraphAttrs(), paragraph);
            if (!line.isEmpty()) {
                paragraph.appendChild(dom.createTextNode(line));
            }
            box.appendChild(paragraph);
        }
    }

    // ---------------------------------------------------------------- 快照与属性复制

    private record FrameState(Map<String, String> attrs, String text, List<String> tables, List<Integer> images) {
        static FrameState of(OdpModel.Frame frame) {
            return new FrameState(attrsOf(frame.element()), frame.text(), tableSignature(frame), imageIndexes(frame.images()));
        }
    }

    private record SlideState(String name, String notes, List<Integer> notesImages, List<FrameState> frames) {
    }

    private record DeckState(List<SlideState> slides, OdfContainer.MediaDigest media) {
        static DeckState of(OdpModel model, Path file) {
            List<SlideState> slides = new ArrayList<>();
            for (OdpModel.Slide slide : model.slides()) {
                List<FrameState> frames = new ArrayList<>();
                for (OdpModel.Frame frame : slide.frames()) {
                    frames.add(FrameState.of(frame));
                }
                slides.add(new SlideState(slide.name(), slide.notes(), imageIndexes(slide.notesImages()), frames));
            }
            return new DeckState(slides, OdfContainer.mediaDigest(file));
        }
    }

    private static List<String> tableSignature(OdpModel.Frame frame) {
        List<String> signature = new ArrayList<>();
        for (OdfTable.Grid grid : frame.tables()) {
            StringBuilder one = new StringBuilder();
            one.append(grid.rows()).append('x').append(grid.cols()).append(':');
            for (int r = 1; r <= grid.rows(); r++) {
                for (OdfTable.GridCell cell : grid.row(r)) {
                    if (!cell.covered() && cell.hasContent()) {
                        one.append(OdfDom.coord(r, cell.col())).append('=').append(cell.text()).append(';');
                    }
                }
            }
            signature.add(one.toString());
        }
        return signature;
    }

    private static List<Integer> imageIndexes(List<OdfImages.Ref> refs) {
        List<Integer> indexes = new ArrayList<>();
        for (OdfImages.Ref ref : refs) {
            indexes.add(ref.index());
        }
        return indexes;
    }

    private static Map<String, String> attrsOf(Element element) {
        Map<String, String> attrs = new LinkedHashMap<>();
        if (element == null) {
            return attrs;
        }
        NamedNodeMap attributes = element.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            attrs.put(attribute.getNodeName(), attribute.getNodeValue());
        }
        return attrs;
    }

    private static void copyAttributes(Map<String, String> attrs, Element target) {
        for (Map.Entry<String, String> entry : attrs.entrySet()) {
            String name = entry.getKey();
            int colon = name.indexOf(':');
            if (colon > 0) {
                String prefix = name.substring(0, colon);
                String namespace = switch (prefix) {
                    case "text" -> OdfDom.NS_TEXT;
                    case "style" -> OdfDom.NS_STYLE;
                    case "draw" -> OdfDom.NS_DRAW;
                    case "xml" -> "http://www.w3.org/XML/1998/namespace";
                    default -> null;
                };
                if (namespace != null) {
                    target.setAttributeNS(namespace, name, entry.getValue());
                    continue;
                }
            }
            target.setAttribute(name, entry.getValue());
        }
    }

    private static String geometryText(Map<String, String> attrs) {
        String x = attrs.get("svg:x");
        String y = attrs.get("svg:y");
        String width = attrs.get("svg:width");
        String height = attrs.get("svg:height");
        if (x == null && y == null && width == null && height == null) {
            return "无几何属性";
        }
        return "x=" + x + ", y=" + y + ", width=" + width + ", height=" + height;
    }
}
