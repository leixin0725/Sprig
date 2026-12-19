package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 普通 AcroForm 文本字段与复选框填写。只修改显式指定的目标字段；不压平、不执行脚本或计算、不触碰未涉及字段。
 * 目标字段当前字体无法显示新值时，按 PDFBox 建议的 AcroForm 方式完整嵌入 SprigSC400 并改写该字段的 /DA，
 * 使中文“张三”等值既写入 /V 也能生成可读外观（PDFBox 3.0.8，2026-12-19 实测子集字体不能用于后续表单外观生成）。
 */
final class PdfFormFiller {

    private static final Pattern FONT_IN_DA = Pattern.compile("/([^\\s/]+)\\s+([-+]?\\d*\\.?\\d+)\\s+Tf");

    DocumentMutationDraft fill(Path source, Path tempOutput, DocumentMutationRequest request) {
        if (source == null) {
            throw new SprigException("fill_form 需要提供源 PDF 文件");
        }
        PdfFormFields.RequestPlan plan = PdfFormFields.requestPlan(request);
        List<String> warnings = new ArrayList<>();
        try (PDDocument document = PdfFiles.open(source)) {
            PdfSecurity.requireWritable(document, source);
            int pageCount = document.getNumberOfPages();
            PDAcroForm form = PdfFormFields.acroFormOf(document);
            if (form == null) {
                throw new SprigException("该 PDF 没有可填写的 AcroForm 表单字段: " + PdfFiles.name(source));
            }
            boolean xfa = PdfFormFields.hasXfa(form);
            List<PDField> fields = PdfFormFields.terminalFields(form);
            if (fields.isEmpty()) {
                if (xfa) {
                    throw new SprigException("该 PDF 使用 XFA 表单，暂不支持填写；仅支持普通 AcroForm 文本字段和复选框");
                }
                throw new SprigException("该 PDF 没有可填写的 AcroForm 表单字段: " + PdfFiles.name(source));
            }
            if (xfa) {
                warnings.add("PDF 含 XFA 表单数据；本次只修改 AcroForm 字段，不处理 XFA 内容");
            }
            List<PdfFormFields.PreparedField> prepared = PdfFormFields.prepare(fields, plan);
            List<String> changes = new ArrayList<>();
            List<String> targetNotes = new ArrayList<>();
            int untouched = 0;
            FormContext context = new FormContext(document, form);
            for (PdfFormFields.PreparedField item : prepared) {
                if (!item.target()) {
                    untouched++;
                    continue;
                }
                applyTarget(context, item);
                changes.add("字段『" + item.name() + "』从『" + PdfFormFields.clip(item.oldDisplay()) + "』改为『"
                        + PdfFormFields.clip(item.newDisplay()) + "』");
                targetNotes.add("字段『" + item.name() + "』=" + (item.newChecked() != null
                        ? item.newDisplay() : "『" + PdfFormFields.clip(item.newDisplay()) + "』"));
            }
            if (context.fontInjected()) {
                warnings.add("原表单默认字体无法显示新值，已为填写字段嵌入完整 SprigSC400 字体（非子集）以保证显示，文件体积会增大");
            }
            warnings.add("字段外观由 PDFBox 重新生成，可能与原阅读器绘制细节略有差异；表单未压平、未执行脚本或计算");
            PdfFiles.save(document, tempOutput);
            verify(tempOutput, prepared, pageCount);
            String summary = "PDF 表单" + String.join("；", changes) + "，其余字段不变";
            List<String> invariants = List.of(
                    "重新打开核对：页数不变（共 " + pageCount + " 页）；表单未压平（" + prepared.size()
                            + " 个字段仍可读取）",
                    "目标字段已生效：" + String.join("；", targetNotes),
                    "其余 " + untouched + " 个字段值均未变化");
            return new DocumentMutationDraft(summary, warnings, invariants);
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, source);
        }
    }

    private static void applyTarget(FormContext context, PdfFormFields.PreparedField item) {
        if (item.field() instanceof PDTextField textField) {
            applyText(context, textField, item.name(), item.newValue());
        } else if (item.field() instanceof PDCheckBox checkBox) {
            applyCheckbox(checkBox, item.name(), Boolean.TRUE.equals(item.newChecked()));
        }
    }

    private static void applyText(FormContext context, PDTextField field, String name, String value) {
        if (!canUseExistingFont(context.form(), field, value)) {
            injectFont(context, field, name, value);
        }
        try {
            field.setValue(value);
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("填写文本字段『" + name + "』失败：" + PdfFiles.friendly(ex), ex);
        }
    }

    private static boolean canUseExistingFont(PDAcroForm form, PDTextField field, String value) {
        String appearance = field.getDefaultAppearance();
        if (appearance == null || appearance.isBlank()) {
            return false;
        }
        Matcher matcher = FONT_IN_DA.matcher(appearance);
        if (!matcher.find()) {
            return false;
        }
        PDResources resources = form.getDefaultResources();
        if (resources == null) {
            return false;
        }
        PDFont font;
        try {
            font = resources.getFont(COSName.getPDFName(matcher.group(1)));
        } catch (IOException | RuntimeException ex) {
            return false;
        }
        if (font == null) {
            return false;
        }
        for (String line : value.split("\\r\\n|\\r|\\n", -1)) {
            if (line.isEmpty()) {
                continue;
            }
            try {
                font.getStringWidth(line);
            } catch (IOException | RuntimeException ex) {
                return false;
            }
        }
        return true;
    }

    private static void injectFont(FormContext context, PDTextField field, String name, String value) {
        PDType0Font font = context.font();
        List<Integer> missing = PdfFonts.missingCodePoints(font, value);
        if (!missing.isEmpty()) {
            throw new SprigException("字段『" + name + "』的新值含字体 SprigSC400 缺字："
                    + PdfFonts.describeMissing(missing, 6) + "，无法生成表单显示；请替换或移除这些字符");
        }
        PDResources resources = context.form().getDefaultResources();
        if (resources == null) {
            resources = new PDResources();
            context.form().setDefaultResources(resources);
        }
        COSName fontName = resources.add(font);
        String size = "0";
        String existing = field.getDefaultAppearance();
        if (existing != null) {
            Matcher matcher = FONT_IN_DA.matcher(existing);
            if (matcher.find()) {
                size = matcher.group(2);
            }
        }
        field.setDefaultAppearance("/" + fontName.getName() + " " + size + " Tf 0 g");
        context.markFontInjected();
    }

    private static void applyCheckbox(PDCheckBox checkBox, String name, boolean desired) {
        if (checkBox.isChecked() == desired) {
            return;
        }
        try {
            if (desired) {
                checkBox.check();
            } else {
                checkBox.unCheck();
            }
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("填写复选框字段『" + name + "』失败：" + PdfFiles.friendly(ex), ex);
        }
    }

    private static void verify(Path tempOutput, List<PdfFormFields.PreparedField> prepared, int pageCountBefore) {
        try (PDDocument check = PdfFiles.open(tempOutput)) {
            int pageCountAfter = check.getNumberOfPages();
            if (pageCountAfter != pageCountBefore) {
                throw new SprigException("表单填写回读校验失败：页数由 " + pageCountBefore + " 变为 " + pageCountAfter);
            }
            PDAcroForm afterForm = PdfFormFields.acroFormOf(check);
            if (afterForm == null) {
                throw new SprigException("表单填写回读校验失败：重新打开后未找到 AcroForm 表单（可能被压平或丢失）");
            }
            List<PDField> afterFields = PdfFormFields.terminalFields(afterForm);
            if (afterFields.size() != prepared.size()) {
                throw new SprigException("表单填写回读校验失败：字段数量由 " + prepared.size() + " 变为 " + afterFields.size());
            }
            Map<String, PDField> afterByName = new LinkedHashMap<>();
            for (PDField field : afterFields) {
                afterByName.putIfAbsent(PdfFormFields.displayName(field), field);
            }
            for (PdfFormFields.PreparedField before : prepared) {
                PDField after = afterByName.get(before.name());
                if (after == null) {
                    throw new SprigException("表单填写回读校验失败：重新打开后缺少字段『" + before.name() + "』");
                }
                PdfFormFields.verifyField(before, after);
            }
        } catch (IOException ex) {
            throw PdfFiles.closeFailure(ex, tempOutput);
        }
    }

    /** 单次 fill 的文档级字体注入状态：整份文档只加载、加入一次完整 SprigSC400。 */
    private static final class FormContext {

        private final PDDocument document;
        private final PDAcroForm form;
        private PDType0Font font;
        private boolean fontInjected;

        private FormContext(PDDocument document, PDAcroForm form) {
            this.document = document;
            this.form = form;
        }

        PDAcroForm form() {
            return form;
        }

        PDType0Font font() {
            if (font == null) {
                font = PdfFonts.loadForForm(document);
            }
            return font;
        }

        void markFontInjected() {
            fontInjected = true;
        }

        boolean fontInjected() {
            return fontInjected;
        }
    }
}
