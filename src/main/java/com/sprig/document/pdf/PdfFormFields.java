package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.document.support.TextSlicing;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDCheckBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDComboBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDField;
import org.apache.pdfbox.pdmodel.interactive.form.PDListBox;
import org.apache.pdfbox.pdmodel.interactive.form.PDNonTerminalField;
import org.apache.pdfbox.pdmodel.interactive.form.PDPushButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDRadioButton;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.apache.pdfbox.pdmodel.interactive.form.PDTextField;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 表单字段的请求解析、字段定位、旧值核对、类型/只读检查与回读比对辅助。
 * 这里只做校验与快照，不修改文档；实际写入与外观生成由 {@link PdfFormFiller} 负责。
 */
final class PdfFormFields {

    private static final Set<String> TRUE_VALUES = Set.of(
            "true", "1", "yes", "on", "y", "checked", "是", "勾选", "选中", "已勾选");
    private static final Set<String> FALSE_VALUES = Set.of(
            "false", "0", "no", "off", "n", "unchecked", "否", "未勾选", "取消", "");
    private static final int VALUE_DISPLAY = 40;

    record RequestPlan(Map<String, String> requested, String expectedOldValue) {
    }

    record PreparedField(int ordinal, String name, PDField field, String kind, String oldDisplay, String oldText,
                         boolean oldChecked, boolean target, String newValue, Boolean newChecked) {
        String newDisplay() {
            if (newChecked != null) {
                return newChecked ? "已勾选" : "未勾选";
            }
            return newValue == null ? "" : newValue;
        }
    }

    private PdfFormFields() {
    }

    /** 解析二选一的填写模式：values 映射（多字段）或 location=字段名 + newValue（单字段，可带 expectedOldValue）。 */
    static RequestPlan requestPlan(DocumentMutationRequest request) {
        if (request == null) {
            throw new SprigException("文档变更请求不能为空");
        }
        boolean single = !request.location().isBlank();
        boolean mapped = !request.values().isEmpty();
        if (single && mapped) {
            throw new SprigException("fill_form 请二选一：用 values 映射填写多个字段，或用 location=字段名 + newValue 填写单个字段");
        }
        if (!single && !mapped) {
            throw new SprigException("fill_form 需要提供 values 字段映射，或 location=字段名 + newValue 填写单个字段");
        }
        if (single && request.newValue() == null) {
            throw new SprigException("单字段填写需要提供 newValue");
        }
        if (!single && request.expectedOldValue() != null) {
            throw new SprigException("expectedOldValue 仅用于 location=字段名 + newValue 的单字段填写；values 映射请直接给出新值");
        }
        Map<String, String> requested = new LinkedHashMap<>();
        if (single) {
            String field = request.location().replaceFirst("(?i)^field\\s*[:=]\\s*", "").strip();
            if (field.isEmpty()) {
                throw new SprigException("fill_form 的 location 需要是表单字段名，不能为空");
            }
            requested.put(field, request.newValue());
            return new RequestPlan(requested, request.expectedOldValue());
        }
        for (Map.Entry<String, String> entry : request.values().entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().strip();
            if (key.isEmpty()) {
                throw new SprigException("fill_form 的 values 中存在空字段名");
            }
            if (entry.getValue() == null) {
                throw new SprigException("字段『" + key + "』的新值不能为 null；如需清空请提供空字符串");
            }
            requested.put(key, entry.getValue());
        }
        return new RequestPlan(requested, null);
    }

    /** 按表单字段顺序生成快照与目标（含旧值核对）；所有校验在真正写入前完成，失败时文档尚未被改动。 */
    static List<PreparedField> prepare(List<PDField> fields, RequestPlan plan) {
        FieldIndex index = new FieldIndex(fields);
        Map<Integer, String> requestedByOrdinal = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : plan.requested().entrySet()) {
            PDField field = index.resolve(entry.getKey());
            int ordinal = index.ordinalOf(field);
            if (requestedByOrdinal.containsKey(ordinal)) {
                throw new SprigException("fill_form 对同一字段『" + index.nameOf(field) + "』指定了多次，请只保留一个值");
            }
            requestedByOrdinal.put(ordinal, entry.getValue());
        }
        List<PreparedField> prepared = new ArrayList<>();
        for (int ordinal = 0; ordinal < fields.size(); ordinal++) {
            PDField field = fields.get(ordinal);
            String name = index.nameOf(field);
            if (!requestedByOrdinal.containsKey(ordinal)) {
                prepared.add(snapshot(ordinal, name, field));
                continue;
            }
            PreparedField target = prepareTarget(ordinal, name, field, requestedByOrdinal.get(ordinal));
            if (plan.expectedOldValue() != null) {
                boolean matches = field instanceof PDCheckBox checkBox
                        ? checkboxMatchesOld(checkBox, target.oldChecked(), plan.expectedOldValue())
                        : plan.expectedOldValue().equals(target.oldText());
                if (!matches) {
                    throw new SprigException("字段『" + name + "』当前值为『" + clip(target.oldDisplay())
                            + "』，与 expectedOldValue『" + clip(plan.expectedOldValue()) + "』不一致，已拒绝填写");
                }
            }
            prepared.add(target);
        }
        return List.copyOf(prepared);
    }

    private static PreparedField snapshot(int ordinal, String name, PDField field) {
        if (field instanceof PDTextField textField) {
            String text = normalizeValue(textField.getValue());
            return new PreparedField(ordinal, name, field, "文本字段", text, text, false, false, null, null);
        }
        if (field instanceof PDCheckBox checkBox) {
            boolean checked = checkBox.isChecked();
            return new PreparedField(ordinal, name, field, "复选框", checked ? "已勾选" : "未勾选",
                    normalizeValue(checkBox.getValue()), checked, false, null, null);
        }
        String value = normalizeValue(readValue(field));
        return new PreparedField(ordinal, name, field, typeLabel(field), value, value, false, false, null, null);
    }

    private static PreparedField prepareTarget(int ordinal, String name, PDField field, String newValue) {
        if (field instanceof PDTextField textField) {
            ensureWritable(name, field);
            if (textField.isPassword()) {
                throw new SprigException("字段『" + name + "』是密码字段，本期不支持填写");
            }
            if (!textField.isMultiline() && newValue.indexOf('\n') >= 0) {
                throw new SprigException("字段『" + name + "』不是多行文本字段，不能填写换行符");
            }
            String oldText = normalizeValue(textField.getValue());
            return new PreparedField(ordinal, name, field, "文本字段", oldText, oldText, false, true, newValue, null);
        }
        if (field instanceof PDCheckBox checkBox) {
            ensureWritable(name, field);
            boolean oldChecked = checkBox.isChecked();
            boolean desired = parseCheckboxValue(checkBox, name, newValue);
            return new PreparedField(ordinal, name, field, "复选框", oldChecked ? "已勾选" : "未勾选",
                    normalizeValue(checkBox.getValue()), oldChecked, true, newValue, desired);
        }
        throw new SprigException("字段『" + name + "』的类型为" + typeLabel(field)
                + "，fill_form 仅支持普通 AcroForm 文本字段和复选框");
    }

    private static void ensureWritable(String name, PDField field) {
        if (field.isReadOnly()) {
            throw new SprigException("字段『" + name + "』为只读，不能填写");
        }
    }

    private static boolean parseCheckboxValue(PDCheckBox checkBox, String name, String raw) {
        String value = raw == null ? "" : raw.strip();
        String lower = value.toLowerCase(Locale.ROOT);
        if (TRUE_VALUES.contains(lower)) {
            requireOnValue(checkBox, name);
            return true;
        }
        if (FALSE_VALUES.contains(lower)) {
            return false;
        }
        String onValue = checkBox.getOnValue();
        if (onValue != null && !onValue.isBlank() && value.equalsIgnoreCase(onValue)) {
            return true;
        }
        throw new SprigException("复选框字段『" + name + "』的值『" + clip(raw)
                + "』无法识别；请使用 true/false（或 是/否、勾选/未勾选）");
    }

    private static void requireOnValue(PDCheckBox checkBox, String name) {
        String onValue = checkBox.getOnValue();
        if (onValue == null || onValue.isBlank()) {
            throw new SprigException("复选框字段『" + name + "』缺少勾选外观值（/AP /N 没有 on 状态），无法设为勾选");
        }
    }

    private static boolean checkboxMatchesOld(PDCheckBox checkBox, boolean checked, String expected) {
        String raw = expected == null ? "" : expected.strip();
        if (raw.equals(checked ? "已勾选" : "未勾选")) {
            return true;
        }
        String currentRaw = normalizeValue(checkBox.getValue());
        if (!currentRaw.isEmpty() && raw.equalsIgnoreCase(currentRaw)) {
            return true;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (TRUE_VALUES.contains(lower)) {
            return checked;
        }
        if (FALSE_VALUES.contains(lower)) {
            return !checked;
        }
        return false;
    }

    /** 重新打开临时文件后逐字段核对：目标字段为新值，未涉及字段保持旧值/旧勾选状态。 */
    static void verifyField(PreparedField before, PDField after) {
        if (before.target()) {
            if (before.field() instanceof PDTextField) {
                String actual = normalizeValue(((PDTextField) after).getValue());
                if (!actual.equals(before.newValue())) {
                    throw new SprigException("表单填写回读校验失败：字段『" + before.name() + "』应为『" + clip(before.newValue())
                            + "』，实际为『" + clip(actual) + "』");
                }
            } else {
                boolean actual = ((PDCheckBox) after).isChecked();
                if (actual != Boolean.TRUE.equals(before.newChecked())) {
                    throw new SprigException("表单填写回读校验失败：复选框字段『" + before.name() + "』应为"
                            + (Boolean.TRUE.equals(before.newChecked()) ? "已勾选" : "未勾选") + "，实际为"
                            + (actual ? "已勾选" : "未勾选"));
                }
            }
            return;
        }
        boolean unchanged;
        if (before.field() instanceof PDTextField) {
            unchanged = normalizeValue(((PDTextField) after).getValue()).equals(before.oldText());
        } else if (before.field() instanceof PDCheckBox) {
            unchanged = ((PDCheckBox) after).isChecked() == before.oldChecked();
        } else {
            unchanged = normalizeValue(readValue(after)).equals(before.oldText());
        }
        if (!unchanged) {
            throw new SprigException("表单填写回读校验失败：未涉及字段『" + before.name() + "』的值发生了变化（原值『"
                    + clip(before.oldDisplay()) + "』）");
        }
    }

    static PDAcroForm acroFormOf(PDDocument document) {
        try {
            return document.getDocumentCatalog().getAcroForm();
        } catch (RuntimeException ex) {
            throw new SprigException("读取 PDF 表单失败：" + PdfFiles.friendly(ex), ex);
        }
    }

    static boolean hasXfa(PDAcroForm form) {
        try {
            return form.hasXFA();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    static List<PDField> terminalFields(PDAcroForm form) {
        List<PDField> fields = new ArrayList<>();
        try {
            for (PDField field : form.getFieldTree()) {
                if (!(field instanceof PDNonTerminalField)) {
                    fields.add(field);
                }
            }
            return fields;
        } catch (RuntimeException ex) {
            throw new SprigException("解析 PDF 表单字段失败：" + PdfFiles.friendly(ex), ex);
        }
    }

    static String typeLabel(PDField field) {
        if (field instanceof PDTextField) {
            return "文本字段";
        }
        if (field instanceof PDCheckBox) {
            return "复选框";
        }
        if (field instanceof PDRadioButton) {
            return "单选按钮";
        }
        if (field instanceof PDComboBox) {
            return "下拉框";
        }
        if (field instanceof PDListBox) {
            return "列表框";
        }
        if (field instanceof PDPushButton) {
            return "按钮";
        }
        if (field instanceof PDSignatureField) {
            return "签名域";
        }
        return field.getClass().getSimpleName();
    }

    static String displayName(PDField field) {
        String full = safeName(field, true);
        if (!full.isEmpty()) {
            return full;
        }
        String partial = safeName(field, false);
        return partial.isEmpty() ? "（未命名字段）" : partial;
    }

    private static String safeName(PDField field, boolean fullyQualified) {
        try {
            String name = fullyQualified ? field.getFullyQualifiedName() : field.getPartialName();
            return name == null ? "" : name.strip();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    static String readValue(PDField field) {
        try {
            return field.getValueAsString();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    static String normalizeValue(String value) {
        return value == null ? "" : value;
    }

    static String clip(String value) {
        if (value == null) {
            return "";
        }
        String single = value.replace('\r', ' ').replace('\n', ' ').strip();
        return single.length() > VALUE_DISPLAY ? TextSlicing.clip(single, VALUE_DISPLAY - 1) + "…" : single;
    }

    /** 字段定位索引：优先完整字段名（FQN），其次唯一的短名；重名时拒绝以免写错字段。 */
    private static final class FieldIndex {

        private final List<PDField> fields;
        private final IdentityHashMap<PDField, Integer> ordinals = new IdentityHashMap<>();
        private final IdentityHashMap<PDField, String> names = new IdentityHashMap<>();
        private final Map<String, List<PDField>> exact = new LinkedHashMap<>();
        private final Map<String, List<PDField>> partial = new LinkedHashMap<>();

        private FieldIndex(List<PDField> fields) {
            this.fields = fields;
            for (int index = 0; index < fields.size(); index++) {
                PDField field = fields.get(index);
                ordinals.put(field, index);
                String full = safeName(field, true);
                String shortName = safeName(field, false);
                String display = !full.isEmpty() ? full
                        : (!shortName.isEmpty() ? shortName : "（未命名字段 " + (index + 1) + "）");
                names.put(field, display);
                if (!full.isEmpty()) {
                    exact.computeIfAbsent(full, key -> new ArrayList<>()).add(field);
                }
                if (!shortName.isEmpty()) {
                    partial.computeIfAbsent(shortName, key -> new ArrayList<>()).add(field);
                }
            }
        }

        PDField resolve(String requested) {
            List<PDField> matches = exact.get(requested);
            if (matches == null || matches.isEmpty()) {
                matches = partial.get(requested);
            }
            if (matches == null || matches.isEmpty()) {
                throw new SprigException("PDF 表单中不存在字段『" + requested + "』（未知字段）；可用字段："
                        + availableNames());
            }
            if (matches.size() > 1) {
                List<String> candidates = new ArrayList<>();
                for (PDField match : matches) {
                    candidates.add(names.get(match));
                }
                throw new SprigException("表单中存在多个名为『" + requested + "』的字段，无法安全定位；请改用完整字段名："
                        + String.join("、", candidates));
            }
            return matches.get(0);
        }

        int ordinalOf(PDField field) {
            Integer ordinal = ordinals.get(field);
            if (ordinal == null) {
                throw new SprigException("无法定位表单字段『" + names.getOrDefault(field, "（未知）") + "』");
            }
            return ordinal;
        }

        String nameOf(PDField field) {
            return names.getOrDefault(field, displayName(field));
        }

        private String availableNames() {
            List<String> all = new ArrayList<>();
            for (PDField field : fields) {
                all.add(names.get(field));
            }
            int shown = Math.min(12, all.size());
            String joined = String.join("、", all.subList(0, shown));
            return all.size() > shown ? joined + " 等共 " + all.size() + " 个字段" : joined;
        }
    }
}
