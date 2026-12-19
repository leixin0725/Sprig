package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.dom.element.table.TableTableRowElement;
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

/** ODS append_row：解析 rowValues、定位/拆分空白行或追加新行，重开核对新行与全部原有单元格不变量。 */
final class OdsAppender {

    private static final int MAX_CELL_TEXT = OdsWriter.MAX_CELL_TEXT;
    private static final java.util.Set<String> APPEND_TYPES = java.util.Set.of("auto", "text", "formula", "number", "boolean");

    private OdsAppender() {
    }

    // ---------------------------------------------------------------- append_row

    private record AppendPlan(String sheetName, List<OdsCellSpec> specs, int nonEmpty, int targetRow,
                              OdsState.BookState before) {
    }

    static DocumentMutationDraft appendRow(Path source, Path tempOutput, DocumentMutationRequest request) {
        String sheetName = OdsLocations.parseSheetOnly(request.location());
        String valueType = appendValueType(request.values().get("valueType"));
        List<OdsCellSpec> specs = appendSpecs(request.rowValues(), valueType);
        int nonEmpty = countNonEmpty(specs);
        int formulaCount = countKind(specs, OdsCellSpec.Kind.FORMULA);
        List<String> warnings = new ArrayList<>();
        AppendPlan plan;
        try (OdfContainer.Loaded loaded = OdfContainer.open(source, OdfKind.ODS)) {
            plan = prepareAppend(loaded, source, tempOutput, sheetName, specs, nonEmpty, warnings);
        }
        try (OdfContainer.Loaded reopened = OdfContainer.open(tempOutput, OdfKind.ODS)) {
            verifyAppend(reopened, tempOutput, plan, formulaCount);
        }
        addAppendWarnings(warnings, valueType, formulaCount, plan);
        return appendDraft(plan, formulaCount, warnings);
    }

    private static String appendValueType(String rawType) {
        String valueType = rawType == null || rawType.isBlank() ? "auto" : rawType.trim().toLowerCase(Locale.ROOT);
        if (!APPEND_TYPES.contains(valueType)) {
            throw new SprigException("append_row 的 values.valueType 仅支持 auto/text/formula/number/boolean，收到: " + rawType);
        }
        return valueType;
    }

    private static List<OdsCellSpec> appendSpecs(List<String> rowValues, String valueType) {
        if (rowValues == null || rowValues.isEmpty()) {
            throw new SprigException("append_row 必须提供非空的 rowValues 列表（按列顺序）");
        }
        if (rowValues.size() > OdsSheet.MAX_COLS) {
            throw new SprigException("rowValues 有 " + rowValues.size() + " 列，超过 " + OdsSheet.MAX_COLS + " 列上限");
        }
        List<OdsCellSpec> specs = new ArrayList<>();
        for (int i = 0; i < rowValues.size(); i++) {
            String value = rowValues.get(i);
            if (value == null) {
                throw new SprigException("rowValues[" + i + "] 不能为 null");
            }
            specs.add(appendSpec(valueType, value, i));
        }
        return specs;
    }

    private static int countNonEmpty(List<OdsCellSpec> specs) {
        int count = 0;
        for (OdsCellSpec spec : specs) {
            if (!spec.empty()) {
                count++;
            }
        }
        return count;
    }

    /** 打开源文件：校验可写性/预算、快照原文、定位或创建目标行并保存临时输出。 */
    private static AppendPlan prepareAppend(OdfContainer.Loaded loaded, Path source, Path tempOutput, String sheetName,
                                            List<OdsCellSpec> specs, int nonEmpty, List<String> warnings) {
        OdsWriter.requireNoActiveContent(loaded);
        OdsBook book = OdsBook.build(loaded);
        OdsSheet sheet = book.require(sheetName);
        OdsSheet.Layout layout = OdsWriter.requireSimpleWritable(sheet);
        int targetRow = layout.usedRows() + 1;
        if (targetRow > OdsSheet.MAX_WRITE_ROWS) {
            throw new SprigException("追加后行号为 " + targetRow + "，超过 " + OdsSheet.MAX_WRITE_ROWS
                    + " 行写入预算（当前使用 " + layout.usedRows() + " 行）；首期不支持修改大表，请拆分为较小工作表");
        }
        if (layout.contentCells() + nonEmpty > OdsSheet.MAX_WRITE_CELLS) {
            throw new SprigException("追加后有内容单元格将达到 " + (layout.contentCells() + nonEmpty) + " 个，超过 "
                    + OdsSheet.MAX_WRITE_CELLS + " 个写入预算；请拆分为较小工作表");
        }
        OdsState.BookState before = OdsState.BookState.of(book, source);
        OdfFileDom dom = loaded.contentDom();
        Element rowElement = locateOrCreateAppendRow(dom, sheet, targetRow, specs, warnings);
        OdfContainer.save(loaded.document(), tempOutput, OdfKind.ODS);
        if (rowElement == null) {
            throw new IllegalStateException("追加行元素创建失败");
        }
        return new AppendPlan(sheetName, specs, nonEmpty, targetRow, before);
    }

    /** 重开核对新行目标值、原有单元格、结构/合并区/媒体与计数增量。 */
    private static void verifyAppend(OdfContainer.Loaded reopened, Path tempOutput, AppendPlan plan, int formulaCount) {
        OdsBook book = OdsBook.build(reopened);
        OdsSheet sheet = book.require(plan.sheetName());
        for (int c = 1; c <= plan.specs().size(); c++) {
            OdsSheet.Located located = sheet.locate(plan.targetRow(), c);
            if (located == null || located.cell() == null || located.covered()) {
                throw new SprigException("追加后校验失败：第 " + plan.targetRow() + " 行第 " + c + " 列单元格缺失");
            }
            OdsWriter.verifyCellValue(located, plan.specs().get(c - 1),
                    plan.sheetName() + "!" + OdfDom.coord(plan.targetRow(), c));
        }
        OdsState.BookState after = OdsState.BookState.of(book, tempOutput);
        OdsState.requireSameStructure(plan.before(), after, "append_row ");
        Map<String, String> expectedNew = new LinkedHashMap<>();
        for (int c = 1; c <= plan.specs().size(); c++) {
            OdsCellSpec spec = plan.specs().get(c - 1);
            if (!spec.empty()) {
                expectedNew.put(plan.sheetName() + "!" + OdfDom.coord(plan.targetRow(), c), OdsState.cellValue(spec));
            }
        }
        for (Map.Entry<String, String> entry : plan.before().cells().entrySet()) {
            if (!Objects.equals(entry.getValue(), after.cells().get(entry.getKey()))) {
                throw new SprigException("追加后校验失败：原有单元格 " + entry.getKey() + " 的显示值或公式发生变化");
            }
        }
        Map<String, String> actualNew = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : after.cells().entrySet()) {
            if (!plan.before().cells().containsKey(entry.getKey())) {
                actualNew.put(entry.getKey(), entry.getValue());
            }
        }
        if (!expectedNew.equals(actualNew)) {
            throw new SprigException("追加后校验失败：新增单元格集合或内容与预期不一致（期望 " + expectedNew.keySet()
                    + "，实际 " + actualNew.keySet() + "）");
        }
        int contentDelta = after.contentCounts().get(plan.sheetName()) - plan.before().contentCounts().get(plan.sheetName());
        if (contentDelta != plan.nonEmpty()) {
            throw new SprigException("追加后校验失败：有内容单元格增加 " + contentDelta + " 个，与预期 " + plan.nonEmpty() + " 不一致");
        }
        int formulaDelta = after.formulaCounts().get(plan.sheetName()) - plan.before().formulaCounts().get(plan.sheetName());
        if (formulaDelta != formulaCount) {
            throw new SprigException("追加后校验失败：公式单元格增加 " + formulaDelta + " 个，与预期 " + formulaCount + " 不一致");
        }
    }

    private static void addAppendWarnings(List<String> warnings, String valueType, int formulaCount, AppendPlan plan) {
        if ("auto".equals(valueType) && formulaCount > 0) {
            warnings.add("valueType=auto：以 = 开头（或 of:=）的 " + formulaCount + " 个值已按公式写入；其余按文本写入");
        }
        if (formulaCount > 0) {
            warnings.add("已追加 " + formulaCount + " 个公式（OpenFormula）；未计算结果，缓存值为空，需在表格软件中重新计算；公式缓存可能失效");
        }
        if (plan.before().totalFormulas() > 0) {
            warnings.add("原有公式单元格的缓存值来自上次保存，可能已失效；本次追加不会重算公式");
        }
    }

    private static DocumentMutationDraft appendDraft(AppendPlan plan, int formulaCount, List<String> warnings) {
        List<String> invariants = new ArrayList<>();
        invariants.add("新行位于第 " + plan.targetRow() + " 行（原使用范围末行之后），" + plan.specs().size() + " 个单元格位置已写入");
        invariants.add("追加单元格显示值/公式/类型与 rowValues 一致（文本 " + countKind(plan.specs(), OdsCellSpec.Kind.TEXT)
                + "、数字 " + countKind(plan.specs(), OdsCellSpec.Kind.NUMBER) + "、布尔 " + countKind(plan.specs(), OdsCellSpec.Kind.BOOLEAN)
                + "、公式 " + formulaCount + "、空 " + countKind(plan.specs(), OdsCellSpec.Kind.EMPTY) + "）");
        invariants.add("原有 " + plan.before().cells().size() + " 个内容单元格的显示值与公式未变化");
        invariants.add("工作表名称/数量未变化（" + plan.before().names().size() + " 个），合并区域未变化，ZIP 媒体条目未变化（"
                + plan.before().media().count() + " 个）");
        String summary = "已向工作表「" + plan.sheetName() + "」追加第 " + plan.targetRow() + " 行：" + plan.specs().size() + " 个单元格（文本 "
                + countKind(plan.specs(), OdsCellSpec.Kind.TEXT) + "、数字 " + countKind(plan.specs(), OdsCellSpec.Kind.NUMBER)
                + "、布尔 " + countKind(plan.specs(), OdsCellSpec.Kind.BOOLEAN) + "、公式 " + formulaCount + "、空 "
                + countKind(plan.specs(), OdsCellSpec.Kind.EMPTY) + "）；原有单元格与工作表结构未变化"
                + (formulaCount > 0 ? "；公式未计算，缓存值为空" : "");
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    /** 定位或创建追加目标行：复用原有空白行、拆分重复空白行，或在末尾追加新行。 */
    private static Element locateOrCreateAppendRow(OdfFileDom dom, OdsSheet sheet, int targetRow,
                                                   List<OdsCellSpec> specs, List<String> warnings) {
        List<Element> rows = sheet.rowElements();
        long logicalRow = 0;
        Element covering = null;
        int coveringStart = 0;
        int coveringRepeat = 0;
        for (Element row : rows) {
            int repeat = OdfDom.countAttr(row, OdfDom.NS_TABLE, "number-rows-repeated", 1, OdsSheet.MAX_ROW_REPEAT,
                    "工作表「" + sheet.name() + "」的行重复数");
            long first = logicalRow + 1;
            long last = logicalRow + repeat;
            if (targetRow >= first && targetRow <= last) {
                covering = row;
                coveringStart = (int) first;
                coveringRepeat = repeat;
                break;
            }
            if (first > targetRow) {
                break;
            }
            logicalRow += repeat;
        }
        if (covering == null) {
            Element container = rows.isEmpty() ? sheet.element() : OdfDom.parentElement(rows.get(rows.size() - 1));
            Element template = rows.isEmpty() ? null : rows.get(rows.size() - 1);
            TableTableRowElement newRow = newDataRow(dom, specs, template);
            container.appendChild(newRow);
            return newRow;
        }
        if (!isBlankRow(covering)) {
            throw new SprigException("追加目标行 " + targetRow + " 所在行已有内容或合并结构，无法安全追加");
        }
        if (coveringRepeat == 1) {
            while (covering.getFirstChild() != null) {
                covering.removeChild(covering.getFirstChild());
            }
            fillRow(dom, covering, specs, OdfDom.attr(covering, OdfDom.NS_TABLE, "default-cell-style-name"));
            warnings.add("已使用第 " + targetRow + " 行原有空白行写入追加内容");
            return covering;
        }
        Element parent = OdfDom.parentElement(covering);
        int before = targetRow - coveringStart;
        int after = coveringRepeat - before - 1;
        if (before > 0) {
            Element beforeClone = (Element) covering.cloneNode(true);
            setRepeat(beforeClone, before);
            parent.insertBefore(beforeClone, covering);
        }
        TableTableRowElement newRow = newDataRow(dom, specs, covering);
        parent.insertBefore(newRow, covering);
        if (after > 0) {
            setRepeat(covering, after);
        } else {
            parent.removeChild(covering);
        }
        warnings.add("目标行位于重复空白行区域（number-rows-repeated=" + coveringRepeat
                + "），已拆分重复空白行后追加到第 " + targetRow + " 行；其余重复行仍为空白");
        return newRow;
    }

    private static TableTableRowElement newDataRow(OdfFileDom dom, List<OdsCellSpec> specs, Element template) {
        TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
        String style = null;
        if (template != null) {
            copyRowAttributes(template, row);
            style = OdfDom.attr(template, OdfDom.NS_TABLE, "default-cell-style-name");
        }
        fillRow(dom, row, specs, style);
        return row;
    }

    private static void fillRow(OdfFileDom dom, Element row, List<OdsCellSpec> specs, String cellStyle) {
        for (OdsCellSpec spec : specs) {
            row.appendChild(OdsWriter.newCell(dom, spec, cellStyle));
        }
    }

    private static void copyRowAttributes(Element source, Element target) {
        NamedNodeMap attributes = source.getAttributes();
        for (int i = 0; i < attributes.getLength(); i++) {
            Node attribute = attributes.item(i);
            String local = attribute.getLocalName() == null ? attribute.getNodeName() : attribute.getLocalName();
            if ("number-rows-repeated".equals(local)) {
                continue;
            }
            if (attribute.getNamespaceURI() != null) {
                target.setAttributeNS(attribute.getNamespaceURI(), attribute.getNodeName(), attribute.getNodeValue());
            } else {
                target.setAttribute(attribute.getNodeName(), attribute.getNodeValue());
            }
        }
    }

    private static void setRepeat(Element row, int repeat) {
        if (repeat <= 1) {
            OdfDom.removeAttr(row, OdfDom.NS_TABLE, "number-rows-repeated");
        } else {
            OdfDom.setAttr(row, OdfDom.NS_TABLE, "table", "number-rows-repeated", String.valueOf(repeat));
        }
    }

    private static boolean isBlankRow(Element row) {
        for (Element child : OdfDom.childElements(row)) {
            boolean origin = OdfDom.is(child, OdfDom.NS_TABLE, "table-cell");
            boolean covered = OdfDom.is(child, OdfDom.NS_TABLE, "covered-table-cell");
            if (!origin && !covered) {
                continue;
            }
            if (covered || OdsSheet.hasContent(child)) {
                return false;
            }
            if (OdfTable.spanned(child, "number-columns-spanned", OdsSheet.MAX_COLS, "跨列数") > 1
                    || OdfTable.spanned(child, "number-rows-spanned", OdsSheet.MAX_ROWS, "跨行数") > 1) {
                return false;
            }
        }
        return true;
    }


    private static OdsCellSpec appendSpec(String valueType, String value, int index) {
        String where = "rowValues[" + index + "]";
        if (value.length() > MAX_CELL_TEXT) {
            throw new SprigException("append_row 的 " + where + " 超过 " + MAX_CELL_TEXT + " 字符单格上限");
        }
        String normalized = TextSlicing.normalizeNewlines(value);
        return switch (valueType) {
            case "auto" -> {
                if (value.startsWith("=") || value.regionMatches(true, 0, "of:=", 0, 4)) {
                    yield OdsCellSpec.formula(OdsFormula.toOpenFormula(value, "append_row " + where));
                }
                yield OdsCellSpec.text(normalized);
            }
            case "text" -> OdsCellSpec.text(normalized);
            case "formula" -> OdsCellSpec.formula(OdsFormula.toOpenFormula(value, "append_row " + where));
            default -> {
                try {
                    yield OdsWriter.buildSpec(valueType, value, "append_row " + where);
                } catch (SprigException ex) {
                    throw new SprigException(ex.getMessage(), ex);
                }
            }
        };
    }


    private static int countKind(List<OdsCellSpec> specs, OdsCellSpec.Kind kind) {
        int count = 0;
        for (OdsCellSpec spec : specs) {
            if (spec.kind() == kind) {
                count++;
            }
        }
        return count;
    }


    private static String snippet(String text) {
        return TextSlicing.singleLine(text, 30);
    }
}
