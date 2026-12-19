package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfFormFillTest {

    @TempDir
    Path dir;

    private final PdfAdapter adapter = new PdfAdapter();

    @Test
    void fillTextAndCheckboxKeepsAllUntouchedFields() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        byte[] before = Files.readAllBytes(source);
        Path temp = PdfTestFixtures.tempOutput(dir, "filled.pdf");
        DocumentMutationDraft draft = adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of("姓名", "张三", "同意", "true")),
                List.of());
        assertEquals("PDF 表单字段『姓名』从『』改为『张三』；字段『同意』从『未勾选』改为『已勾选』，其余字段不变",
                draft.summary());
        assertFalse(draft.warnings().isEmpty());
        assertTrue(draft.warnings().stream().anyMatch(text -> text.contains("SprigSC400")),
                "注入中文字体应在 warnings 中说明: " + draft.warnings());
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("页数不变（共 1 页）")),
                draft.invariants().toString());
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("其余 3 个字段值均未变化")),
                draft.invariants().toString());
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("表单未压平")),
                draft.invariants().toString());
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("『姓名』=『张三』")),
                draft.invariants().toString());
        assertArrayEquals(before, Files.readAllBytes(source), "fill_form 不应改动 source");

        try (PDDocument check = Loader.loadPDF(temp.toFile())) {
            assertEquals(1, check.getNumberOfPages());
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertNotNull(form, "表单不应被压平或移除");
            List<PDField> fields = new ArrayList<>();
            form.getFieldTree().forEach(fields::add);
            assertEquals(5, fields.size());
            assertEquals("张三", ((PDTextField) form.getField("姓名")).getValue());
            assertEquals("keep me", ((PDTextField) form.getField("备注")).getValue());
            assertTrue(((PDCheckBox) form.getField("同意")).isChecked());
            assertEquals("fixed", ((PDTextField) form.getField("只读备注")).getValue());
            assertNotNull(form.getField("提交按钮"), "不支持填写的字段也应原样保留");

            boolean embeddedChineseFont = false;
            PDResources resources = form.getDefaultResources();
            assertNotNull(resources);
            for (COSName name : resources.getFontNames()) {
                PDFont font = resources.getFont(name);
                if (font.getName() != null && font.getName().contains("SprigSC400") && font.isEmbedded()) {
                    embeddedChineseFont = true;
                }
            }
            assertTrue(embeddedChineseFont, "中文字段应改用并嵌入 SprigSC400 以生成可读外观");
        }
        assertTrue(PdfTestFixtures.allText(temp).contains("PDF form sample"), "页内原有正文不应丢失");

        DocumentInspection inspection = adapter.inspect(temp, DocumentFormat.PDF);
        assertEquals(1, inspection.pageCount());
        assertTrue(inspection.hasTextLayer());
        assertFalse(inspection.activeContent());
    }

    @Test
    void singleFieldModeChecksExpectedOldValueAndSupportsFieldPrefix() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        Path temp = PdfTestFixtures.tempOutput(dir, "single.pdf");

        DocumentMutationDraft draft = adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "备注", "更新后的备注", "keep me", Map.of()), List.of());
        assertEquals("PDF 表单字段『备注』从『keep me』改为『更新后的备注』，其余字段不变", draft.summary());
        try (PDDocument check = Loader.loadPDF(temp.toFile())) {
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertEquals("更新后的备注", ((PDTextField) form.getField("备注")).getValue());
            assertEquals("", ((PDTextField) form.getField("姓名")).getValue());
            assertFalse(((PDCheckBox) form.getField("同意")).isChecked());
            assertEquals("fixed", ((PDTextField) form.getField("只读备注")).getValue());
        }

        byte[] original = Files.readAllBytes(source);
        Path mismatchTemp = PdfTestFixtures.tempOutput(dir, "mismatch.pdf");
        SprigException mismatch = assertThrows(SprigException.class, () -> adapter.mutate(source, mismatchTemp,
                DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "备注", "新值", "错误的旧值", Map.of()), List.of()));
        assertTrue(mismatch.getMessage().contains("不一致"), mismatch.getMessage());
        assertTrue(mismatch.getMessage().contains("expectedOldValue"), mismatch.getMessage());
        assertTrue(mismatch.getMessage().contains("keep me"), mismatch.getMessage());
        assertEquals(0L, Files.size(mismatchTemp), "旧值不一致时不应写入任何内容");
        assertArrayEquals(original, Files.readAllBytes(source));

        // 空字段用 expectedOldValue="" 且 location 带 field: 前缀
        Path prefixTemp = PdfTestFixtures.tempOutput(dir, "prefix.pdf");
        DocumentMutationDraft prefix = adapter.mutate(source, prefixTemp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "field:姓名", "李四", "", Map.of()), List.of());
        assertEquals("PDF 表单字段『姓名』从『』改为『李四』，其余字段不变", prefix.summary());
        try (PDDocument check = Loader.loadPDF(prefixTemp.toFile())) {
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertEquals("李四", ((PDTextField) form.getField("姓名")).getValue());
            assertFalse(((PDCheckBox) form.getField("同意")).isChecked());
        }

        // 空字段若给出了非空的旧值期望也必须拒绝
        Path emptyMismatchTemp = PdfTestFixtures.tempOutput(dir, "empty-mismatch.pdf");
        SprigException emptyMismatch = assertThrows(SprigException.class, () -> adapter.mutate(source,
                emptyMismatchTemp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "姓名", "李四", "已有的值", Map.of()), List.of()));
        assertTrue(emptyMismatch.getMessage().contains("不一致"), emptyMismatch.getMessage());
        assertEquals(0L, Files.size(emptyMismatchTemp));
    }

    @Test
    void requestModesAreStrictAndMutuallyExclusive() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        Path temp = PdfTestFixtures.tempOutput(dir, "mode.pdf");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "姓名", "张三", null, Map.of("备注", "x")), List.of()), "二选一");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of()), List.of()), "values");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "姓名", null, null, Map.of()), List.of()), "newValue");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, "旧值", Map.of("姓名", "张三")), List.of()),
                "expectedOldValue");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "field:", "张三", null, Map.of()), List.of()), "字段名");
        assertRejected(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of(" ", "张三")), List.of()), "空字段名");
    }

    @Test
    void unknownUnsupportedReadOnlyAndInvalidValuesAreRejected() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        byte[] before = Files.readAllBytes(source);
        Path temp = PdfTestFixtures.tempOutput(dir, "bad-fill.pdf");

        SprigException unknown = assertRejects(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of("不存在字段", "张三")), List.of()));
        assertTrue(unknown.getMessage().contains("不存在字段"), unknown.getMessage());
        assertTrue(unknown.getMessage().contains("未知字段"), unknown.getMessage());
        assertTrue(unknown.getMessage().contains("姓名"), "未知字段错误应列出可用字段: " + unknown.getMessage());

        SprigException unsupported = assertRejects(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of("提交按钮", "点击")), List.of()));
        assertTrue(unsupported.getMessage().contains("按钮"), unsupported.getMessage());
        assertTrue(unsupported.getMessage().contains("仅支持普通 AcroForm 文本字段和复选框"), unsupported.getMessage());

        SprigException readOnly = assertRejects(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "只读备注", "改写", null, Map.of()), List.of()));
        assertTrue(readOnly.getMessage().contains("只读"), readOnly.getMessage());

        SprigException badCheckbox = assertRejects(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of("同意", "maybe")), List.of()));
        assertTrue(badCheckbox.getMessage().contains("无法识别"), badCheckbox.getMessage());
        assertTrue(badCheckbox.getMessage().contains("同意"), badCheckbox.getMessage());
        assertArrayEquals(before, Files.readAllBytes(source));
    }

    @Test
    void checkboxParsingAndSecondPassReuseInjectedFont() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        Path first = PdfTestFixtures.tempOutput(dir, "first-pass.pdf");
        DocumentMutationDraft firstDraft = adapter.mutate(source, first, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null, Map.of("姓名", "张三", "同意", "是")),
                List.of());
        assertTrue(firstDraft.summary().contains("字段『同意』从『未勾选』改为『已勾选』"), firstDraft.summary());
        assertTrue(firstDraft.warnings().stream().anyMatch(text -> text.contains("嵌入完整 SprigSC400")),
                firstDraft.warnings().toString());
        try (PDDocument check = Loader.loadPDF(first.toFile())) {
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertTrue(((PDCheckBox) form.getField("同意")).isChecked());
            assertEquals("张三", ((PDTextField) form.getField("姓名")).getValue());
        }

        // 第二次填写：注入的完整字体应由现有 /DA 与 /DR 直接复用，无需再次嵌入；并支持把复选框取消勾选。
        Path second = PdfTestFixtures.tempOutput(dir, "second-pass.pdf");
        DocumentMutationDraft secondDraft = adapter.mutate(first, second, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("first-pass.pdf", "", null, null, Map.of("姓名", "王五", "同意", "否")),
                List.of());
        assertTrue(secondDraft.summary().contains("字段『姓名』从『张三』改为『王五』"), secondDraft.summary());
        assertTrue(secondDraft.summary().contains("字段『同意』从『已勾选』改为『未勾选』"), secondDraft.summary());
        assertTrue(secondDraft.warnings().stream().noneMatch(text -> text.contains("嵌入完整 SprigSC400")),
                "第二次应复用已有嵌入字体: " + secondDraft.warnings());
        try (PDDocument check = Loader.loadPDF(second.toFile())) {
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertEquals("王五", ((PDTextField) form.getField("姓名")).getValue());
            assertEquals("keep me", ((PDTextField) form.getField("备注")).getValue());
            assertFalse(((PDCheckBox) form.getField("同意")).isChecked());
            assertEquals("fixed", ((PDTextField) form.getField("只读备注")).getValue());
        }
    }

    @Test
    void fillMultipleChineseFieldsAndFormWithoutDefaultAppearance() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        Path temp = PdfTestFixtures.tempOutput(dir, "multi-cn.pdf");
        DocumentMutationDraft draft = adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null,
                        Map.of("姓名", "张三", "备注", "实验数据：第十二页")), List.of());
        assertTrue(draft.summary().contains("字段『姓名』从『』改为『张三』"), draft.summary());
        assertTrue(draft.summary().contains("字段『备注』从『keep me』改为『实验数据：第十二页』"), draft.summary());
        assertTrue(draft.invariants().stream().anyMatch(text -> text.contains("其余 3 个字段值均未变化")),
                draft.invariants().toString());
        try (PDDocument check = Loader.loadPDF(temp.toFile())) {
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            PDTextField name = (PDTextField) form.getField("姓名");
            PDTextField note = (PDTextField) form.getField("备注");
            assertEquals("张三", name.getValue());
            assertEquals("实验数据：第十二页", note.getValue());
            assertEquals("fixed", ((PDTextField) form.getField("只读备注")).getValue());
            assertFalse(((PDCheckBox) form.getField("同意")).isChecked());
            assertNotNull(name.getDefaultAppearance());
            assertNotNull(note.getDefaultAppearance());
            int embeddedChineseFonts = 0;
            for (COSName fontName : form.getDefaultResources().getFontNames()) {
                PDFont font = form.getDefaultResources().getFont(fontName);
                if (font.getName() != null && font.getName().contains("SprigSC400") && font.isEmbedded()) {
                    embeddedChineseFonts++;
                }
            }
            assertEquals(1, embeddedChineseFonts, "同一份文档的多个中文字段应复用同一份嵌入字体");
        }

        Path bare = PdfTestFixtures.formWithoutAppearancePdf(dir.resolve("bare-form.pdf"));
        Path bareOut = PdfTestFixtures.tempOutput(dir, "bare-filled.pdf");
        DocumentMutationDraft bareDraft = adapter.mutate(bare, bareOut, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("bare-form.pdf", "姓名", "张三", null, Map.of()), List.of());
        assertEquals("PDF 表单字段『姓名』从『』改为『张三』，其余字段不变", bareDraft.summary());
        try (PDDocument check = Loader.loadPDF(bareOut.toFile())) {
            PDAcroForm form = check.getDocumentCatalog().getAcroForm();
            assertNotNull(form.getDefaultResources(), "缺少 /DR 的表单应由填写器补齐");
            assertEquals("张三", ((PDTextField) form.getField("姓名")).getValue());
        }
    }

    @Test
    void checkboxSingleFieldExpectedOldValueAcceptsDisplayAndRawForms() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        Path checked = PdfTestFixtures.tempOutput(dir, "checked.pdf");
        DocumentMutationDraft first = adapter.mutate(source, checked, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "同意", "true", "未勾选", Map.of()), List.of());
        assertTrue(first.summary().contains("字段『同意』从『未勾选』改为『已勾选』"), first.summary());
        try (PDDocument check = Loader.loadPDF(checked.toFile())) {
            assertTrue(((PDCheckBox) check.getDocumentCatalog().getAcroForm().getField("同意")).isChecked());
        }

        Path unchecked = PdfTestFixtures.tempOutput(dir, "unchecked.pdf");
        DocumentMutationDraft second = adapter.mutate(checked, unchecked, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("checked.pdf", "同意", "false", "Yes", Map.of()), List.of());
        assertTrue(second.summary().contains("字段『同意』从『已勾选』改为『未勾选』"), second.summary());
        try (PDDocument check = Loader.loadPDF(unchecked.toFile())) {
            assertFalse(((PDCheckBox) check.getDocumentCatalog().getAcroForm().getField("同意")).isChecked());
        }

        Path mismatch = PdfTestFixtures.tempOutput(dir, "checkbox-mismatch.pdf");
        SprigException error = assertThrows(SprigException.class, () -> adapter.mutate(checked, mismatch,
                DocumentFormat.PDF, PdfTestFixtures.fillRequest("checked.pdf", "同意", "false", "未勾选", Map.of()),
                List.of()));
        assertTrue(error.getMessage().contains("不一致"), error.getMessage());
        assertTrue(error.getMessage().contains("已勾选"), error.getMessage());
        assertEquals(0L, Files.size(mismatch));
    }

    @Test
    void fillRejectsSignedEncryptedCorruptAndFormlessPdfs() throws Exception {
        Path temp = PdfTestFixtures.tempOutput(dir, "rejected-fill.pdf");

        Path signed = PdfTestFixtures.signedPdf(dir.resolve("signed.pdf"));
        SprigException signedError = assertRejects(temp, () -> adapter.mutate(signed, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("signed.pdf", "", null, null, Map.of("姓名", "张三")), List.of()));
        assertTrue(signedError.getMessage().contains("签名"), signedError.getMessage());

        Path unsigned = PdfTestFixtures.unsignedSignaturePdf(dir.resolve("unsigned.pdf"));
        SprigException unsignedError = assertRejects(temp, () -> adapter.mutate(unsigned, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("unsigned.pdf", "", null, null, Map.of("姓名", "张三")), List.of()));
        assertTrue(unsignedError.getMessage().contains("签名"), unsignedError.getMessage());

        Path encrypted = PdfTestFixtures.encryptedPdf(dir.resolve("enc.pdf"), false);
        SprigException encryptedError = assertRejects(temp, () -> adapter.mutate(encrypted, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("enc.pdf", "", null, null, Map.of("姓名", "张三")), List.of()));
        assertTrue(encryptedError.getMessage().contains("加密"), encryptedError.getMessage());

        Path corrupt = PdfTestFixtures.corruptPdf(dir.resolve("corrupt.pdf"));
        SprigException corruptError = assertRejects(temp, () -> adapter.mutate(corrupt, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("corrupt.pdf", "", null, null, Map.of("姓名", "张三")), List.of()));
        assertTrue(corruptError.getMessage().contains("损坏") || corruptError.getMessage().contains("解析"),
                corruptError.getMessage());

        Path plain = PdfTestFixtures.textPdf(dir.resolve("plain.pdf"), "无表单", List.of("只有正文"));
        SprigException noForm = assertRejects(temp, () -> adapter.mutate(plain, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("plain.pdf", "", null, null, Map.of("姓名", "张三")), List.of()));
        assertTrue(noForm.getMessage().contains("没有可填写的 AcroForm"), noForm.getMessage());
    }

    @Test
    void fillRejectsGlyphsMissingFromEmbeddedFontWithoutPartialWrite() throws Exception {
        Path source = PdfTestFixtures.formPdf(dir.resolve("form.pdf"));
        byte[] before = Files.readAllBytes(source);
        Path temp = PdfTestFixtures.tempOutput(dir, "missing-glyph-fill.pdf");
        SprigException error = assertRejects(temp, () -> adapter.mutate(source, temp, DocumentFormat.PDF,
                PdfTestFixtures.fillRequest("form.pdf", "", null, null,
                        Map.of("姓名", "张三", "备注", "实验😀数据")), List.of()));
        assertTrue(error.getMessage().contains("缺字"), error.getMessage());
        assertTrue(error.getMessage().contains("U+1F600"), error.getMessage());
        assertTrue(error.getMessage().contains("备注"), error.getMessage());
        assertArrayEquals(before, Files.readAllBytes(source));
    }

    private static SprigException assertRejects(Path temp, org.junit.jupiter.api.function.Executable executable)
            throws Exception {
        SprigException error = assertThrows(SprigException.class, executable);
        assertEquals(0L, Files.size(temp), "失败的表单填写不应写入临时文件");
        return error;
    }

    private static void assertRejected(Path temp, org.junit.jupiter.api.function.Executable executable, String expected)
            throws Exception {
        SprigException error = assertRejects(temp, executable);
        assertTrue(error.getMessage().contains(expected),
                "错误信息应包含『" + expected + "』: " + error.getMessage());
    }
}
