package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.dom.element.text.TextLineBreakElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODT 写入：新建、简单单段替换、简单单格替换；修改前核对旧值，修改后重新打开逐项校验不变量。 */
final class OdtMutator {

    private static final int MAX_TEXT_CHARS = 2_000_000;
    private static final Pattern PARAGRAPH_LOCATION = Pattern.compile("^paragraph:([1-9]\\d{0,6})$");
    private static final Pattern CELL_LOCATION = Pattern.compile(
            "^table:([1-9]\\d{0,6})!([A-Za-z]{1,3}[1-9]\\d{0,6})$");

    private OdtMutator() {
    }

    static DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentMutationRequest request) {
        String operation = request.operation().trim().toLowerCase(Locale.ROOT);
        return switch (operation) {
            case "create" -> OdtCreator.create(source, tempOutput, request);
            case "replace_paragraph" -> replaceParagraph(source, tempOutput, request);
            case "set_table_cell" -> setTableCell(source, tempOutput, request);
            default -> throw new SprigException("ODT 不支持操作 " + request.operation()
                    + "（支持 create、replace_paragraph、set_table_cell）");
        };
    }

    // ---------------------------------------------------------------- replace_paragraph

    private static DocumentMutationDraft replaceParagraph(Path source, Path tempOutput, DocumentMutationRequest request) {
        Matcher matcher = PARAGRAPH_LOCATION.matcher(request.location());
        if (!matcher.matches()) {
            throw new SprigException("replace_paragraph 需要 location=paragraph:N（单个段落），当前: " + request.location());
        }
        int index = Integer.parseInt(matcher.group(1));
        String expectedOld = requireExpectedOldValue(request, "replace_paragraph");
        String newValue = requireNewValue(request, "replace_paragraph");
        String normalizedNew = TextSlicing.normalizeNewlines(newValue);
        if (normalizedNew.length() > MAX_TEXT_CHARS) {
            throw new SprigException("newValue 超过 " + MAX_TEXT_CHARS + " 字符上限，请拆分内容");
        }
        String beforeMedia;
        DocState before;
        String oldText;
        String styleName;
        int headingLevel;
        try (OdfContainer.Loaded loaded = OdfContainer.open(source, OdfKind.ODT)) {
            requireNoActiveContent(loaded);
            OdtModel model = OdtModel.build(loaded);
            OdtModel.Paragraph paragraph = model.paragraph(index);
            oldText = paragraph.text();
            styleName = paragraph.styleName();
            headingLevel = paragraph.headingLevel();
            if (!oldText.equals(expectedOld)) {
                throw new SprigException("段落 paragraph:" + index + " 的当前内容与 expectedOldValue 不一致，已拒绝修改（当前内容: "
                        + snippet(oldText) + "）");
            }
            List<String> complex = unsupportedInlineChildren(paragraph.element());
            if (!complex.isEmpty()) {
                throw new SprigException("段落 paragraph:" + index + " 含内联格式或复杂元素（" + String.join("、", complex)
                        + "），首期仅支持简单单文本段落替换，已拒绝；请在办公软件中手动编辑");
            }
            before = DocState.of(model, source);
            replaceContent(loaded.contentDom(), paragraph.element(), normalizedNew);
            OdfContainer.save(loaded.document(), tempOutput, OdfKind.ODT);
            beforeMedia = before.media().digest();
        }
        try (OdfContainer.Loaded reopened = OdfContainer.open(tempOutput, OdfKind.ODT)) {
            OdtModel after = OdtModel.build(reopened);
            OdtModel.Paragraph paragraph = after.paragraph(index);
            if (!normalizedNew.equals(paragraph.text())) {
                throw new SprigException("修改后校验失败：paragraph:" + index + " 的文本与新值不一致");
            }
            if (paragraph.headingLevel() != headingLevel || !java.util.Objects.equals(styleName, paragraph.styleName())) {
                throw new SprigException("修改后校验失败：paragraph:" + index + " 的段落样式或标题级别发生变化");
            }
            DocState afterState = DocState.of(after, tempOutput);
            compareExceptParagraph(before, afterState, index);
            if (!beforeMedia.equals(afterState.media().digest())) {
                throw new SprigException("修改后校验失败：嵌入媒体或对象条目发生变化");
            }
        }
        List<String> warnings = new ArrayList<>();
        if (normalizedNew.contains("\n")) {
            warnings.add("newValue 含换行，已写为段内换行（text:line-break），段落数不变；如需拆成多段请在办公软件中操作");
        }
        List<String> invariants = new ArrayList<>();
        invariants.add("目标段落 paragraph:" + index + " 文本已精确更新为新值（含段内换行）");
        invariants.add("段落样式与标题级别保持不变（style-name=" + (styleName == null ? "无" : styleName) + "）");
        invariants.add("段落总数仍为 " + before.paragraphs() + "，其它段落文本未变化");
        invariants.add("表格内容未变化（" + before.tables() + " 个表格，共 " + before.tableCells().size() + " 个源单元格）");
        invariants.add("嵌入媒体与对象条目未变化（" + before.media().count() + " 个条目，摘要一致）");
        String summary = "已将 paragraph:" + index + " 由「" + snippet(oldText) + "」替换为「" + snippet(normalizedNew)
                + "」（" + oldText.length() + " → " + normalizedNew.length() + " 字符），保留段落样式与文档结构";
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    // ---------------------------------------------------------------- set_table_cell

    private static DocumentMutationDraft setTableCell(Path source, Path tempOutput, DocumentMutationRequest request) {
        Matcher matcher = CELL_LOCATION.matcher(request.location());
        if (!matcher.matches()) {
            throw new SprigException("set_table_cell 需要 location=table:T!A1（单个单元格，不支持范围或 @offset），当前: "
                    + request.location());
        }
        int tableIndex = Integer.parseInt(matcher.group(1));
        OdfDom.CellRef ref = OdfDom.parseCellRef(matcher.group(2));
        String expectedOld = requireExpectedOldValue(request, "set_table_cell");
        String newValue = requireNewValue(request, "set_table_cell");
        String normalizedNew = TextSlicing.normalizeNewlines(newValue);
        if (normalizedNew.length() > MAX_TEXT_CHARS) {
            throw new SprigException("newValue 超过 " + MAX_TEXT_CHARS + " 字符上限，请拆分内容");
        }
        OdfTable.GridCell target;
        String oldText;
        String styleName;
        DocState before;
        Element targetElement;
        String targetKey = "table:" + tableIndex + "!" + OdfDom.coord(ref.row(), ref.col());
        try (OdfContainer.Loaded loaded = OdfContainer.open(source, OdfKind.ODT)) {
            requireNoActiveContent(loaded);
            OdtModel model = OdtModel.build(loaded);
            OdfTable.Grid grid = model.table(tableIndex).grid();
            target = grid.cell(ref.row(), ref.col());
            if (target == null || target.covered()) {
                throw new SprigException("单元格 " + targetKey + " 位于合并区域或被覆盖，不能安全修改；首期不支持合并单元格写入");
            }
            if (target.element() == null) {
                throw new SprigException("单元格 " + targetKey + " 不存在（超出表格 " + grid.rows() + " 行 × " + grid.cols()
                        + " 列范围或为补齐的空位），无法定位写入");
            }
            if (target.merged()) {
                throw new SprigException("单元格 " + targetKey + " 是合并单元格（跨 " + target.rowSpan() + " 行 " + target.colSpan()
                        + " 列），首期不支持修改合并单元格，已拒绝");
            }
            targetElement = target.element();
            Element rowElement = OdfDom.parentElement(targetElement);
            int rowRepeat = OdfDom.countAttr(rowElement, OdfDom.NS_TABLE, "number-rows-repeated", 1, OdfTable.MAX_ROWS,
                    "目标行重复数");
            int cellRepeat = OdfDom.countAttr(targetElement, OdfDom.NS_TABLE, "number-columns-repeated", 1, OdfTable.MAX_COLS,
                    "目标单元格列重复数");
            if (rowRepeat > 1 || cellRepeat > 1) {
                throw new SprigException("单元格 " + targetKey + " 位于重复行/列（number-rows-repeated=" + rowRepeat
                        + "，number-columns-repeated=" + cellRepeat + "），首期不支持修改重复单元格，已拒绝");
            }
            oldText = target.text();
            if (!oldText.equals(expectedOld)) {
                throw new SprigException("单元格 " + targetKey + " 的当前内容与 expectedOldValue 不一致，已拒绝修改（当前内容: "
                        + snippet(oldText) + "）");
            }
            validateSimpleCell(targetElement, targetKey, oldText);
            styleName = OdfDom.attr(targetElement, OdfDom.NS_TABLE, "style-name");
            before = DocState.of(model, source);
            writeSimpleCell(loaded.contentDom(), targetElement, normalizedNew);
            OdfContainer.save(loaded.document(), tempOutput, OdfKind.ODT);
        }
        try (OdfContainer.Loaded reopened = OdfContainer.open(tempOutput, OdfKind.ODT)) {
            OdtModel after = OdtModel.build(reopened);
            OdfTable.Grid gridAfter = after.table(tableIndex).grid();
            OdfTable.GridCell cellAfter = gridAfter.cell(ref.row(), ref.col());
            if (cellAfter == null || cellAfter.covered() || !normalizedNew.equals(cellAfter.text())) {
                throw new SprigException("修改后校验失败：单元格 " + targetKey + " 的文本与新值不一致");
            }
            if (cellAfter.merged() || cellAfter.rowSpan() != target.rowSpan() || cellAfter.colSpan() != target.colSpan()) {
                throw new SprigException("修改后校验失败：单元格 " + targetKey + " 的合并属性发生变化");
            }
            String styleAfter = OdfDom.attr(cellAfter.element(), OdfDom.NS_TABLE, "style-name");
            if (!java.util.Objects.equals(styleName, styleAfter)) {
                throw new SprigException("修改后校验失败：单元格 " + targetKey + " 的样式（table:style-name）发生变化");
            }
            DocState afterState = DocState.of(after, tempOutput);
            compareExceptCell(before, afterState, targetKey);
            if (!before.media().digest().equals(afterState.media().digest())) {
                throw new SprigException("修改后校验失败：嵌入媒体或对象条目发生变化");
            }
        }
        List<String> warnings = new ArrayList<>();
        if (normalizedNew.contains("\n")) {
            warnings.add("newValue 含换行，已写为单段内的换行（text:line-break），单元格仍为单段结构");
        }
        List<String> invariants = new ArrayList<>();
        invariants.add("目标单元格 " + targetKey + " 文本已精确更新为新值");
        invariants.add("单元格样式保持不变（table:style-name=" + (styleName == null ? "无" : styleName) + "）");
        invariants.add("单元格未处于重复行/列或合并区域；表格结构未变化（" + before.tables() + " 个表格）");
        invariants.add("其它单元格、正文段落与标题未变化（" + before.paragraphs() + " 段）");
        invariants.add("嵌入媒体与对象条目未变化（" + before.media().count() + " 个条目，摘要一致）");
        String summary = "已将单元格 " + targetKey + " 由「" + snippet(oldText) + "」替换为「" + snippet(normalizedNew)
                + "」（" + oldText.length() + " → " + normalizedNew.length() + " 字符），保留单元格样式、合并结构与文档其余内容";
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    // ---------------------------------------------------------------- 公共 DOM 写入与校验辅助

    private static String requireExpectedOldValue(DocumentMutationRequest request, String operation) {
        if (request.expectedOldValue() == null) {
            throw new SprigException(operation + " 必须提供 expectedOldValue 以核对目标原文，已拒绝修改");
        }
        return TextSlicing.normalizeNewlines(request.expectedOldValue());
    }

    private static String requireNewValue(DocumentMutationRequest request, String operation) {
        if (request.newValue() == null) {
            throw new SprigException(operation + " 必须提供 newValue");
        }
        return request.newValue();
    }

    private static void requireNoActiveContent(OdfContainer.Loaded loaded) {
        if (loaded.activeContent()) {
            throw new SprigException("ODT 文档包含宏、脚本或其他活动内容，禁止写入；请先移除活动内容后再试");
        }
    }

    /** 返回不允许出现的段内子元素标签（只允许纯文本与 text:s/tab/line-break/soft-page-break）。 */
    private static List<String> unsupportedInlineChildren(Element paragraph) {
        List<String> found = new ArrayList<>();
        for (Node child = paragraph.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
                continue;
            }
            if (child.getNodeType() != Node.ELEMENT_NODE) {
                continue;
            }
            Element element = (Element) child;
            boolean allowed = OdfDom.is(element, OdfDom.NS_TEXT, "s", "tab", "line-break", "soft-page-break");
            if (!allowed) {
                String name = OdfDom.local(element);
                if (!found.contains(name)) {
                    found.add(name);
                }
            }
        }
        return found;
    }

    private static void validateSimpleCell(Element cell, String key, String oldText) {
        List<Element> elementChildren = OdfDom.childElements(cell);
        for (Node child = cell.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child.getNodeType() == Node.TEXT_NODE && !child.getNodeValue().isBlank()) {
                throw new SprigException("单元格 " + key + " 含直接文本节点而非单一 text:p，结构异常，已拒绝修改");
            }
        }
        if (elementChildren.isEmpty()) {
            if (!oldText.isEmpty()) {
                throw new SprigException("单元格 " + key + " 仅含数值/公式缓存属性而无单一段落，首期不支持修改，已拒绝");
            }
            return;
        }
        if (elementChildren.size() != 1 || !OdfDom.is(elementChildren.get(0), OdfDom.NS_TEXT, "p")) {
            List<String> names = elementChildren.stream().map(OdfDom::local).distinct().toList();
            throw new SprigException("单元格 " + key + " 含多段或复杂内容（" + String.join("、", names)
                    + "），首期仅支持简单单段单元格修改，已拒绝");
        }
        List<String> complex = unsupportedInlineChildren(elementChildren.get(0));
        if (!complex.isEmpty()) {
            throw new SprigException("单元格 " + key + " 的段落含内联格式或复杂元素（" + String.join("、", complex)
                    + "），首期仅支持简单单段单元格修改，已拒绝");
        }
    }

    private static void writeSimpleCell(OdfFileDom dom, Element cell, String newValue) {
        Element paragraph = OdfDom.firstChild(cell, OdfDom.NS_TEXT, "p");
        if (paragraph == null) {
            TextPElement created = dom.newOdfElement(TextPElement.class);
            cell.appendChild(created);
            paragraph = created;
        }
        replaceContent(dom, paragraph, newValue);
        for (String attribute : List.of("value-type", "value", "string-value", "boolean-value", "date-value",
                "time-value", "currency")) {
            if (cell.hasAttributeNS(OdfDom.NS_OFFICE, attribute)) {
                cell.removeAttributeNS(OdfDom.NS_OFFICE, attribute);
            }
        }
    }

    /** 清空段落/单元格段落内容并按换行写入 text:line-break；保留段落自身属性（样式等）。 */
    private static void replaceContent(OdfFileDom dom, Element paragraph, String text) {
        while (paragraph.getFirstChild() != null) {
            paragraph.removeChild(paragraph.getFirstChild());
        }
        appendTextWithBreaks(dom, paragraph, text);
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

    private static String snippet(String text) {
        return TextSlicing.singleLine(text, 36);
    }

    record DocState(int paragraphs, List<String> paragraphTexts, List<Integer> headingLevels,
                    int tables, Map<String, String> tableCells, List<String> tableShapes,
                    OdfContainer.MediaDigest media) {
        static DocState of(OdtModel model, Path file) {
            List<String> texts = new ArrayList<>();
            List<Integer> levels = new ArrayList<>();
            for (OdtModel.Paragraph paragraph : model.paragraphs()) {
                texts.add(paragraph.text());
                levels.add(paragraph.headingLevel());
            }
            Map<String, String> cells = new LinkedHashMap<>();
            List<String> shapes = new ArrayList<>();
            for (OdtModel.TableItem table : model.tables()) {
                OdfTable.Grid grid = table.grid();
                shapes.add(grid.rows() + "x" + grid.cols() + "/" + grid.merges());
                for (int r = 1; r <= grid.rows(); r++) {
                    for (OdfTable.GridCell cell : grid.row(r)) {
                        if (cell.covered() || cell.element() == null) {
                            continue;
                        }
                        cells.put("table:" + table.index() + "!" + OdfDom.coord(r, cell.col()), cell.text());
                    }
                }
            }
            return new DocState(texts.size(), texts, levels, model.tables().size(), cells, shapes,
                    OdfContainer.mediaDigest(file));
        }
    }

    private static void compareExceptParagraph(DocState before, DocState after, int exceptIndex) {
        if (before.paragraphs() != after.paragraphs()) {
            throw new SprigException("修改后校验失败：段落总数由 " + before.paragraphs() + " 变为 " + after.paragraphs());
        }
        for (int i = 0; i < before.paragraphTexts().size(); i++) {
            int oneBased = i + 1;
            if (oneBased == exceptIndex) {
                continue;
            }
            if (!before.paragraphTexts().get(i).equals(after.paragraphTexts().get(i))) {
                throw new SprigException("修改后校验失败：非目标段落 paragraph:" + oneBased + " 的文本发生变化");
            }
            if (!before.headingLevels().get(i).equals(after.headingLevels().get(i))) {
                throw new SprigException("修改后校验失败：paragraph:" + oneBased + " 的标题级别发生变化");
            }
        }
        if (!before.tableShapes().equals(after.tableShapes()) || !before.tableCells().equals(after.tableCells())) {
            throw new SprigException("修改后校验失败：表格内容或结构发生变化");
        }
    }

    private static void compareExceptCell(DocState before, DocState after, String targetKey) {
        if (!before.paragraphTexts().equals(after.paragraphTexts())
                || !before.headingLevels().equals(after.headingLevels())) {
            throw new SprigException("修改后校验失败：正文段落或标题发生变化");
        }
        if (!before.tableShapes().equals(after.tableShapes())) {
            throw new SprigException("修改后校验失败：表格行列结构或合并区域发生变化");
        }
        if (before.tableCells().size() != after.tableCells().size()) {
            throw new SprigException("修改后校验失败：表格源单元格数量发生变化");
        }
        for (Map.Entry<String, String> entry : before.tableCells().entrySet()) {
            if (entry.getKey().equals(targetKey)) {
                continue;
            }
            String other = after.tableCells().get(entry.getKey());
            if (!entry.getValue().equals(other)) {
                throw new SprigException("修改后校验失败：非目标单元格 " + entry.getKey() + " 的内容发生变化");
            }
        }
    }
}
