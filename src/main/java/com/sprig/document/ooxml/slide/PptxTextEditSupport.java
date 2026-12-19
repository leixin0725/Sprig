package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFGraphicFrame;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFObjectShape;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextCharacterProperties;
import org.openxmlformats.schemas.drawingml.x2006.main.CTTextParagraphProperties;

import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PPTX 按形状/标题/正文/备注改文字的事务实现。
 * 先核对旧值，再尽量保留几何、段落与首片段样式；复杂多段/多 run 重写时在 warnings 说明样式可能简化，
 * 并在写入后重新打开核对目标文本、其余形状文本与几何、幻灯片数、媒体/关系/图表摘要与无活动内容。
 */
final class PptxTextEditSupport {

    private static final int MAX_NEW_TEXT_CHARS = 10_000;

    private record Resolved(int shapeIndex, XSLFTextShape textShape, String oldText, boolean notesTarget) {
    }

    private PptxTextEditSupport() {
    }

    static DocumentMutationDraft edit(Path source, Path tempOutput, DocumentFormat format, DocumentMutationRequest request) {
        if (source == null) {
            throw new SprigException("修改已有演示文稿必须提供 source");
        }
        if (request.location().isBlank()) {
            throw new SprigException("修改文字必须提供 location（slide:N!shape:M、slide:N!title、slide:N!body 或 slide:N!notes）");
        }
        if (request.expectedOldValue() == null) {
            throw new SprigException("修改文字必须提供 expectedOldValue，用于核对当前文本；不一致会拒绝写入");
        }
        if (request.newValue() == null) {
            throw new SprigException("修改文字必须提供 newValue");
        }
        if (request.newValue().length() > MAX_NEW_TEXT_CHARS) {
            throw new SprigException("newValue 过长（" + request.newValue().length() + " 字符，单次修改上限 "
                    + MAX_NEW_TEXT_CHARS + " 字符）");
        }
        PptxContainer.Validated validated = PptxContainer.validate(source);
        if (validated.activeContent()) {
            throw new SprigException("源演示文稿包含宏、ActiveX 或嵌入活动内容，已禁止写入；请先在 PowerPoint 中移除后重试");
        }
        try (XMLSlideShow show = PptxContainer.openValidated(source, validated)) {
            List<PptxSlideContent.Slide> slides = PptxContentReader.read(show);
            if (slides.isEmpty()) {
                throw new SprigException("演示文稿不包含幻灯片，无法修改");
            }
            SlideLocation.Target target = SlideLocation.target(request.location(), slides.size());
            XSLFSlide slide = show.getSlides().get(target.slide() - 1);
            Resolved resolved = resolve(slide, target, slides.size());
            String oldNormalized = PptxContentReader.normalize(resolved.oldText());
            String expectedOld = TextSlicing.normalizeNewlines(request.expectedOldValue());
            if (!oldNormalized.equals(expectedOld)) {
                throw new SprigException("第 " + target.slide() + " 张"
                        + (resolved.notesTarget() ? "备注" : "形状 " + resolved.shapeIndex())
                        + " 当前文本与 expectedOldValue 不一致，已拒绝修改；当前文本为『"
                        + abbreviate(oldNormalized) + "』");
            }
            String newNormalized = TextSlicing.normalizeNewlines(request.newValue());
            String place = "第 " + target.slide() + " 张 · "
                    + (resolved.notesTarget() ? "备注" : "形状 " + resolved.shapeIndex());
            List<String> warnings = new ArrayList<>();
            List<PptxFingerprint.SlideSnap> beforeFingerprint = PptxFingerprint.of(show);
            PptxPackageDigest.Snapshot beforePackage = PptxPackageDigest.of(source);
            try {
                replaceText(resolved.textShape(), newNormalized, place, warnings);
            } catch (SprigException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw new SprigException(place + " 改写失败（可能含复杂字段或换行结构），已拒绝写入: "
                        + PptxContainer.friendly(ex), ex);
            }
            if (!resolved.notesTarget()) {
                warnOverflow(resolved.textShape(), newNormalized, place, warnings);
            }
            writeShow(show, tempOutput);
            PptxFingerprint.Checked checked;
            PptxContainer.Validated outputValidated = PptxContainer.validate(tempOutput);
            if (outputValidated.activeContent()) {
                throw new SprigException("写入后核对失败：输出检测到宏或活动内容，已中止");
            }
            try (XMLSlideShow saved = PptxContainer.openValidated(tempOutput, outputValidated)) {
                checked = PptxFingerprint.verify(beforeFingerprint, PptxFingerprint.of(saved),
                        target.slide(), resolved.shapeIndex(), resolved.notesTarget(), newNormalized);
            }
            PptxPackageDigest.Snapshot afterPackage = PptxPackageDigest.of(tempOutput);
            PptxPackageDigest.verifyUnchanged(beforePackage, afterPackage);

            String summary = summary(target, resolved, oldNormalized, newNormalized);
            List<String> invariants = List.of(
                    "已重开核对：幻灯片数 " + checked.slides() + " 未变",
                    "已重开核对：目标文本为「" + abbreviate(newNormalized) + "」",
                    "已重开核对：其余形状文本与全部形状几何未变（共 " + checked.shapes() + " 个顶层形状）",
                    "已重开核对：媒体 " + beforePackage.media().size() + " 项、关系 "
                            + beforePackage.relations().size() + " 项、图表 " + beforePackage.charts().size()
                            + " 项的内容摘要与 ZIP 条目集合未变",
                    "已重开核对：输出无宏或活动内容");
            return new DocumentMutationDraft(summary, List.copyOf(warnings), invariants);
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new SprigException("写入或重开核对 PPTX 失败: " + PptxContainer.friendly(ex), ex);
        } catch (RuntimeException ex) {
            throw new SprigException("修改 PPTX 文字失败: " + PptxContainer.friendly(ex), ex);
        }
    }

    private static Resolved resolve(XSLFSlide slide, SlideLocation.Target target, int slideCount) {
        int slideNo = target.slide();
        List<XSLFShape> shapes = slide.getShapes();
        if (target.kind() == SlideLocation.TargetKind.SHAPE) {
            int shapeNo = target.shapeNumber();
            if (shapeNo < 1 || shapeNo > shapes.size()) {
                throw new SprigException("第 " + slideNo + " 张幻灯片没有形状 " + shapeNo + "（共 " + shapes.size() + " 个顶层形状）");
            }
            XSLFShape shape = shapes.get(shapeNo - 1);
            if (!(shape instanceof XSLFTextShape text)) {
                throw new SprigException(rejectMessage(shape, slideNo, shapeNo));
            }
            return new Resolved(shapeNo, text, text.getText(), false);
        }
        if (target.kind() == SlideLocation.TargetKind.NOTES) {
            XSLFNotes notes;
            try {
                notes = slide.getNotes();
            } catch (RuntimeException ex) {
                throw new SprigException("第 " + slideNo + " 张幻灯片备注读取失败: " + PptxContainer.friendly(ex), ex);
            }
            if (notes == null) {
                throw new SprigException("第 " + slideNo + " 张幻灯片没有备注文本框，无法修改备注；请先在 PowerPoint 中添加备注或在新建时写入备注");
            }
            XSLFTextShape body = PptxContentReader.notesBody(notes);
            if (body == null) {
                throw new SprigException("第 " + slideNo + " 张幻灯片没有可编辑的备注文本框");
            }
            return new Resolved(0, body, body.getText(), true);
        }
        int index = 0;
        for (XSLFShape shape : shapes) {
            index++;
            if (!(shape instanceof XSLFTextShape text)) {
                continue;
            }
            Placeholder placeholder = text.getPlaceholder();
            if (target.kind() == SlideLocation.TargetKind.TITLE && PptxContentReader.isTitle(placeholder)) {
                return new Resolved(index, text, text.getText(), false);
            }
            if (target.kind() == SlideLocation.TargetKind.BODY && PptxContentReader.isBodyPlaceholder(placeholder)) {
                return new Resolved(index, text, text.getText(), false);
            }
        }
        if (target.kind() == SlideLocation.TargetKind.TITLE) {
            throw new SprigException("第 " + slideNo + " 张幻灯片没有标题占位符（title），无法修改标题；请改用 slide:N!shape:M 指定具体文本框");
        }
        throw new SprigException("第 " + slideNo + " 张幻灯片没有正文占位符（body），无法修改正文；请改用 slide:N!shape:M 指定具体文本框");
    }

    private static String rejectMessage(XSLFShape shape, int slideNo, int shapeNo) {
        String prefix = "第 " + slideNo + " 张 · 形状 " + shapeNo + " 是";
        if (shape instanceof XSLFTable) {
            return prefix + "表格，set_shape_text 不支持修改表格单元格文字（未改动任何内容）";
        }
        if (shape instanceof XSLFGroupShape) {
            return prefix + "组合形状，组合内文本暂不支持修改（未改动任何内容）；请先取消组合或在 PowerPoint 中编辑";
        }
        if (shape instanceof XSLFObjectShape) {
            return prefix + "嵌入 OLE 对象，不支持修改文字（未改动任何内容）";
        }
        if (shape instanceof XSLFGraphicFrame frame) {
            if (frame.hasChart()) {
                return prefix + "图表，不支持修改图表文字（未改动任何内容）";
            }
            if (frame.hasDiagram()) {
                return prefix + "SmartArt 图示，不支持修改 SmartArt 文字（未改动任何内容）";
            }
            return prefix + "图形框，不支持修改文字（未改动任何内容）";
        }
        if (shape instanceof XSLFPictureShape) {
            return prefix + "图片，不支持修改文字（未改动任何内容）";
        }
        String type = "非文本形状";
        try {
            if (shape instanceof org.apache.poi.xslf.usermodel.XSLFSimpleShape simple && simple.getShapeType() != null) {
                type = "非文本形状（" + simple.getShapeType().name() + "）";
            }
        } catch (RuntimeException ignored) {
            // 类型读取失败时仍按非文本形状拒绝。
        }
        return prefix + type + "，仅支持普通文本框、标题/正文占位符和备注（未改动任何内容）";
    }

    private static void replaceText(XSLFTextShape shape, String newText, String place, List<String> warnings) {
        List<XSLFTextParagraph> paragraphs = new ArrayList<>(shape.getTextParagraphs());
        int runCount = 0;
        for (XSLFTextParagraph paragraph : paragraphs) {
            runCount += paragraph.getTextRuns().size();
        }
        boolean complex = paragraphs.size() > 1 || runCount > 1;
        String[] lines = newText.split("\n", -1);
        if (paragraphs.isEmpty()) {
            if (!newText.isEmpty()) {
                for (String line : lines) {
                    XSLFTextParagraph paragraph = shape.addNewTextParagraph();
                    paragraph.addNewTextRun().setText(line);
                }
                warnings.add(place + " 原无可继承的段落/字符样式，新文本使用版式默认样式");
            }
            return;
        }
        if (complex) {
            warnings.add(place + " 原含 " + paragraphs.size() + " 个段落、" + runCount
                    + " 个文字片段，已保留各段首个文字片段的样式并重写文本，其余字符样式可能简化");
        } else if (lines.length > 1) {
            warnings.add(place + " 新文本含 " + lines.length
                    + " 行，已拆分为多个段落并沿用原段落/字符样式，样式可能简化");
        }
        // 新段落只能在改写前从最后一段捕获段落属性与首个保留 run 的字符属性；不能直接复制整段 XML，
        // 否则 POI 的 XSLFTextParagraph 包装仍持有旧段落引用，会误把模板文本一并保留（实测 5.5.1）。
        XSLFTextParagraph template = paragraphs.get(paragraphs.size() - 1);
        CTTextParagraphProperties templateParagraphProperties = template.getXmlObject().isSetPPr()
                ? (CTTextParagraphProperties) template.getXmlObject().getPPr().copy() : null;
        CTTextCharacterProperties templateRunProperties = null;
        XSLFTextRun templateRun = keepRun(new ArrayList<>(template.getTextRuns()));
        if (templateRun != null && templateRun.getRPr(false) != null) {
            templateRunProperties = (CTTextCharacterProperties) templateRun.getRPr(false).copy();
        }
        int existing = paragraphs.size();
        for (int i = 0; i < lines.length; i++) {
            if (i < existing) {
                setParagraphText(paragraphs.get(i), lines[i]);
            } else {
                appendStyledParagraph(shape, templateParagraphProperties, templateRunProperties, lines[i]);
            }
        }
        for (int i = lines.length; i < existing; i++) {
            shape.removeTextParagraph(paragraphs.get(i));
        }
        if (!newText.equals(PptxContentReader.normalize(shape.getText()))) {
            throw new SprigException(place + " 重写后的文本与期望不一致，已拒绝写入");
        }
    }

    /** 追加一段并沿用模板段落属性（项目符号、对齐、缩进）与模板字符属性（字体、字号、颜色、粗斜体）。 */
    private static void appendStyledParagraph(XSLFTextShape shape, CTTextParagraphProperties paragraphProperties,
                                              CTTextCharacterProperties runProperties, String line) {
        XSLFTextParagraph paragraph = shape.addNewTextParagraph();
        if (paragraphProperties != null) {
            paragraph.getXmlObject().setPPr((CTTextParagraphProperties) paragraphProperties.copy());
        }
        XSLFTextRun run = paragraph.addNewTextRun();
        if (runProperties != null) {
            run.getRPr(true).set(runProperties.copy());
        }
        run.setText(line);
    }

    private static void setParagraphText(XSLFTextParagraph paragraph, String line) {
        List<XSLFTextRun> runs = new ArrayList<>(paragraph.getTextRuns());
        XSLFTextRun keep = keepRun(runs);
        if (keep == null) {
            paragraph.addNewTextRun().setText(line);
            return;
        }
        for (XSLFTextRun run : runs) {
            if (run != keep) {
                paragraph.removeTextRun(run);
            }
        }
        keep.setText(line);
    }

    private static XSLFTextRun keepRun(List<XSLFTextRun> runs) {
        for (XSLFTextRun run : runs) {
            String raw = run.getRawText();
            if (raw != null && !raw.isEmpty()) {
                return run;
            }
        }
        for (XSLFTextRun run : runs) {
            if (run.getRawText() != null) {
                return run;
            }
        }
        return runs.isEmpty() ? null : runs.get(0);
    }

    private static void warnOverflow(XSLFTextShape shape, String newText, String place, List<String> warnings) {
        if (newText.isEmpty()) {
            return;
        }
        Rectangle2D anchor;
        try {
            anchor = shape.getAnchor();
        } catch (RuntimeException ex) {
            return;
        }
        if (anchor == null || anchor.getWidth() <= 0 || anchor.getHeight() <= 0) {
            return;
        }
        double width = anchor.getWidth();
        double height = anchor.getHeight();
        double insetX = inset(shape, true, width);
        double insetY = inset(shape, false, height);
        double usableWidth = Math.max(1.0, width - insetX);
        double usableHeight = Math.max(1.0, height - insetY);
        double fontSize = fontSizeOf(shape);
        int totalLines = 0;
        double totalHeight = 0;
        for (String line : newText.split("\n", -1)) {
            double lineWidth = 0;
            for (int i = 0; i < line.length(); ) {
                int codePoint = line.codePointAt(i);
                lineWidth += charWidth(codePoint, fontSize);
                i += Character.charCount(codePoint);
            }
            int wrapped = Math.max(1, (int) Math.ceil(lineWidth / usableWidth));
            totalLines += wrapped;
            totalHeight += wrapped * fontSize * 1.2 + 2.0;
        }
        if (totalHeight > usableHeight * 1.02) {
            warnings.add(place + " 新文本按形状 " + PptxSlideFormatter.number(width) + "×"
                    + PptxSlideFormatter.number(height) + " pt、字号约 " + PptxSlideFormatter.number(fontSize)
                    + " pt 估算需 " + totalLines + " 行，文字可能溢出形状");
        }
    }

    private static double inset(XSLFTextShape shape, boolean horizontal, double side) {
        try {
            double first = horizontal ? shape.getLeftInset() : shape.getTopInset();
            double second = horizontal ? shape.getRightInset() : shape.getBottomInset();
            double sum = Math.max(0, first) + Math.max(0, second);
            // 个别版式的内边距可能以 EMU 或其他单位返回；限制占比避免把可用区域算成负数。
            return Math.min(sum, side * 0.4);
        } catch (RuntimeException ex) {
            return side * 0.1;
        }
    }

    private static double fontSizeOf(XSLFTextShape shape) {
        double size = 0;
        for (XSLFTextParagraph paragraph : shape.getTextParagraphs()) {
            for (XSLFTextRun run : paragraph.getTextRuns()) {
                Double runSize = run.getFontSize();
                if (runSize != null) {
                    size = Math.max(size, runSize);
                }
            }
            try {
                Double defaultSize = paragraph.getDefaultFontSize();
                if (defaultSize != null) {
                    size = Math.max(size, defaultSize);
                }
            } catch (RuntimeException ignored) {
                // 默认字号继承失败时使用已观察到的 run 字号或 18pt 估算。
            }
        }
        return size > 0 ? size : 18.0;
    }

    private static double charWidth(int codePoint, double fontSize) {
        if (codePoint == '\t') {
            return fontSize * 2.0;
        }
        if (codePoint == '\u3000') {
            return fontSize;
        }
        if (Character.isWhitespace(codePoint)) {
            return fontSize * 0.3;
        }
        if (isWide(codePoint)) {
            return fontSize;
        }
        if (Character.isUpperCase(codePoint)) {
            return fontSize * 0.62;
        }
        if (Character.isDigit(codePoint)) {
            return fontSize * 0.56;
        }
        return fontSize * 0.52;
    }

    private static boolean isWide(int codePoint) {
        return (codePoint >= 0x1100 && codePoint <= 0x115F)
                || (codePoint >= 0x2E80 && codePoint <= 0xA4CF)
                || (codePoint >= 0xAC00 && codePoint <= 0xD7A3)
                || (codePoint >= 0xF900 && codePoint <= 0xFAFF)
                || (codePoint >= 0xFE30 && codePoint <= 0xFE4F)
                || (codePoint >= 0xFF00 && codePoint <= 0xFF60)
                || (codePoint >= 0xFFE0 && codePoint <= 0xFFE6)
                || (codePoint >= 0x20000 && codePoint <= 0x3FFFD);
    }

    private static String summary(SlideLocation.Target target, Resolved resolved, String oldText, String newText) {
        String oldQuoted = "『" + abbreviate(oldText) + "』";
        String newQuoted = "『" + abbreviate(newText) + "』";
        return switch (target.kind()) {
            case SHAPE -> "第 " + target.slide() + " 张 · 形状 " + resolved.shapeIndex() + " "
                    + oldQuoted + "改为" + newQuoted;
            case TITLE -> "第 " + target.slide() + " 张 · 标题（形状 " + resolved.shapeIndex() + "）"
                    + oldQuoted + "改为" + newQuoted;
            case BODY -> "第 " + target.slide() + " 张 · 正文（形状 " + resolved.shapeIndex() + "）"
                    + oldQuoted + "改为" + newQuoted;
            case NOTES -> "第 " + target.slide() + " 张 · 备注" + oldQuoted + "改为" + newQuoted;
        };
    }

    private static String abbreviate(String text) {
        String value = text == null ? "" : text;
        if (value.length() <= 40) {
            return value.replace("\n", " ");
        }
        return TextSlicing.clip(value.replace('\n', ' '), 39) + "…";
    }

    static void writeShow(XMLSlideShow show, Path tempOutput) {
        try (OutputStream out = Files.newOutputStream(tempOutput,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            show.write(out);
        } catch (IOException ex) {
            throw new SprigException("写入 PPTX 临时文件失败: " + PptxContainer.friendly(ex), ex);
        }
    }
}
