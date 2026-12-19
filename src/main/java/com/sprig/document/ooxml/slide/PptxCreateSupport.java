package com.sprig.document.ooxml.slide;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.xslf.usermodel.SlideLayout;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFSlideLayout;
import org.apache.poi.xslf.usermodel.XSLFSlideMaster;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextShape;

import java.awt.geom.Rectangle2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * 新建简单 PPTX：JSON {@code {"slides":[{"title":"标题","bullets":["要点"],"notes":"备注"}]}}
 * 或按行的纯文本（每个非空行一张仅标题页）。有要点的页使用「标题和内容」版式，仅标题页使用「仅标题」版式，
 * 避免复制版式占位提示文本；写入后重开核对标题、要点/项目符号与备注。
 */
final class PptxCreateSupport {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_SLIDES = 100;
    private static final int MAX_TITLE_CHARS = 200;
    private static final int MAX_BULLET_CHARS = 500;
    private static final int MAX_BULLETS_PER_SLIDE = 20;
    private static final int MAX_NOTES_CHARS = 5000;
    private static final int MAX_TOTAL_CHARS = 100_000;
    private static final Set<String> SLIDE_FIELDS = Set.of("title", "bullets", "notes");

    private record SlideSpec(String title, List<String> bullets, String notes) {
    }

    private PptxCreateSupport() {
    }

    static DocumentMutationDraft create(Path tempOutput, DocumentFormat format, DocumentMutationRequest request) {
        List<SlideSpec> specs = parse(request.newValue());
        try (XMLSlideShow show = new XMLSlideShow()) {
            XSLFSlideLayout contentLayout = layout(show, SlideLayout.TITLE_AND_CONTENT);
            XSLFSlideLayout titleOnlyLayout = layout(show, SlideLayout.TITLE_ONLY);
            if (contentLayout == null && titleOnlyLayout == null) {
                throw new SprigException("当前 POI 默认模板缺少可用的标题版式，无法新建演示文稿");
            }
            for (int i = 0; i < specs.size(); i++) {
                appendSlide(show, specs.get(i), i + 1, contentLayout, titleOnlyLayout);
            }
            PptxTextEditSupport.writeShow(show, tempOutput);
        } catch (SprigException ex) {
            throw ex;
        } catch (java.io.IOException ex) {
            throw new SprigException("新建 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("新建 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        }
        return verifyCreated(tempOutput, specs);
    }

    private static void appendSlide(XMLSlideShow show, SlideSpec spec, int slideNo,
                                    XSLFSlideLayout contentLayout, XSLFSlideLayout titleOnlyLayout) {
        boolean withBullets = !spec.bullets().isEmpty();
        XSLFSlideLayout chosen = withBullets ? contentLayout
                : (titleOnlyLayout != null ? titleOnlyLayout : contentLayout);
        if (chosen == null) {
            throw new SprigException("第 " + slideNo + " 张幻灯片缺少可用版式（仅标题/标题和内容），无法新建");
        }
        XSLFSlide slide = show.createSlide(chosen);
        XSLFTextShape title = titlePlaceholder(slide);
        if (title == null) {
            title = slide.createTextBox();
            title.setAnchor(new Rectangle2D.Double(36, 20, 648, 80));
        }
        title.setText(spec.title());
        if (withBullets) {
            XSLFTextShape body = bodyPlaceholder(slide);
            if (body == null) {
                body = slide.createTextBox();
                body.setAnchor(new Rectangle2D.Double(36, 126, 648, 356));
            }
            fillBullets(body, spec.bullets());
        } else if (chosen == contentLayout) {
            XSLFTextShape body = bodyPlaceholder(slide);
            if (body != null) {
                slide.removeShape(body);
            }
        }
        if (!spec.notes().isBlank()) {
            XSLFNotes notes = show.getNotesSlide(slide);
            XSLFTextShape notesBody = PptxContentReader.notesBody(notes);
            if (notesBody == null) {
                throw new SprigException("第 " + slideNo + " 张幻灯片的备注版式缺少备注文本框，无法写入备注");
            }
            notesBody.setText(spec.notes());
        }
    }

    private static void fillBullets(XSLFTextShape body, List<String> bullets) {
        body.clearText();
        for (String bullet : bullets) {
            XSLFTextParagraph paragraph = body.addNewTextParagraph();
            paragraph.setBullet(true);
            paragraph.addNewTextRun().setText(bullet);
        }
    }

    private static DocumentMutationDraft verifyCreated(Path tempOutput, List<SlideSpec> specs) {
        PptxContainer.Validated validated = PptxContainer.validate(tempOutput);
        if (validated.activeContent()) {
            throw new SprigException("新建后核对失败：输出检测到宏或活动内容，已中止");
        }
        int bulletCount = 0;
        int notesCount = 0;
        try (XMLSlideShow saved = PptxContainer.open(tempOutput)) {
            List<XSLFSlide> slides = saved.getSlides();
            if (slides.size() != specs.size()) {
                throw new SprigException("新建后核对失败：幻灯片数 " + slides.size() + " 与请求 " + specs.size() + " 不一致");
            }
            for (int i = 0; i < specs.size(); i++) {
                SlideSpec spec = specs.get(i);
                verifySlide(slides.get(i), spec, i + 1);
                bulletCount += spec.bullets().size();
                if (!spec.notes().isBlank()) {
                    notesCount++;
                }
            }
        } catch (SprigException ex) {
            throw ex;
        } catch (java.io.IOException ex) {
            throw new SprigException("新建后关闭 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("新建后重开核对失败: " + PptxContainer.friendly(ex), ex);
        }
        String titles = titlesSummary(specs);
        String summary = "新建演示文稿：共 " + specs.size() + " 张幻灯片（" + titles + "）";
        List<String> invariants = List.of(
                "已重开核对：幻灯片数 " + specs.size() + " 一致",
                "已重开核对：全部标题文本一致（" + specs.size() + " 张）",
                "已重开核对：要点段落与项目符号 " + bulletCount + " 条一致",
                "已重开核对：备注文本一致（" + notesCount + " 张含备注）",
                "已重开核对：未残留版式占位提示文本",
                "已重开核对：输出无宏或活动内容");
        return new DocumentMutationDraft(summary, List.of(), invariants);
    }

    private static void verifySlide(XSLFSlide slide, SlideSpec spec, int slideNo) {
        XSLFTextShape title = titlePlaceholder(slide);
        if (title == null) {
            throw new SprigException("新建后核对失败：第 " + slideNo + " 张幻灯片缺少标题占位符");
        }
        if (!spec.title().equals(PptxContentReader.normalize(title.getText()))) {
            throw new SprigException("新建后核对失败：第 " + slideNo + " 张标题为『"
                    + PptxContentReader.normalize(title.getText()) + "』，与期望『" + spec.title() + "』不一致");
        }
        XSLFTextShape body = bodyPlaceholder(slide);
        if (spec.bullets().isEmpty()) {
            if (body != null && !PptxContentReader.normalize(body.getText()).isBlank()) {
                throw new SprigException("新建后核对失败：第 " + slideNo + " 张仅标题页出现了非空正文");
            }
        } else {
            if (body == null) {
                throw new SprigException("新建后核对失败：第 " + slideNo + " 张幻灯片缺少正文占位符");
            }
            List<XSLFTextParagraph> paragraphs = body.getTextParagraphs();
            if (paragraphs.size() != spec.bullets().size()) {
                throw new SprigException("新建后核对失败：第 " + slideNo + " 张要点段落数为 " + paragraphs.size()
                        + "，期望 " + spec.bullets().size());
            }
            for (int i = 0; i < paragraphs.size(); i++) {
                XSLFTextParagraph paragraph = paragraphs.get(i);
                String actual = PptxContentReader.normalize(paragraph.getText());
                if (!spec.bullets().get(i).equals(actual)) {
                    throw new SprigException("新建后核对失败：第 " + slideNo + " 张第 " + (i + 1)
                            + " 条要点为『" + actual + "』，与期望不一致");
                }
                if (!paragraph.isBullet()) {
                    throw new SprigException("新建后核对失败：第 " + slideNo + " 张第 " + (i + 1) + " 条要点未保留项目符号");
                }
            }
        }
        String actualNotes = "";
        XSLFNotes notes = slide.getNotes();
        if (notes != null) {
            XSLFTextShape notesBody = PptxContentReader.notesBody(notes);
            if (notesBody != null) {
                actualNotes = PptxContentReader.normalize(notesBody.getText());
            }
        }
        if (!spec.notes().equals(actualNotes)) {
            throw new SprigException("新建后核对失败：第 " + slideNo + " 张备注为『" + actualNotes + "』，与期望不一致");
        }
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text) {
                String value = PptxContentReader.normalize(text.getText());
                if (value.contains("Click to edit") || value.contains("Click to add")) {
                    throw new SprigException("新建后核对失败：第 " + slideNo + " 张残留版式占位提示文本");
                }
            }
        }
    }

    private static XSLFSlideLayout layout(XMLSlideShow show, SlideLayout type) {
        for (XSLFSlideMaster master : show.getSlideMasters()) {
            for (XSLFSlideLayout candidate : master.getSlideLayouts()) {
                if (candidate.getType() == type) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static XSLFTextShape titlePlaceholder(XSLFSlide slide) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && PptxContentReader.isTitle(text.getPlaceholder())) {
                return text;
            }
        }
        return null;
    }

    private static XSLFTextShape bodyPlaceholder(XSLFSlide slide) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && PptxContentReader.isBodyPlaceholder(text.getPlaceholder())) {
                return text;
            }
        }
        return null;
    }

    private static String titlesSummary(List<SlideSpec> specs) {
        StringBuilder builder = new StringBuilder();
        for (SlideSpec spec : specs) {
            if (builder.length() > 0) {
                builder.append("、");
            }
            builder.append(spec.title());
        }
        return TextSlicing.clip(builder.toString(), 80);
    }

    static List<SlideSpec> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new SprigException("新建演示文稿需要提供 newValue：JSON {\"slides\":[{\"title\":\"标题\",\"bullets\":[\"要点\"],\"notes\":\"备注\"}]}"
                    + "，或每行一张标题页的纯文本");
        }
        String text = raw.trim();
        if (text.startsWith("{") || text.startsWith("[")) {
            return parseJson(text);
        }
        return parseLines(text);
    }

    private static List<SlideSpec> parseJson(String text) {
        JsonNode root;
        try {
            root = JSON.readTree(text);
        } catch (JsonProcessingException ex) {
            throw new SprigException("newValue 不是有效的 JSON: " + firstLine(ex.getOriginalMessage()), ex);
        }
        if (root == null || !root.isObject()) {
            throw new SprigException("newValue 的 JSON 必须是对象 {\"slides\":[...]}；如需纯文本请每行写一个标题");
        }
        Iterator<String> rootFields = root.fieldNames();
        while (rootFields.hasNext()) {
            String field = rootFields.next();
            if (!"slides".equals(field)) {
                throw new SprigException("newValue 包含不支持的字段: " + field + "（仅支持 slides）");
            }
        }
        JsonNode slides = root.get("slides");
        if (slides == null || !slides.isArray()) {
            throw new SprigException("newValue 缺少 slides 数组（格式：{\"slides\":[{\"title\":\"标题\",\"bullets\":[\"要点\"],\"notes\":\"备注\"}]}）");
        }
        if (slides.size() < 1 || slides.size() > MAX_SLIDES) {
            throw new SprigException("slides 数量必须在 1-" + MAX_SLIDES + " 之间，当前为 " + slides.size());
        }
        List<SlideSpec> specs = new ArrayList<>();
        int totalChars = 0;
        for (int i = 0; i < slides.size(); i++) {
            int slideNo = i + 1;
            JsonNode item = slides.get(i);
            if (item == null || !item.isObject()) {
                throw new SprigException("第 " + slideNo + " 张幻灯片必须是 JSON 对象");
            }
            Iterator<String> fields = item.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (!SLIDE_FIELDS.contains(field)) {
                    throw new SprigException("第 " + slideNo + " 张幻灯片包含不支持的字段: " + field + "（仅支持 title/bullets/notes）");
                }
            }
            String title = titleOf(item, slideNo);
            List<String> bullets = bulletsOf(item, slideNo);
            String notes = notesOf(item, slideNo);
            totalChars += title.length() + notes.length();
            for (String bullet : bullets) {
                totalChars += bullet.length();
            }
            if (totalChars > MAX_TOTAL_CHARS) {
                throw new SprigException("新建内容总字数超过上限 " + MAX_TOTAL_CHARS + " 字符");
            }
            specs.add(new SlideSpec(title, bullets, notes));
        }
        return specs;
    }

    private static String titleOf(JsonNode item, int slideNo) {
        JsonNode node = item.get("title");
        if (node == null || node.isNull() || !node.isTextual()) {
            throw new SprigException("第 " + slideNo + " 张幻灯片缺少文本 title");
        }
        String title = node.asText().strip();
        if (title.isEmpty()) {
            throw new SprigException("第 " + slideNo + " 张幻灯片的 title 不能为空");
        }
        if (title.length() > MAX_TITLE_CHARS) {
            throw new SprigException("第 " + slideNo + " 张幻灯片的 title 过长（" + title.length() + " 字符，上限 " + MAX_TITLE_CHARS + "）");
        }
        return title;
    }

    private static List<String> bulletsOf(JsonNode item, int slideNo) {
        JsonNode node = item.get("bullets");
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new SprigException("第 " + slideNo + " 张幻灯片的 bullets 必须是字符串数组");
        }
        if (node.size() > MAX_BULLETS_PER_SLIDE) {
            throw new SprigException("第 " + slideNo + " 张幻灯片要点过多（" + node.size() + " 条，上限 " + MAX_BULLETS_PER_SLIDE + " 条）");
        }
        List<String> bullets = new ArrayList<>();
        for (int i = 0; i < node.size(); i++) {
            JsonNode bullet = node.get(i);
            if (bullet == null || bullet.isNull() || !bullet.isTextual()) {
                throw new SprigException("第 " + slideNo + " 张幻灯片第 " + (i + 1) + " 条要点必须是文本");
            }
            String value = bullet.asText().strip();
            if (value.isEmpty()) {
                throw new SprigException("第 " + slideNo + " 张幻灯片第 " + (i + 1) + " 条要点不能为空");
            }
            if (value.length() > MAX_BULLET_CHARS) {
                throw new SprigException("第 " + slideNo + " 张幻灯片第 " + (i + 1) + " 条要点过长（" + value.length()
                        + " 字符，上限 " + MAX_BULLET_CHARS + "）");
            }
            bullets.add(value);
        }
        return List.copyOf(bullets);
    }

    private static String notesOf(JsonNode item, int slideNo) {
        JsonNode node = item.get("notes");
        if (node == null || node.isNull()) {
            return "";
        }
        if (!node.isTextual()) {
            throw new SprigException("第 " + slideNo + " 张幻灯片的 notes 必须是文本");
        }
        String notes = TextSlicing.normalizeNewlines(node.asText()).strip();
        if (notes.length() > MAX_NOTES_CHARS) {
            throw new SprigException("第 " + slideNo + " 张幻灯片的 notes 过长（" + notes.length() + " 字符，上限 " + MAX_NOTES_CHARS + "）");
        }
        return notes;
    }

    private static List<SlideSpec> parseLines(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : TextSlicing.normalizeNewlines(text).split("\n", -1)) {
            String value = line.strip();
            if (!value.isEmpty()) {
                lines.add(value);
            }
        }
        if (lines.isEmpty()) {
            throw new SprigException("newValue 为空白：无法新建演示文稿；请提供 JSON 或每行一个标题的纯文本");
        }
        if (lines.size() > MAX_SLIDES) {
            throw new SprigException("纯文本行数过多（" + lines.size() + " 行，最多 " + MAX_SLIDES + " 张幻灯片）");
        }
        List<SlideSpec> specs = new ArrayList<>();
        int totalChars = 0;
        for (int i = 0; i < lines.size(); i++) {
            String title = lines.get(i);
            if (title.length() > MAX_TITLE_CHARS) {
                throw new SprigException("第 " + (i + 1) + " 行标题过长（" + title.length() + " 字符，上限 " + MAX_TITLE_CHARS + "）");
            }
            totalChars += title.length();
            if (totalChars > MAX_TOTAL_CHARS) {
                throw new SprigException("新建内容总字数超过上限 " + MAX_TOTAL_CHARS + " 字符");
            }
            specs.add(new SlideSpec(title, List.of(), ""));
        }
        return specs;
    }

    private static String firstLine(String message) {
        if (message == null || message.isBlank()) {
            return "无法解析";
        }
        int newline = message.indexOf('\n');
        return newline >= 0 ? message.substring(0, newline) : message;
    }
}
