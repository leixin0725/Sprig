package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import javax.xml.namespace.QName;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DOCX 简单表格单元格写入：table:T!A1（或 R1C1）定位逻辑网格中的普通单元格。
 *
 * <p>仅接受“单个段落、最多一个简单 run、无合并/嵌套/域/批注/修订/超链接/图片/换行”的单元格。
 * 只改 run 文本节点，保留 tcPr、段落 pPr 与原 run 的 rPr；重开核对目标、其余单元格、表格结构、样式与 ZIP 摘要。</p>
 */
final class WordCellEditor {

    private static final Pattern LOCATION = Pattern.compile("^table:(\\d+)!(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern R1C1_REFERENCE = Pattern.compile("^[Rr](\\d+)[Cc](\\d+)$");
    private static final Pattern A1_REFERENCE = Pattern.compile("^([A-Za-z]{1,4})(\\d+)$");
    private static final int SUMMARY_CLIP = 40;

    private WordCellEditor() {
    }

    private record Target(int table, int row, int col, String address, String rawReference) {
        String location() {
            return "table:" + table + "!" + address;
        }
    }

    private record CellShape(boolean acceptable, String reason, XWPFParagraph paragraph, XWPFRun run, String text) {
    }

    private record Edit(byte[] documentXml, int tableNumber, int row, int col, String address,
                        int physicalRow, int physicalCol, int beforeRunCount,
                        String beforeTcPrXml, String beforePPrXml, String beforeRPrXml, String beforeStyleId,
                        String oldText, String newText,
                        WordSnapshots.DocumentSnapshot beforeSnapshot, WordContainer.ZipDigest beforeZip) {
    }

    static DocumentMutationDraft edit(Path source, Path tempOutput, DocumentMutationRequest request) {
        validateRequest(request);
        Target target = parseLocation(request.location());
        WordRevisions.requireWritable(source);
        WordContainer.ZipDigest beforeZip = WordContainer.digest(source);
        Edit edit;
        try (XWPFDocument document = WordContainer.open(source)) {
            edit = apply(document, target, request.expectedOldValue(), request.newValue(), beforeZip);
        } catch (java.io.IOException ex) {
            throw new SprigException("读取 DOCX 失败: " + ex.getMessage(), ex);
        }
        WordContainer.replaceDocumentEntry(source, tempOutput, edit.documentXml());
        WordContainer.ZipDigest afterZip = WordContainer.digest(tempOutput);
        String zipInvariant = WordContainer.verifyOnlyEntryChanged(edit.beforeZip(), afterZip,
                WordContainer.DOCUMENT_ENTRY);
        requireNoNewRevisionOrActivity(tempOutput);
        try (XWPFDocument reopened = WordContainer.open(tempOutput)) {
            verifyReopened(reopened, edit);
        } catch (java.io.IOException ex) {
            throw new SprigException("重开校验 DOCX 失败: " + ex.getMessage(), ex);
        }
        return draft(edit, zipInvariant);
    }

    private static Edit apply(XWPFDocument document, Target target, String oldValue, String newValue,
                              WordContainer.ZipDigest beforeZip) {
        List<XWPFTable> tables = document.getTables();
        if (target.table() > tables.size()) {
            throw new SprigException("表格 " + target.table() + " 不存在（文档共 " + tables.size() + " 个表格）；未做任何修改");
        }
        XWPFTable table = tables.get(target.table() - 1);
        WordTableGrid grid = WordTableGrid.analyze(table, target.table());
        if (target.row() > grid.rows() || target.col() > grid.cols()) {
            throw new SprigException("单元格 " + target.location() + " 超出表格 " + target.table() + " 的范围（"
                    + grid.rows() + " 行 × " + grid.cols() + " 列）；未做任何修改");
        }
        WordTableGrid.LogicalCell logical = grid.logical(target.row(), target.col());
        if (logical.covered()) {
            throw new SprigException("单元格 " + target.location() + " 位于合并单元格区域（锚点 table:" + target.table()
                    + "!" + logical.anchorAddress() + "），合并单元格不支持写入；未做任何修改");
        }
        if (logical.merged()) {
            throw new SprigException("单元格 " + target.location()
                    + " 是合并单元格（跨行/跨列），不支持写入；请先在 Word 中取消合并或改用 replace_text；未做任何修改");
        }
        if (logical.physicalRow() < 0 || logical.physicalCol() < 0) {
            throw new SprigException("单元格 " + target.location()
                    + " 在文档中没有对应物理单元格（表格行长度不一致），不支持写入；未做任何修改");
        }
        XWPFTableRow physicalRow = table.getRow(logical.physicalRow());
        XWPFTableCell cell = physicalRow.getTableCells().get(logical.physicalCol());
        CellShape shape = analyzeCell(cell);
        if (!shape.acceptable()) {
            throw new SprigException("单元格 " + target.location() + " 为复杂结构：" + shape.reason()
                    + "；仅支持单个段落、最多一个简单 run 的纯文本单元格；未做任何修改");
        }
        String oldText = shape.text();
        if (!oldText.equals(oldValue)) {
            throw new SprigException("旧值不一致：单元格 " + target.location() + " 当前文本为『" + display(oldText)
                    + "』，与 expectedOldValue『" + display(oldValue) + "』不一致；未做任何修改");
        }
        XWPFParagraph paragraph = shape.paragraph();
        XWPFRun run = shape.run();
        String beforeTcPrXml = WordXml.xmlOf(cell.getCTTc().getTcPr());
        String beforePPrXml = WordXml.xmlOf(paragraph.getCTP().getPPr());
        String beforeRPrXml = run == null ? "" : WordXml.xmlOf(run.getCTR().getRPr());
        String beforeStyleId = WordXml.styleId(paragraph);
        int beforeRunCount = run == null ? 0 : 1;
        WordSnapshots.DocumentSnapshot beforeSnapshot = WordSnapshots.capture(document);
        if (run == null) {
            if (!newValue.isEmpty()) {
                XWPFRun created = paragraph.createRun();
                created.setText(newValue);
            }
        } else {
            WordXml.replaceRunText(run, newValue);
        }
        if (!newValue.equals(WordTableGrid.cellText(cell))) {
            throw new SprigException("单元格替换校验失败：写入后单元格文本与预期不一致，已中止（源文件未改动）");
        }
        byte[] xml = WordContainer.serializeDocument(document);
        return new Edit(xml, target.table(), target.row(), target.col(), target.address(),
                logical.physicalRow(), logical.physicalCol(), beforeRunCount,
                beforeTcPrXml, beforePPrXml, beforeRPrXml, beforeStyleId,
                oldText, newValue, beforeSnapshot, beforeZip);
    }

    private static CellShape analyzeCell(XWPFTableCell cell) {
        List<String> problems = new ArrayList<>();
        int paragraphCount = 0;
        for (QName name : WordXml.childElements(cell.getCTTc())) {
            String local = name.getLocalPart();
            if (!WordXml.inWordNamespace(name)) {
                problems.add("含其他命名空间元素 " + local);
            } else if (local.equals("tcPr")) {
                continue;
            } else if (local.equals("p")) {
                paragraphCount++;
            } else if (local.equals("tbl")) {
                problems.add("含嵌套表格（w:tbl）");
            } else {
                problems.add("含" + WordXml.labelOf(local));
            }
        }
        if (paragraphCount != 1) {
            problems.add("包含 " + paragraphCount + " 个段落（仅支持单个段落）");
        }
        if (!problems.isEmpty()) {
            return new CellShape(false, String.join("、", new LinkedHashSet<>(problems)), null, null, "");
        }
        XWPFParagraph paragraph = cell.getParagraphs().get(0);
        int runCount = 0;
        for (QName name : WordXml.childElements(paragraph.getCTP())) {
            String local = name.getLocalPart();
            if (!WordXml.inWordNamespace(name)) {
                problems.add("段落含其他命名空间元素 " + local);
            } else if (local.equals("pPr") || local.equals("bookmarkStart") || local.equals("bookmarkEnd")
                    || local.equals("proofErr") || local.equals("permStart") || local.equals("permEnd")) {
                continue;
            } else if (local.equals("r")) {
                runCount++;
            } else {
                problems.add("段落含" + WordXml.labelOf(local));
            }
        }
        if (runCount > 1) {
            problems.add("包含 " + runCount + " 个 run（仅支持最多一个简单 run）");
        }
        XWPFRun run = null;
        if (runCount == 1) {
            List<XWPFRun> runs = paragraph.getRuns();
            if (runs.size() != 1) {
                problems.add("段落 run 数与结构不一致");
            } else {
                run = runs.get(0);
                for (QName name : WordXml.childElements(run.getCTR())) {
                    String local = name.getLocalPart();
                    if (!WordXml.inWordNamespace(name)) {
                        problems.add("run 内含其他命名空间元素 " + local);
                    } else if (local.equals("rPr") || local.equals("t") || local.equals("lastRenderedPageBreak")) {
                        continue;
                    } else {
                        problems.add("run 内含" + WordXml.labelOf(local));
                    }
                }
            }
        }
        if (!problems.isEmpty()) {
            return new CellShape(false, String.join("、", new LinkedHashSet<>(problems)), null, null, "");
        }
        String text = paragraph.getText() == null ? "" : paragraph.getText();
        String runText = run == null ? "" : (run.text() == null ? "" : run.text());
        if (!text.equals(runText)) {
            return new CellShape(false, "段落可见文本与 run 文本不一致（可能含未识别的复杂结构）", null, null, "");
        }
        return new CellShape(true, "", paragraph, run, text);
    }

    private static void verifyReopened(XWPFDocument reopened, Edit edit) {
        WordSnapshots.DocumentSnapshot after = WordSnapshots.capture(reopened);
        WordSnapshots.DocumentSnapshot before = edit.beforeSnapshot();
        if (!after.paragraphTexts().equals(before.paragraphTexts())) {
            throw new SprigException("写入校验失败：正文段落文本发生变化，已中止");
        }
        if (after.tables().size() != before.tables().size()) {
            throw new SprigException("写入校验失败：表格数由 " + before.tables().size() + " 变为 "
                    + after.tables().size() + "，已中止");
        }
        int tableIndex = edit.tableNumber() - 1;
        for (int t = 0; t < before.tables().size(); t++) {
            WordSnapshots.TableSnapshot oldTable = before.tables().get(t);
            WordSnapshots.TableSnapshot newTable = after.tables().get(t);
            if (oldTable.rows() != newTable.rows() || oldTable.cols() != newTable.cols()
                    || !oldTable.physicalCellsPerRow().equals(newTable.physicalCellsPerRow())
                    || !oldTable.mergeMarks().equals(newTable.mergeMarks())) {
                throw new SprigException("写入校验失败：表格 " + (t + 1) + " 的行列数、物理单元格数或合并标记发生变化，已中止");
            }
            if (oldTable.physicalTexts().size() != newTable.physicalTexts().size()) {
                throw new SprigException("写入校验失败：表格 " + (t + 1) + " 的物理单元格数发生变化，已中止");
            }
            for (int i = 0; i < oldTable.physicalTexts().size(); i++) {
                boolean target = t == tableIndex && i == targetPhysicalIndex(oldTable, edit);
                String expected = target ? edit.newText() : oldTable.physicalTexts().get(i);
                if (!Objects.equals(expected, newTable.physicalTexts().get(i))) {
                    throw new SprigException("写入校验失败：表格 " + (t + 1) + " 第 " + (i + 1) + " 个物理单元格文本"
                            + (target ? "（目标单元格未按新值写入）" : "（非目标单元格发生变化）") + "，已中止");
                }
            }
        }
        XWPFTable reopenedTable = reopened.getTables().get(tableIndex);
        XWPFTableCell cell = reopenedTable.getRow(edit.physicalRow()).getTableCells().get(edit.physicalCol());
        if (!edit.newText().equals(WordTableGrid.cellText(cell))) {
            throw new SprigException("写入校验失败：重开后目标单元格文本与预期不一致，已中止");
        }
        if (cell.getParagraphs().size() != 1) {
            throw new SprigException("写入校验失败：目标单元格段落数发生变化，已中止");
        }
        XWPFParagraph paragraph = cell.getParagraphs().get(0);
        List<XWPFRun> runs = paragraph.getRuns();
        int expectedRuns = edit.beforeRunCount() == 0 ? (edit.newText().isEmpty() ? 0 : 1) : 1;
        if (runs.size() != expectedRuns) {
            throw new SprigException("写入校验失败：目标单元格 run 数由 " + edit.beforeRunCount() + " 变为 "
                    + runs.size() + "，已中止");
        }
        if (edit.beforeRunCount() == 1
                && !edit.beforeRPrXml().equals(WordXml.xmlOf(runs.get(0).getCTR().getRPr()))) {
            throw new SprigException("写入校验失败：目标 run 的字符样式（rPr）发生变化，已中止");
        }
        if (!edit.beforePPrXml().equals(WordXml.xmlOf(paragraph.getCTP().getPPr()))) {
            throw new SprigException("写入校验失败：目标段落的段落样式（pPr）发生变化，已中止");
        }
        if (!edit.beforeStyleId().equals(WordXml.styleId(paragraph))) {
            throw new SprigException("写入校验失败：目标段落样式 ID 发生变化，已中止");
        }
        if (!edit.beforeTcPrXml().equals(WordXml.xmlOf(cell.getCTTc().getTcPr()))) {
            throw new SprigException("写入校验失败：目标单元格属性（tcPr）发生变化，已中止");
        }
    }

    private static int targetPhysicalIndex(WordSnapshots.TableSnapshot table, Edit edit) {
        int index = edit.physicalCol();
        for (int r = 0; r < edit.physicalRow(); r++) {
            index += table.physicalCellsPerRow().get(r);
        }
        return index;
    }

    private static void requireNoNewRevisionOrActivity(Path tempOutput) {
        ContainerSecurity.ZipReport report = WordContainer.requireDocx(tempOutput);
        if (report.activeContent()) {
            throw new SprigException("写入校验失败：结果文档检测到宏/ActiveX/嵌入对象等新增活动内容，已中止");
        }
        WordRevisions.Scan scan = WordRevisions.scan(tempOutput);
        if (scan.hasRevisions()) {
            throw new SprigException("写入校验失败：结果文档检测到修订标记或修订跟踪，已中止");
        }
    }

    private static DocumentMutationDraft draft(Edit edit, String zipInvariant) {
        WordSnapshots.DocumentSnapshot before = edit.beforeSnapshot();
        int totalCells = before.tables().stream().mapToInt(table -> table.physicalTexts().size()).sum();
        int otherCells = Math.max(0, totalCells - 1);
        String oldDisplay = edit.oldText().isEmpty() ? "（空）" : clip(edit.oldText());
        String newDisplay = edit.newText().isEmpty() ? "（空）" : clip(edit.newText());
        String summary = "表格 " + edit.tableNumber() + "!" + edit.address() + " 从『" + oldDisplay + "』改为『"
                + newDisplay + "』，其余单元格与表格结构不变";
        List<String> warnings = new ArrayList<>();
        warnings.add("仅替换目标单元格的单段纯文本，保留单元格 tcPr、段落 pPr 与原 run 的 rPr 样式；"
                + "不重算公式、域或目录/引用缓存");
        warnings.add("合并单元格、嵌套表格、多段/多 run、含域/批注/修订/超链接/图片/制表符/换行的单元格不支持写入；新值不能含换行或控制字符");
        Set<String> invariants = new LinkedHashSet<>();
        String tableCount = String.valueOf(before.tables().size());
        invariants.add("重开核对：表格 " + edit.tableNumber() + "!" + edit.address() + " 文本已由『" + oldDisplay
                + "』变为『" + newDisplay + "』，目标单元格仍为单个段落");
        invariants.add("重开核对：其余 " + otherCells + " 个单元格文本逐项未变（共 " + totalCells + " 个物理单元格）");
        invariants.add("重开核对：表格数 " + tableCount + " 与各表格行数、逻辑列数、物理单元格数、合并标记均未变");
        invariants.add("重开核对：目标单元格 tcPr、段落 pPr、原 run 的 rPr 与段落样式 ID 未变");
        invariants.add(zipInvariant);
        invariants.add("重开后核对：未检测到修订（w:ins/w:del/trackRevisions），未检测到宏/ActiveX/嵌入对象等活动内容");
        return new DocumentMutationDraft(summary, warnings, List.copyOf(invariants));
    }

    private static void validateRequest(DocumentMutationRequest request) {
        if (request.expectedOldValue() == null) {
            throw new SprigException("expectedOldValue 不能为空：需提供目标单元格当前文本；空单元格请传空字符串 \"\"");
        }
        if (request.newValue() == null) {
            throw new SprigException("缺少 newValue：请给出替换后的文本（允许空字符串，表示清空单元格）");
        }
        String newValue = request.newValue();
        for (int i = 0; i < newValue.length(); i++) {
            char ch = newValue.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t' || Character.isISOControl(ch)) {
                throw new SprigException("newValue 不能包含换行、制表符或其他控制字符；set_table_cell 仅支持单行纯文本单元格，"
                        + "多行内容请先在 Word 中拆分为多个段落");
            }
        }
    }

    private static Target parseLocation(String location) {
        String raw = location == null ? "" : location.trim();
        if (raw.isEmpty()) {
            throw new SprigException("set_table_cell 需要 location（如 table:1!B2 或 table:1!R1C2）；未做任何修改");
        }
        Matcher matcher = LOCATION.matcher(raw);
        if (!matcher.matches()) {
            throw new SprigException("无法解析单元格定位: " + raw + "（示例 table:1!B2、table:1!R1C2；不支持整表或区域）");
        }
        int table;
        try {
            table = Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ex) {
            throw new SprigException("表格序号无效: " + raw, ex);
        }
        if (table <= 0) {
            throw new SprigException("表格序号必须为正整数: " + raw);
        }
        String reference = matcher.group(2).trim();
        if (reference.contains(":") || reference.contains("-") || reference.contains(",")) {
            throw new SprigException("set_table_cell 仅支持单个单元格定位（如 table:" + table + "!B2 或 table:" + table
                    + "!R1C2），不支持区域或列表: " + raw);
        }
        int row;
        int col;
        Matcher rc = R1C1_REFERENCE.matcher(reference);
        if (rc.matches()) {
            row = positive(rc.group(1), raw);
            col = positive(rc.group(2), raw);
        } else {
            Matcher a1 = A1_REFERENCE.matcher(reference);
            if (!a1.matches()) {
                throw new SprigException("无法解析单元格引用 '" + reference + "'（" + raw + "）；示例 table:1!B2 或 table:1!R1C2");
            }
            row = positive(a1.group(2), raw);
            try {
                col = WordTableGrid.columnIndex(a1.group(1));
            } catch (IllegalArgumentException ex) {
                throw new SprigException("无法解析列字母 '" + a1.group(1) + "'（" + raw + "）；仅支持 A-Z 列字母", ex);
            }
        }
        return new Target(table, row, col, WordTableGrid.address(row, col), reference);
    }

    private static int positive(String raw, String location) {
        try {
            int value = Integer.parseInt(raw);
            if (value <= 0) {
                throw new SprigException("单元格行号/列号必须为正整数: " + location);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new SprigException("单元格行号/列号无效: " + location, ex);
        }
    }

    private static String clip(String value) {
        return TextSlicing.clip(value, SUMMARY_CLIP);
    }

    private static String display(String value) {
        if (value == null || value.isEmpty()) {
            return "（空）";
        }
        return clip(value.replace("\r", " ").replace("\n", " ").replace("\t", " "));
    }
}
