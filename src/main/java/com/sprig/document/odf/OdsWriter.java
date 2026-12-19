package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.dom.element.table.TableTableCellElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** ODS 写入：set_cell 与 append_row；写入前做旧值、公式保护与预算校验，写入后重开核对全部不变量。 */
final class OdsWriter {

    static final int MAX_CELL_TEXT = 100_000;
    private static final Pattern NUMBER = Pattern.compile("^-?(0|[1-9]\\d{0,14})(\\.\\d+)?$");
    private static final List<String> OFFICE_VALUE_ATTRS = List.of(
            "value-type", "value", "string-value", "boolean-value", "date-value", "time-value", "currency");
    private static final Set<String> VALUE_TYPES = Set.of("text", "formula", "number", "boolean");

    private OdsWriter() {
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentMutationRequest request) {
        String operation = request.operation().trim().toLowerCase(Locale.ROOT);
        return switch (operation) {
            case "create" -> OdsCreator.create(source, tempOutput, request);
            case "set_cell" -> setCell(source, tempOutput, request);
            case "append_row" -> OdsAppender.appendRow(source, tempOutput, request);
            default -> throw new SprigException("ODS 不支持操作 " + request.operation()
                    + "（支持 create、set_cell、append_row）");
        };
    }

    // ---------------------------------------------------------------- 单元格写入原语

    static TableTableCellElement newCell(OdfFileDom dom, OdsCellSpec spec, String styleName) {
        TableTableCellElement cell = dom.newOdfElement(TableTableCellElement.class);
        if (styleName != null && !styleName.isBlank()) {
            OdfDom.setAttr(cell, OdfDom.NS_TABLE, "table", "style-name", styleName);
        }
        writeCell(dom, cell, spec);
        return cell;
    }

    /** 清空单元格内容与值/公式属性（保留样式等非值属性），再写入新规格。 */
    static void writeCell(OdfFileDom dom, Element cell, OdsCellSpec spec) {
        OdfDom.removeAttr(cell, OdfDom.NS_TABLE, "formula");
        for (String attribute : OFFICE_VALUE_ATTRS) {
            OdfDom.removeAttr(cell, OdfDom.NS_OFFICE, attribute);
        }
        while (cell.getFirstChild() != null) {
            cell.removeChild(cell.getFirstChild());
        }
        switch (spec.kind()) {
            case EMPTY -> cell.appendChild(dom.newOdfElement(TextPElement.class));
            case TEXT -> {
                appendParagraphs(dom, cell, spec.display());
                OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "value-type", "string");
            }
            case NUMBER -> {
                appendParagraphs(dom, cell, spec.display());
                OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "value-type", "float");
                OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "value", spec.numeric());
            }
            case BOOLEAN -> {
                appendParagraphs(dom, cell, spec.display());
                OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "value-type", "boolean");
                OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "boolean-value", spec.booleanValue());
            }
            case FORMULA -> OdfDom.setAttr(cell, OdfDom.NS_TABLE, "table", "formula", spec.formula());
        }
    }

    private static void appendParagraphs(OdfFileDom dom, Element cell, String text) {
        String normalized = TextSlicing.normalizeNewlines(text);
        for (String line : normalized.split("\n", -1)) {
            TextPElement paragraph = dom.newOdfElement(TextPElement.class);
            if (!line.isEmpty()) {
                paragraph.appendChild(dom.createTextNode(line));
            }
            cell.appendChild(paragraph);
        }
    }

    /** 重新打开后逐项核对目标单元格的显示值、公式原文、值类型与缓存。 */
    static void verifyCellValue(OdsSheet.Located located, OdsCellSpec spec, String label) {
        Element cell = located.cell();
        if (cell == null) {
            throw new SprigException("校验失败：单元格 " + label + " 不存在");
        }
        switch (spec.kind()) {
            case EMPTY -> {
                if (!located.display().isEmpty() || located.formula() != null || located.content()) {
                    throw new SprigException("校验失败：单元格 " + label + " 应为空，实际显示值「" + located.display() + "」");
                }
            }
            case TEXT -> {
                requireValue(located, spec, label);
                requireAttr(cell, "value-type", "string", label);
            }
            case NUMBER -> {
                requireValue(located, spec, label);
                requireAttr(cell, "value-type", "float", label);
                if (!spec.numeric().equals(OdfDom.attr(cell, OdfDom.NS_OFFICE, "value"))) {
                    throw new SprigException("校验失败：单元格 " + label + " 的数字缓存 office:value 与预期不一致");
                }
            }
            case BOOLEAN -> {
                requireValue(located, spec, label);
                requireAttr(cell, "value-type", "boolean", label);
                if (!spec.booleanValue().equals(OdfDom.attr(cell, OdfDom.NS_OFFICE, "boolean-value"))) {
                    throw new SprigException("校验失败：单元格 " + label + " 的 office:boolean-value 与预期不一致");
                }
            }
            case FORMULA -> {
                if (!spec.formula().equals(located.formula())) {
                    throw new SprigException("校验失败：单元格 " + label + " 的公式期望 " + spec.formula()
                            + "，实际 " + located.formula());
                }
                if (!located.display().isEmpty() || OdfDom.attr(cell, OdfDom.NS_OFFICE, "value-type") != null) {
                    throw new SprigException("校验失败：公式单元格 " + label + " 不应保留旧缓存值/显示值");
                }
            }
        }
    }

    private static void requireValue(OdsSheet.Located located, OdsCellSpec spec, String label) {
        if (!spec.display().equals(located.display())) {
            throw new SprigException("校验失败：单元格 " + label + " 的显示值期望「" + spec.display() + "」，实际「"
                    + located.display() + "」");
        }
        if (located.formula() != null) {
            throw new SprigException("校验失败：单元格 " + label + " 不应包含公式属性");
        }
    }

    private static void requireAttr(Element cell, String local, String expected, String label) {
        String actual = OdfDom.attr(cell, OdfDom.NS_OFFICE, local);
        if (!expected.equals(actual)) {
            throw new SprigException("校验失败：单元格 " + label + " 的 office:" + local + " 期望 " + expected + "，实际 " + actual);
        }
    }

    // ---------------------------------------------------------------- set_cell

    private record SetCellPlan(OdsSheet.Located located, String styleBefore, OdsState.BookState before,
                               boolean oldContent, boolean appendCells, String oldDisplay, String oldFormula,
                               int totalFormulasBefore) {
    }

    private static DocumentMutationDraft setCell(Path source, Path tempOutput, DocumentMutationRequest request) {
        OdsLocations.CellTarget target = OdsLocations.parseCell(request.location());
        String rawType = request.values().get("valueType");
        String valueType = rawType == null || rawType.isBlank() ? "text" : rawType.trim().toLowerCase(Locale.ROOT);
        if (!VALUE_TYPES.contains(valueType)) {
            throw new SprigException("set_cell 的 values.valueType 仅支持 text/formula/number/boolean，收到: " + rawType);
        }
        if (request.expectedOldValue() == null) {
            throw new SprigException("set_cell 必须提供 expectedOldValue 以核对目标旧值（空单元格请传空字符串）");
        }
        String expected = TextSlicing.normalizeNewlines(request.expectedOldValue());
        if (request.newValue() == null) {
            throw new SprigException("set_cell 必须提供 newValue");
        }
        OdsCellSpec spec = buildSpec(valueType, request.newValue(), "set_cell");
        String key = target.sheetName() + "!" + OdfDom.coord(target.row(), target.col());
        List<String> warnings = new ArrayList<>();
        SetCellPlan plan;
        try (OdfContainer.Loaded loaded = OdfContainer.open(source, OdfKind.ODS)) {
            requireNoActiveContent(loaded);
            OdsBook book = OdsBook.build(loaded);
            OdsSheet sheet = book.require(target.sheetName());
            requireSimpleWritable(sheet);
            plan = prepareSetCell(book, sheet, source, target, valueType, spec, expected, key, warnings);
            applySetCell(loaded.contentDom(), plan, target, spec, warnings);
            OdfContainer.save(loaded.document(), tempOutput, OdfKind.ODS);
        }
        try (OdfContainer.Loaded reopened = OdfContainer.open(tempOutput, OdfKind.ODS)) {
            verifySetCell(reopened, tempOutput, target, valueType, spec, key, plan);
        }
        addSetCellWarnings(warnings, valueType, spec, plan);
        return setCellDraft(target, valueType, spec, key, plan, warnings);
    }

    /** 写入前预检：目标可写性、旧值/公式保护、原始样式与快照。 */
    private static SetCellPlan prepareSetCell(OdsBook book, OdsSheet sheet, Path source, OdsLocations.CellTarget target,
                                             String valueType, OdsCellSpec spec, String expected, String key,
                                             List<String> warnings) {
        OdsSheet.Located located = sheet.locate(target.row(), target.col());
        if (located == null) {
            throw new SprigException("目标行 " + target.row() + " 不存在：超出工作表已有行；请在已有行内写入，或用 append_row 在末尾追加新行");
        }
        boolean appendCells = located.cell() == null;
        if (located.covered()) {
            throw new SprigException("单元格 " + key + " 位于合并区域（被其它单元格覆盖），不能安全修改；首期不支持合并单元格写入");
        }
        if (located.rowSpan() > 1 || located.colSpan() > 1) {
            throw new SprigException("单元格 " + key + " 是合并单元格（跨 " + located.rowSpan() + " 行 " + located.colSpan()
                    + " 列），首期不支持修改合并单元格，已拒绝");
        }
        if (located.rowRepeat() > 1) {
            throw new SprigException("目标行位于重复行区域（number-rows-repeated=" + located.rowRepeat()
                    + "），首期不支持修改重复行，已拒绝；请先在表格软件中取消重复或拆分");
        }
        if (!appendCells && located.cellRepeat() > 1) {
            throw new SprigException("单元格 " + key + " 位于重复单元格区域（number-columns-repeated="
                    + located.cellRepeat() + "），首期不支持修改重复单元格，已拒绝；请先在表格软件中取消重复列");
        }
        if (appendCells && target.col() > OdsSheet.MAX_COLS) {
            throw new SprigException("目标列 " + target.col() + " 超过 " + OdsSheet.MAX_COLS + " 列写入上限");
        }
        String oldDisplay = appendCells ? "" : located.display();
        String oldFormula = appendCells ? null : located.formula();
        boolean oldContent = !appendCells && located.content();
        requireSetCellOldValue(oldFormula, oldDisplay, expected, valueType, key);
        if (!appendCells && !"formula".equals(valueType) && isComplexCellContent(located.cell())) {
            warnings.add("目标单元格原含多段或富文本内容，已整体替换为纯文本；单元格样式保留，段内局部格式未保留");
        }
        String styleBefore = appendCells
                ? OdfDom.attr(located.rowElement(), OdfDom.NS_TABLE, "default-cell-style-name")
                : OdfDom.attr(located.cell(), OdfDom.NS_TABLE, "style-name");
        OdsState.BookState before = OdsState.BookState.of(book, source);
        return new SetCellPlan(located, styleBefore, before, oldContent, appendCells, oldDisplay, oldFormula,
                before.totalFormulas());
    }

    private static void requireSetCellOldValue(String oldFormula, String oldDisplay, String expected,
                                               String valueType, String key) {
        if (oldFormula != null) {
            if (!"formula".equals(valueType)) {
                throw new SprigException("单元格 " + key + " 是公式单元格（当前公式: " + oldFormula
                        + "），默认不覆盖；仅 valueType=formula 且 expectedOldValue 等于公式原文时允许重写公式");
            }
            if (!expected.equals(oldFormula)) {
                throw new SprigException("公式单元格 " + key + " 的当前公式与 expectedOldValue 不一致，已拒绝修改（当前公式: "
                        + oldFormula + "）");
            }
        } else if (!expected.equals(oldDisplay)) {
            throw new SprigException("单元格 " + key + " 的当前显示值与 expectedOldValue 不一致，已拒绝修改（当前显示值: "
                    + snippet(oldDisplay) + "）");
        }
    }

    /** 按计划写入：已有单元格就地重写（保留样式/属性），或在行尾补空单元格后追加。 */
    private static void applySetCell(OdfFileDom dom, SetCellPlan plan, OdsLocations.CellTarget target,
                                     OdsCellSpec spec, List<String> warnings) {
        OdsSheet.Located located = plan.located();
        if (!plan.appendCells()) {
            writeCell(dom, located.cell(), spec);
            return;
        }
        Element rowElement = located.rowElement();
        int gap = target.col() - located.rowWidth() - 1;
        for (int c = located.rowWidth() + 1; c < target.col(); c++) {
            TableTableCellElement gapCell = dom.newOdfElement(TableTableCellElement.class);
            if (plan.styleBefore() != null && !plan.styleBefore().isBlank()) {
                OdfDom.setAttr(gapCell, OdfDom.NS_TABLE, "table", "style-name", plan.styleBefore());
            }
            rowElement.appendChild(gapCell);
        }
        rowElement.appendChild(newCell(dom, spec, plan.styleBefore()));
        warnings.add(gap > 0
                ? "目标列 " + target.col() + " 超出该行已有单元格，已在行尾补齐 " + gap + " 个空白单元格后写入"
                : "目标列 " + target.col() + " 超出该行已有单元格，已在行尾追加新单元格后写入");
    }

    /** 重开核对目标值/样式、非目标单元格、结构、合并区与媒体摘要。 */
    private static void verifySetCell(OdfContainer.Loaded reopened, Path tempOutput, OdsLocations.CellTarget target,
                                      String valueType, OdsCellSpec spec, String key, SetCellPlan plan) {
        OdsBook book = OdsBook.build(reopened);
        OdsSheet sheet = book.require(target.sheetName());
        OdsSheet.Located after = sheet.locate(target.row(), target.col());
        if (after == null || after.cell() == null || after.covered()) {
            throw new SprigException("修改后校验失败：目标单元格 " + key + " 缺失或被覆盖");
        }
        verifyCellValue(after, spec, key);
        String styleAfter = OdfDom.attr(after.cell(), OdfDom.NS_TABLE, "style-name");
        if (!Objects.equals(plan.styleBefore(), styleAfter)) {
            throw new SprigException("修改后校验失败：单元格 " + key + " 的样式（table:style-name）由 "
                    + plan.styleBefore() + " 变为 " + styleAfter);
        }
        OdsState.BookState before = plan.before();
        OdsState.BookState stateAfter = OdsState.BookState.of(book, tempOutput);
        OdsState.requireSameStructure(before, stateAfter, "set_cell ");
        OdsState.requireSameOtherCells(before, stateAfter, key, "set_cell ");
        int contentDelta = stateAfter.contentCounts().get(target.sheetName())
                - before.contentCounts().get(target.sheetName());
        int expectedDelta = (spec.empty() ? 0 : 1) - (plan.oldContent() ? 1 : 0);
        if (contentDelta != expectedDelta) {
            throw new SprigException("修改后校验失败：有内容单元格数量变化 " + contentDelta + " 与预期 " + expectedDelta + " 不一致");
        }
        int formulaDelta = stateAfter.formulaCounts().get(target.sheetName())
                - before.formulaCounts().get(target.sheetName());
        int expectedFormulaDelta = ("formula".equals(valueType) ? 1 : 0) - (plan.oldFormula() != null ? 1 : 0);
        if (formulaDelta != expectedFormulaDelta) {
            throw new SprigException("修改后校验失败：公式单元格数量变化 " + formulaDelta + " 与预期 " + expectedFormulaDelta + " 不一致");
        }
    }

    private static void addSetCellWarnings(List<String> warnings, String valueType, OdsCellSpec spec, SetCellPlan plan) {
        if ("formula".equals(valueType)) {
            warnings.add("已写入 OpenFormula 公式 " + spec.formula() + "；未计算结果，缓存值为空，需在表格软件中重新计算；公式缓存可能失效");
        }
        if (plan.totalFormulasBefore() > (plan.oldFormula() != null ? 1 : 0)) {
            warnings.add("工作表其它公式的缓存值来自上次保存，可能已失效；本次修改不会重算公式");
        }
    }

    private static DocumentMutationDraft setCellDraft(OdsLocations.CellTarget target, String valueType, OdsCellSpec spec,
                                                      String key, SetCellPlan plan, List<String> warnings) {
        List<String> invariants = new ArrayList<>();
        invariants.add("目标单元格 " + key + " 已写为" + describe(spec) + "（重新打开核对显示值/公式/类型）");
        invariants.add("单元格样式保持不变（table:style-name=" + (plan.styleBefore() == null ? "无" : plan.styleBefore()) + "）");
        invariants.add("其它单元格显示值与公式未变化（对比 " + (plan.before().cells().size() - (plan.oldContent() ? 1 : 0)) + " 个非目标内容单元格）");
        invariants.add("工作表名称/数量未变化（" + plan.before().names().size() + " 个），合并区域未变化");
        invariants.add("ZIP 媒体与嵌入对象条目未变化（" + plan.before().media().count() + " 个，摘要一致）");
        String summary = "已将工作表「" + target.sheetName() + "」的 " + OdfDom.coord(target.row(), target.col()) + " 由"
                + (plan.oldFormula() != null ? "公式 " + plan.oldFormula() : "「" + snippet(plan.oldDisplay()) + "」") + " 写为" + describe(spec)
                + "；保留单元格样式、合并区与其它单元格" + ("formula".equals(valueType) ? "；新公式未计算，缓存值为空" : "");
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    // ---------------------------------------------------------------- 规格构造与公用校验

    static OdsSheet.Layout requireSimpleWritable(OdsSheet sheet) {
        OdsSheet.Layout layout = sheet.layout();
        if (!layout.simpleRows()) {
            throw new SprigException("工作表「" + sheet.name()
                    + "」包含表头行或行分组（table:table-header-rows / table:table-row-group），首期仅支持简单行结构写入，已拒绝");
        }
        if (layout.usedRows() > OdsSheet.MAX_WRITE_ROWS || layout.contentCells() > OdsSheet.MAX_WRITE_CELLS) {
            throw new SprigException("工作表「" + sheet.name() + "」当前使用 " + layout.usedRows() + " 行、"
                    + layout.contentCells() + " 个有内容单元格，超过写入预算（" + OdsSheet.MAX_WRITE_ROWS + " 行 / "
                    + OdsSheet.MAX_WRITE_CELLS + " 单元格）；首期不支持修改大表，请拆分为较小工作表");
        }
        return layout;
    }

    static void requireNoActiveContent(OdfContainer.Loaded loaded) {
        if (loaded.activeContent()) {
            throw new SprigException("ODS 文档包含宏、脚本或其他活动内容，禁止写入；请先移除活动内容后再试");
        }
    }

    static OdsCellSpec buildSpec(String valueType, String newValue, String operation) {
        String normalized = TextSlicing.normalizeNewlines(newValue);
        if (normalized.length() > MAX_CELL_TEXT) {
            throw new SprigException(operation + " 的 newValue 超过 " + MAX_CELL_TEXT + " 字符单格上限");
        }
        return switch (valueType) {
            case "text" -> OdsCellSpec.text(normalized);
            case "number" -> {
                String trimmed = normalized.trim();
                if (!NUMBER.matcher(trimmed).matches()) {
                    throw new SprigException(operation + " 的 valueType=number 要求合法数字（如 90、-1.5），收到: " + newValue);
                }
                try {
                    if (!Double.isFinite(Double.parseDouble(trimmed))) {
                        throw new SprigException(operation + " 的数字超出可表示范围: " + newValue);
                    }
                } catch (NumberFormatException ex) {
                    throw new SprigException(operation + " 的数字不合法: " + newValue, ex);
                }
                yield OdsCellSpec.number(trimmed, trimmed);
            }
            case "boolean" -> {
                String trimmed = normalized.trim().toLowerCase(Locale.ROOT);
                if (!trimmed.equals("true") && !trimmed.equals("false")) {
                    throw new SprigException(operation + " 的 valueType=boolean 要求 true 或 false，收到: " + newValue);
                }
                yield OdsCellSpec.bool(trimmed.equals("true"));
            }
            case "formula" -> OdsCellSpec.formula(OdsFormula.toOpenFormula(normalized, operation));
            default -> throw new SprigException("不支持的 valueType: " + valueType);
        };
    }

    private static boolean isComplexCellContent(Element cell) {
        int paragraphs = 0;
        for (Element child : OdfDom.childElements(cell)) {
            if (OdfDom.is(child, OdfDom.NS_TEXT, "p", "h")) {
                paragraphs++;
                if (!OdfDom.childElements(child).isEmpty()) {
                    return true;
                }
            } else {
                return true;
            }
        }
        return paragraphs > 1;
    }

    private static String describe(OdsCellSpec spec) {
        return switch (spec.kind()) {
            case EMPTY -> "空内容";
            case TEXT -> "文本「" + snippet(spec.display()) + "」";
            case NUMBER -> "数字 " + spec.display();
            case BOOLEAN -> "布尔 " + spec.display();
            case FORMULA -> "公式 " + spec.formula();
        };
    }

    private static String snippet(String text) {
        return TextSlicing.singleLine(text, 30);
    }
}
