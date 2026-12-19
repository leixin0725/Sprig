package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * PDF 签名与脚本检测。读取侧容错并给出提示；写入侧严格，只要发现签名域、签名字典或 JavaScript 动作就拒绝，
 * 检测本身失败也按 fail-closed 处理，避免在无法确认安全状态时改动文档。
 */
final class PdfSecurity {

    private static final int MAX_FIELD_DEPTH = 16;

    record Report(boolean signed, boolean signatureField, boolean javaScript, List<String> signatureFieldNames,
                  String error) {
        boolean hasSignature() {
            return signed || signatureField;
        }
    }

    private PdfSecurity() {
    }

    static Report inspect(PDDocument document) {
        try {
            return scan(document);
        } catch (RuntimeException ex) {
            return new Report(true, true, false, List.of(), PdfFiles.friendly(ex));
        }
    }

    /** 写入前置校验：加密/损坏由 {@link PdfFiles#open} 负责，这里拒绝已签名、含签名域或脚本动作的 PDF。 */
    static void requireWritable(PDDocument document, Path file) {
        Report report;
        try {
            report = scan(document);
        } catch (RuntimeException ex) {
            throw new SprigException("无法确认 PDF 的签名与脚本状态，已拒绝写入: " + PdfFiles.name(file)
                    + "；" + PdfFiles.friendly(ex), ex);
        }
        if (report.signed() || report.signatureField()) {
            String detail = report.signed() ? "已包含数字签名" : "含签名域";
            throw new SprigException("该 PDF " + detail + "，修改或填写会破坏签名，已拒绝写入: "
                    + PdfFiles.name(file));
        }
        if (report.javaScript()) {
            throw new SprigException("该 PDF 包含 JavaScript 脚本动作，已禁止写入: " + PdfFiles.name(file)
                    + "；请先在 PDF 编辑器中移除脚本后再试");
        }
    }

    private static Report scan(PDDocument document) {
        List<String> names = new ArrayList<>();
        for (PDSignatureField field : document.getSignatureFields()) {
            names.add(displayName(field));
        }
        boolean signed = !document.getSignatureDictionaries().isEmpty();
        if (hasPermsSignature(document)) {
            signed = true;
        }
        if (!document.getDocument().getObjectsByType(COSName.SIG).isEmpty()) {
            signed = true;
        }
        boolean javaScript = hasJavaScript(document);
        return new Report(signed, !names.isEmpty(), javaScript, List.copyOf(names), null);
    }

    private static String displayName(PDSignatureField field) {
        try {
            String name = field.getFullyQualifiedName();
            return name == null || name.isBlank() ? "（未命名字段）" : name;
        } catch (RuntimeException ex) {
            return "（名称无法解析）";
        }
    }

    private static boolean hasPermsSignature(PDDocument document) {
        COSDictionary perms = document.getDocumentCatalog().getCOSObject().getCOSDictionary(COSName.PERMS);
        return perms != null && !perms.keySet().isEmpty();
    }

    static boolean hasJavaScript(PDDocument document) {
        COSDictionary catalog = document.getDocumentCatalog().getCOSObject();
        if (containsJavaScriptAction(catalog.getDictionaryObject(COSName.OPEN_ACTION))) {
            return true;
        }
        if (aaHasJavaScript(catalog.getDictionaryObject(COSName.AA))) {
            return true;
        }
        COSDictionary names = catalog.getCOSDictionary(COSName.NAMES);
        if (names != null && names.containsKey(COSName.JAVA_SCRIPT)) {
            return true;
        }
        COSDictionary acroForm = catalog.getCOSDictionary(COSName.ACRO_FORM);
        if (acroForm == null) {
            return false;
        }
        if (aaHasJavaScript(acroForm.getDictionaryObject(COSName.AA))) {
            return true;
        }
        Set<COSBase> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        return fieldsHaveJavaScript(acroForm.getCOSArray(COSName.FIELDS), 0, visited);
    }

    private static boolean fieldsHaveJavaScript(COSArray fields, int depth, Set<COSBase> visited) {
        if (fields == null || depth > MAX_FIELD_DEPTH) {
            return false;
        }
        for (int i = 0; i < fields.size(); i++) {
            COSBase resolved = resolve(fields.get(i));
            if (!(resolved instanceof COSDictionary field) || !visited.add(field)) {
                continue;
            }
            if (containsJavaScriptAction(field.getDictionaryObject(COSName.A))
                    || aaHasJavaScript(field.getDictionaryObject(COSName.AA))) {
                return true;
            }
            if (fieldsHaveJavaScript(field.getCOSArray(COSName.KIDS), depth + 1, visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean aaHasJavaScript(COSBase additionalActions) {
        COSBase actions = resolve(additionalActions);
        if (!(actions instanceof COSDictionary dictionary)) {
            return false;
        }
        for (COSName key : dictionary.keySet()) {
            if (containsJavaScriptAction(dictionary.getDictionaryObject(key))) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsJavaScriptAction(COSBase candidate) {
        COSBase resolved = resolve(candidate);
        if (resolved instanceof COSDictionary dictionary) {
            COSBase actionType = resolve(dictionary.getDictionaryObject(COSName.S));
            return COSName.JAVA_SCRIPT.equals(actionType);
        }
        if (resolved instanceof COSArray array) {
            for (int i = 0; i < array.size(); i++) {
                if (containsJavaScriptAction(array.get(i))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static COSBase resolve(COSBase base) {
        return base instanceof COSObject object ? object.getObject() : base;
    }
}
