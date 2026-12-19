package com.sprig.document.odf;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.doc.OdfPresentationDocument;
import org.odftoolkit.odfdom.dom.element.draw.DrawFrameElement;
import org.odftoolkit.odfdom.dom.element.draw.DrawPageElement;
import org.odftoolkit.odfdom.dom.element.draw.DrawTextBoxElement;
import org.odftoolkit.odfdom.dom.element.office.OfficePresentationElement;
import org.odftoolkit.odfdom.dom.element.presentation.PresentationNotesElement;
import org.odftoolkit.odfdom.dom.element.text.TextListItemElement;
import org.odftoolkit.odfdom.dom.element.text.TextListElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** ODP 新建：解析 JSON slides 并生成 draw:page + 标题/正文/备注文本框，重开核对页数、文字与结构。 */
final class OdpCreator {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_SLIDES = 100;
    private static final int MAX_BULLETS = 100;
    private static final int MAX_TITLE_CHARS = 1000;
    private static final int MAX_BULLET_CHARS = 2000;
    private static final int MAX_NOTES_CHARS = 10_000;
    private static final int MAX_TOTAL_CHARS = 2_000_000;

    private OdpCreator() {
    }

    private record SlideInput(String title, List<String> bullets, String notes) {
    }

    static DocumentMutationDraft create(Path source, Path tempOutput, DocumentMutationRequest request) {
        if (source != null) {
            throw new SprigException("create 操作不接受已有源文件；修改已有 ODP 请使用 set_frame_text");
        }
        String raw = request.newValue();
        if (raw == null || raw.isBlank()) {
            throw new SprigException("新建 ODP 需要提供 newValue JSON：{\"slides\":[{\"title\":\"标题\",\"bullets\":[\"要点1\"],\"notes\":\"备注\"}]}");
        }
        if (raw.length() > MAX_TOTAL_CHARS) {
            throw new SprigException("newValue 超过 " + MAX_TOTAL_CHARS + " 字符上限，请拆分为多个演示文稿");
        }
        List<SlideInput> inputs = parseSlides(raw);
        buildDeck(inputs, tempOutput);
        verifyCreated(inputs, tempOutput);
        int titleCount = 0;
        int bodyCount = 0;
        int notesCount = 0;
        int bulletTotal = 0;
        List<String> warnings = new ArrayList<>();
        for (int i = 0; i < inputs.size(); i++) {
            SlideInput input = inputs.get(i);
            if (!input.title().isEmpty()) {
                titleCount++;
            }
            if (!input.bullets().isEmpty()) {
                bodyCount++;
                bulletTotal += input.bullets().size();
                if (input.bullets().size() > 8) {
                    warnings.add("第 " + (i + 1) + " 页有 " + input.bullets().size() + " 条要点，可能超出版面，请在演示软件中检查排版");
                }
            }
            if (!input.notes().isEmpty()) {
                notesCount++;
            }
            if (input.title().isEmpty() && input.bullets().isEmpty()) {
                warnings.add("第 " + (i + 1) + " 页没有标题也还没有要点" + (input.notes().isEmpty() ? "（空白页）" : "（仅含备注）"));
            }
        }
        List<String> invariants = new ArrayList<>();
        invariants.add("幻灯片数为 " + inputs.size() + "（draw:page 顺序为 page1..page" + inputs.size() + "）");
        invariants.add("各页标题/要点/备注与输入一致（重新打开核对）：标题框 " + titleCount + " 个、正文框 " + bodyCount
                + " 个、备注 " + notesCount + " 个、要点 " + bulletTotal + " 条");
        invariants.add("每页为 draw:page + 简单文本框（标题 presentation:class=title、正文 text:list 要点、备注 presentation:notes）");
        invariants.add("文档不包含表格、图片、动画、宏或嵌入对象，媒体条目 0 个");
        String summary = "已新建 ODP 演示文稿 " + request.effectiveTarget() + "：" + inputs.size() + " 页（标题框 "
                + titleCount + " 个、正文框 " + bodyCount + " 个、要点 " + bulletTotal + " 条、备注 " + notesCount + " 个）";
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    private static List<SlideInput> parseSlides(String raw) {
        JsonNode root;
        try {
            root = MAPPER.readTree(raw);
        } catch (Exception ex) {
            throw new SprigException("newValue 不是合法 JSON（请检查引号、逗号与括号）: " + OdfContainer.message(ex), ex);
        }
        if (root == null || !root.isObject()) {
            throw new SprigException("JSON 顶层必须是对象：{\"slides\":[{\"title\":\"标题\",\"bullets\":[\"要点1\"],\"notes\":\"备注\"}]}");
        }
        root.fieldNames().forEachRemaining(field -> {
            if (!"slides".equals(field)) {
                throw new SprigException("JSON 顶层仅支持 slides 字段，发现未知字段: " + field);
            }
        });
        JsonNode slides = root.get("slides");
        if (slides == null || !slides.isArray() || slides.isEmpty()) {
            throw new SprigException("JSON 必须包含非空 slides 数组：{\"slides\":[{\"title\":\"标题\",\"bullets\":[\"要点1\"],\"notes\":\"备注\"}]}");
        }
        if (slides.size() > MAX_SLIDES) {
            throw new SprigException("幻灯片数量 " + slides.size() + " 超过 " + MAX_SLIDES + " 页上限");
        }
        List<SlideInput> inputs = new ArrayList<>();
        for (int i = 0; i < slides.size(); i++) {
            JsonNode slide = slides.get(i);
            final int slideIndex = i;
            if (!slide.isObject()) {
                throw new SprigException("slides[" + i + "] 必须是对象（可含 title、bullets、notes）");
            }
            slide.fieldNames().forEachRemaining(field -> {
                if (!"title".equals(field) && !"bullets".equals(field) && !"notes".equals(field)) {
                    throw new SprigException("slides[" + slideIndex + "] 仅支持 title、bullets、notes 字段，发现未知字段: " + field);
                }
            });
            String title = parseTitle(slide.get("title"), i);
            List<String> bullets = parseBullets(slide.get("bullets"), i);
            String notes = parseNotes(slide.get("notes"), i);
            inputs.add(new SlideInput(title, bullets, notes));
        }
        return inputs;
    }

    private static String parseTitle(JsonNode node, int index) {
        if (node == null || node.isNull()) {
            return "";
        }
        if (!node.isTextual()) {
            throw new SprigException("slides[" + index + "].title 必须是字符串");
        }
        String title = TextSlicing.normalizeNewlines(node.textValue());
        if (title.isBlank()) {
            return "";
        }
        if (title.contains("\n")) {
            throw new SprigException("slides[" + index + "].title 不能包含换行；请把多行内容放入 bullets 或拆成多页");
        }
        if (title.length() > MAX_TITLE_CHARS) {
            throw new SprigException("slides[" + index + "].title 超过 " + MAX_TITLE_CHARS + " 字符上限");
        }
        return title;
    }

    private static List<String> parseBullets(JsonNode node, int index) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new SprigException("slides[" + index + "].bullets 必须是字符串数组");
        }
        if (node.size() > MAX_BULLETS) {
            throw new SprigException("slides[" + index + "].bullets 有 " + node.size() + " 条，超过 " + MAX_BULLETS + " 条上限");
        }
        List<String> bullets = new ArrayList<>();
        for (int b = 0; b < node.size(); b++) {
            JsonNode bullet = node.get(b);
            if (!bullet.isTextual()) {
                throw new SprigException("slides[" + index + "].bullets[" + b + "] 必须是字符串");
            }
            String text = TextSlicing.normalizeNewlines(bullet.textValue());
            if (text.isBlank()) {
                throw new SprigException("slides[" + index + "].bullets[" + b + "] 不能为空；不需要要点请省略该条或传空数组");
            }
            if (text.contains("\n")) {
                throw new SprigException("slides[" + index + "].bullets[" + b + "] 不能包含换行；多行内容请拆成多个要点");
            }
            if (text.length() > MAX_BULLET_CHARS) {
                throw new SprigException("slides[" + index + "].bullets[" + b + "] 超过 " + MAX_BULLET_CHARS + " 字符上限");
            }
            bullets.add(text);
        }
        return bullets;
    }

    private static String parseNotes(JsonNode node, int index) {
        if (node == null || node.isNull()) {
            return "";
        }
        if (!node.isTextual()) {
            throw new SprigException("slides[" + index + "].notes 必须是字符串");
        }
        String notes = TextSlicing.normalizeNewlines(node.textValue());
        if (notes.isBlank()) {
            return "";
        }
        if (notes.length() > MAX_NOTES_CHARS) {
            throw new SprigException("slides[" + index + "].notes 超过 " + MAX_NOTES_CHARS + " 字符上限");
        }
        return notes;
    }

    private static void buildDeck(List<SlideInput> inputs, Path tempOutput) {
        OdfPresentationDocument document = null;
        try {
            document = OdfPresentationDocument.newPresentationDocument();
            OfficePresentationElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            OdfStyles styles = new OdfStyles(document, root);
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_DRAW, "page")) {
                    root.removeChild(child);
                }
            }
            Element settings = OdfDom.firstChild(root, OdfDom.NS_PRESENTATION, "settings");
            String listStyle = styles.hasListStyle("L1") ? "L1" : null;
            for (int i = 0; i < inputs.size(); i++) {
                SlideInput input = inputs.get(i);
                DrawPageElement page = dom.newOdfElement(DrawPageElement.class);
                page.setDrawNameAttribute("page" + (i + 1));
                if (styles.hasMasterPage("Default")) {
                    page.setDrawMasterPageNameAttribute("Default");
                }
                if (styles.hasStyle("dp1")) {
                    page.setDrawStyleNameAttribute("dp1");
                }
                if (!input.title().isEmpty()) {
                    page.appendChild(textBoxFrame(dom, "Title" + (i + 1), "title", "1.5cm", "1.2cm", "25cm", "3cm",
                            List.of(input.title())));
                }
                if (!input.bullets().isEmpty()) {
                    page.appendChild(bulletFrame(dom, i + 1, input.bullets(), listStyle));
                }
                if (!input.notes().isEmpty()) {
                    PresentationNotesElement notes = dom.newOdfElement(PresentationNotesElement.class);
                    notes.appendChild(textBoxFrame(dom, "Notes" + (i + 1), "notes", "1.5cm", "14.2cm", "25cm", "4.5cm",
                            List.of(input.notes().split("\n", -1))));
                    page.appendChild(notes);
                }
                if (settings != null) {
                    root.insertBefore(page, settings);
                } else {
                    root.appendChild(page);
                }
            }
            OdfContainer.save(document, tempOutput, OdfKind.ODP);
            document.close();
            document = null;
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException("新建 ODP 文档失败: " + OdfContainer.message(ex), ex);
        } finally {
            if (document != null) {
                try {
                    document.close();
                } catch (RuntimeException ignored) {
                    // 已失败路径，释放失败不覆盖原始异常。
                }
            }
        }
    }

    private static DrawFrameElement baseFrame(OdfFileDom dom, String name, String presentationClass,
                                              String x, String y, String width, String height) {
        DrawFrameElement frame = dom.newOdfElement(DrawFrameElement.class);
        frame.setDrawNameAttribute(name);
        frame.setPresentationClassAttribute(presentationClass);
        frame.setDrawLayerAttribute("layout");
        frame.setSvgXAttribute(x);
        frame.setSvgYAttribute(y);
        frame.setSvgWidthAttribute(width);
        frame.setSvgHeightAttribute(height);
        return frame;
    }

    private static DrawFrameElement textBoxFrame(OdfFileDom dom, String name, String presentationClass,
                                                 String x, String y, String width, String height, List<String> paragraphs) {
        DrawFrameElement frame = baseFrame(dom, name, presentationClass, x, y, width, height);
        DrawTextBoxElement box = dom.newOdfElement(DrawTextBoxElement.class);
        for (String line : paragraphs) {
            TextPElement paragraph = dom.newOdfElement(TextPElement.class);
            if (!line.isEmpty()) {
                paragraph.appendChild(dom.createTextNode(line));
            }
            box.appendChild(paragraph);
        }
        frame.appendChild(box);
        return frame;
    }

    private static DrawFrameElement bulletFrame(OdfFileDom dom, int pageNumber, List<String> bullets, String listStyle) {
        DrawFrameElement frame = baseFrame(dom, "Body" + pageNumber, "body", "1.5cm", "4.8cm", "25cm", "13.5cm");
        DrawTextBoxElement box = dom.newOdfElement(DrawTextBoxElement.class);
        TextListElement list = dom.newOdfElement(TextListElement.class);
        if (listStyle != null) {
            OdfDom.setAttr(list, OdfDom.NS_TEXT, "text", "style-name", listStyle);
        }
        for (String bullet : bullets) {
            TextListItemElement item = dom.newOdfElement(TextListItemElement.class);
            TextPElement paragraph = dom.newOdfElement(TextPElement.class);
            paragraph.appendChild(dom.createTextNode(bullet));
            item.appendChild(paragraph);
            list.appendChild(item);
        }
        box.appendChild(list);
        frame.appendChild(box);
        return frame;
    }

    private static void verifyCreated(List<SlideInput> inputs, Path tempOutput) {
        try (OdfContainer.Loaded loaded = OdfContainer.open(tempOutput, OdfKind.ODP)) {
            OdpModel model = OdpModel.build(loaded);
            if (model.slideCount() != inputs.size()) {
                throw new SprigException("新建 ODP 校验失败：幻灯片数期望 " + inputs.size() + "，实际 " + model.slideCount());
            }
            for (int i = 0; i < inputs.size(); i++) {
                SlideInput input = inputs.get(i);
                OdpModel.Slide slide = model.slide(i + 1);
                if (!input.title().isEmpty()) {
                    OdpModel.Frame titleFrame = slide.titleFrame();
                    if (titleFrame == null || !input.title().equals(titleFrame.text())) {
                        throw new SprigException("新建 ODP 校验失败：第 " + (i + 1) + " 页标题与输入不一致");
                    }
                }
                if (!input.bullets().isEmpty()) {
                    OdpModel.Frame bodyFrame = slide.bodyFrame();
                    if (bodyFrame == null || !String.join("\n", input.bullets()).equals(bodyFrame.text())) {
                        throw new SprigException("新建 ODP 校验失败：第 " + (i + 1) + " 页要点与输入不一致");
                    }
                }
                if (!input.notes().equals(slide.notes())) {
                    throw new SprigException("新建 ODP 校验失败：第 " + (i + 1) + " 页备注与输入不一致（期望「"
                            + TextSlicing.singleLine(input.notes(), 30) + "」，实际「"
                            + TextSlicing.singleLine(slide.notes(), 30) + "」）");
                }
                int expectedFrames = (input.title().isEmpty() ? 0 : 1) + (input.bullets().isEmpty() ? 0 : 1);
                if (slide.frames().size() != expectedFrames) {
                    throw new SprigException("新建 ODP 校验失败：第 " + (i + 1) + " 页形状数期望 " + expectedFrames
                            + "，实际 " + slide.frames().size());
                }
                for (OdpModel.Frame frame : slide.frames()) {
                    if (!frame.tables().isEmpty() || !frame.images().isEmpty()) {
                        throw new SprigException("新建 ODP 校验失败：第 " + (i + 1) + " 页出现预期外的表格或图片");
                    }
                }
            }
            if (model.images().count() != 0 || OdfContainer.mediaDigest(tempOutput).count() != 0) {
                throw new SprigException("新建 ODP 校验失败：文档包含预期外的媒体条目");
            }
        }
    }

}
