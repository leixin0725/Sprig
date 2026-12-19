package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.doc.OdfTextDocument;
import org.odftoolkit.odfdom.dom.element.office.OfficeTextElement;
import org.odftoolkit.odfdom.dom.element.text.TextHElement;
import org.odftoolkit.odfdom.dom.element.text.TextLineBreakElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** ODT 新建：纯文本按行成段、可选标题生成 Heading 1，重开逐段核对；不创建表格/图片/复杂对象。 */
final class OdtCreator {

    private static final int MAX_PARAGRAPHS = 50_000;
    private static final int MAX_TEXT_CHARS = 2_000_000;

    private OdtCreator() {
    }

    // ---------------------------------------------------------------- create

    static DocumentMutationDraft create(Path source, Path tempOutput, DocumentMutationRequest request) {
        if (source != null) {
            throw new SprigException("create 操作不接受已有源文件；修改已有 ODT 请使用 replace_paragraph 或 set_table_cell");
        }
        String rawTitle = request.values().get("title");
        String title = rawTitle == null ? "" : TextSlicing.normalizeNewlines(rawTitle).strip();
        boolean titleHadNewline = title.contains("\n");
        if (titleHadNewline) {
            title = title.replace('\n', ' ').strip();
        }
        String body = request.newValue() == null ? "" : TextSlicing.normalizeNewlines(request.newValue());
        if (title.isEmpty() && body.isEmpty()) {
            throw new SprigException("新建 ODT 需要提供 newValue 正文或 values.title 标题，二者不能同时为空");
        }
        if (title.length() > 500) {
            throw new SprigException("标题过长（" + title.length() + " 字符），请控制在 500 字符以内");
        }
        List<String> lines = body.isEmpty() ? List.of() : List.of(body.split("\n", -1));
        int expectedParagraphs = lines.size() + (title.isEmpty() ? 0 : 1);
        if (expectedParagraphs > MAX_PARAGRAPHS) {
            throw new SprigException("newValue 行数过多（" + expectedParagraphs + " 段），超过 " + MAX_PARAGRAPHS + " 段上限");
        }
        if ((long) title.length() + body.length() > MAX_TEXT_CHARS) {
            throw new SprigException("新建 ODT 的文本超过 " + MAX_TEXT_CHARS + " 字符上限，请拆分内容");
        }
        OdfTextDocument document = null;
        try {
            document = OdfTextDocument.newTextDocument();
            OfficeTextElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            OdfStyles styles = new OdfStyles(document, root);
            for (Element child : OdfDom.childElements(root)) {
                if (!OdfDom.is(child, OdfDom.NS_TEXT, "sequence-decls", "tracked-changes")) {
                    root.removeChild(child);
                }
            }
            if (!title.isEmpty()) {
                TextHElement heading = dom.newOdfElement(TextHElement.class);
                heading.setTextOutlineLevelAttribute(1);
                if (styles.hasStyle("Heading_20_1")) {
                    heading.setTextStyleNameAttribute("Heading_20_1");
                }
                heading.appendChild(dom.createTextNode(title));
                root.appendChild(heading);
            }
            String paragraphStyle = styles.hasStyle("Standard") ? "Standard" : null;
            for (String line : lines) {
                TextPElement paragraph = dom.newOdfElement(TextPElement.class);
                if (paragraphStyle != null) {
                    paragraph.setTextStyleNameAttribute(paragraphStyle);
                }
                appendTextWithBreaks(dom, paragraph, line);
                root.appendChild(paragraph);
            }
            OdfContainer.save(document, tempOutput, OdfKind.ODT);
            document.close();
            document = null;
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException("新建 ODT 文档失败: " + OdfContainer.message(ex), ex);
        } finally {
            if (document != null) {
                try {
                    document.close();
                } catch (RuntimeException ignored) {
                    // 已失败路径，释放失败不覆盖原始异常。
                }
            }
        }
        verifyCreated(tempOutput, title, lines, expectedParagraphs);
        List<String> warnings = new ArrayList<>();
        if (titleHadNewline) {
            warnings.add("标题中的换行已替换为空格；标题保持单段");
        }
        List<String> invariants = new ArrayList<>();
        invariants.add("段落数为 " + expectedParagraphs + (title.isEmpty() ? "（全部为正文段落）" : "（标题 1 段 + 正文 " + lines.size() + " 段）"));
        invariants.add("各段落文本与输入逐行一致（重新打开核对）");
        if (!title.isEmpty()) {
            invariants.add("标题为大纲级别 1 的 text:h（paragraph:1 可定位），其余为 text:p 正文");
        }
        invariants.add("文档不包含表格、图片、宏或嵌入对象");
        String summary = "已新建 ODT 文档 " + request.effectiveTarget() + "："
                + (title.isEmpty() ? "" : "标题 1 段（Heading 1）+ ")
                + "正文 " + lines.size() + " 段（纯文本按行成段）";
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    private static void verifyCreated(Path tempOutput, String title, List<String> lines, int expectedParagraphs) {
        try (OdfContainer.Loaded loaded = OdfContainer.open(tempOutput, OdfKind.ODT)) {
            OdtModel model = OdtModel.build(loaded);
            if (model.paragraphs().size() != expectedParagraphs) {
                throw new SprigException("新建 ODT 校验失败：段落数期望 " + expectedParagraphs + "，实际 " + model.paragraphs().size());
            }
            int offset = 0;
            if (!title.isEmpty()) {
                OdtModel.Paragraph first = model.paragraphs().get(0);
                if (!first.heading() || first.headingLevel() != 1 || !title.equals(first.text())) {
                    throw new SprigException("新建 ODT 校验失败：标题段落与输入不一致");
                }
                offset = 1;
            }
            for (int i = 0; i < lines.size(); i++) {
                OdtModel.Paragraph paragraph = model.paragraphs().get(offset + i);
                if (paragraph.heading() || !lines.get(i).equals(paragraph.text())) {
                    throw new SprigException("新建 ODT 校验失败：第 " + (offset + i + 1) + " 段文本与输入不一致");
                }
            }
            if (!model.tables().isEmpty() || model.images().count() != 0) {
                throw new SprigException("新建 ODT 校验失败：文档包含预期外的表格或图片");
            }
        }
    }


    private static void appendTextWithBreaks(OdfFileDom dom, Element paragraph, String text) {
        String[] parts = text.split("\n", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                paragraph.appendChild(dom.newOdfElement(TextLineBreakElement.class));
            }
            if (!parts[i].isEmpty()) {
                paragraph.appendChild(dom.createTextNode(parts[i]));
            }
        }
    }

}
