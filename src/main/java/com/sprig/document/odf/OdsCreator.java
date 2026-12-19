package com.sprig.document.odf;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.odftoolkit.odfdom.doc.OdfSpreadsheetDocument;
import org.odftoolkit.odfdom.dom.element.office.OfficeSpreadsheetElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableCellElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableColumnElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableRowElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** ODS 新建：解析 JSON 或 TSV/CSV，生成简单 table:table 结构，重开核对单元格显示值、类型与布局。 */
final class OdsCreator {

    private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_SHEETS = 50;
    private static final int MAX_NEW_VALUE_CHARS = 8_000_000;
    private static final int MAX_CELL_CHARS = 100_000;
    private static final Pattern DELIMITED_NUMBER = Pattern.compile("^-?(0|[1-9]\\d{0,14})(\\.\\d+)?$");
    private static final Pattern JSON_NUMBER = Pattern.compile("^-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?$");
    private static final String FORBIDDEN_NAME_CHARS = "/\\?*[]:!";

    private OdsCreator() {
    }

    record SheetInput(String name, List<List<OdsCellSpec>> rows) {
    }

    record Counts(int text, int number, int booleanCount) {
    }

    static DocumentMutationDraft create(Path source, Path tempOutput, DocumentMutationRequest request) {
        if (source != null) {
            throw new SprigException("create 操作不接受已有源文件；修改已有 ODS 请使用 set_cell 或 append_row");
        }
        String raw = request.newValue();
        if (raw == null || raw.isBlank()) {
            throw new SprigException("新建 ODS 需要提供 newValue：JSON（{\"sheets\":[{\"name\":\"数据\",\"rows\":[[...]]}]}）或 TSV/CSV 文本");
        }
        if (raw.length() > MAX_NEW_VALUE_CHARS) {
            throw new SprigException("newValue 超过 " + MAX_NEW_VALUE_CHARS + " 字符上限，请拆分为多个较小文件");
        }
        boolean json = raw.stripLeading().startsWith("{");
        List<SheetInput> inputs = json ? parseJson(raw) : parseDelimited(raw);
        Counts counts = countCells(inputs);
        buildAndSave(inputs, tempOutput);
        verify(inputs, tempOutput);
        List<String> warnings = new ArrayList<>();
        if (!json) {
            warnings.add("TSV/CSV 输入按内容自动识别：数字 " + counts.number() + " 个、布尔 " + counts.booleanCount()
                    + " 个，其余为文本；需要精确控制类型请使用 JSON 输入");
        }
        List<String> invariants = new ArrayList<>();
        invariants.add("工作表数为 " + inputs.size() + "，名称与顺序为 " + String.join("、", inputs.stream().map(SheetInput::name).toList()));
        invariants.add("各工作表行数、列位置与非空单元格显示值/类型与输入一致（重新打开核对）");
        invariants.add("共写入文本 " + counts.text() + " 个、数字 " + counts.number() + " 个、布尔 " + counts.booleanCount()
                + " 个；无公式、无合并、无宏");
        invariants.add("每个工作表含 table:table-column 与逐行 table:table-cell，可由 ODFDOM 重新打开");
        StringBuilder summary = new StringBuilder("已新建 ODS 工作簿 ").append(request.effectiveTarget()).append("：")
                .append(inputs.size()).append(" 个工作表");
        for (SheetInput input : inputs) {
            int cols = input.rows().stream().mapToInt(List::size).max().orElse(0);
            summary.append("；「").append(input.name()).append("」").append(input.rows().size()).append(" 行 × ")
                    .append(cols).append(" 列");
        }
        summary.append("；共 ").append(counts.text() + counts.number() + counts.booleanCount()).append(" 个有内容单元格");
        return new DocumentMutationDraft(summary.toString(), warnings, invariants);
    }

    // ---------------------------------------------------------------- JSON 输入

    private static List<SheetInput> parseJson(String raw) {
        JsonNode root;
        try {
            root = MAPPER.readTree(raw);
        } catch (Exception ex) {
            throw new SprigException("newValue 不是合法 JSON（请检查引号、逗号与括号）: " + OdfContainer.message(ex), ex);
        }
        if (root == null || !root.isObject()) {
            throw new SprigException("JSON 顶层必须是对象：{\"sheets\":[{\"name\":\"数据\",\"rows\":[[...]]}]}");
        }
        root.fieldNames().forEachRemaining(field -> {
            if (!"sheets".equals(field)) {
                throw new SprigException("JSON 顶层仅支持 sheets 字段，发现未知字段: " + field);
            }
        });
        JsonNode sheets = root.get("sheets");
        if (sheets == null || !sheets.isArray() || sheets.isEmpty()) {
            throw new SprigException("JSON 必须包含非空 sheets 数组：{\"sheets\":[{\"name\":\"数据\",\"rows\":[[...]]}]}");
        }
        if (sheets.size() > MAX_SHEETS) {
            throw new SprigException("工作表数量 " + sheets.size() + " 超过 " + MAX_SHEETS + " 个上限");
        }
        List<SheetInput> inputs = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        long totalCells = 0;
        for (int s = 0; s < sheets.size(); s++) {
            JsonNode sheet = sheets.get(s);
            if (!sheet.isObject()) {
                throw new SprigException("sheets[" + s + "] 必须是对象（含 name、rows）");
            }
            sheet.fieldNames().forEachRemaining(field -> {
                if (!"name".equals(field) && !"rows".equals(field)) {
                    throw new SprigException("工作表对象仅支持 name、rows 字段，发现未知字段: " + field);
                }
            });
            JsonNode nameNode = sheet.get("name");
            if (nameNode == null || !nameNode.isTextual()) {
                throw new SprigException("sheets[" + s + "].name 必须是字符串");
            }
            String name = validateSheetName(nameNode.textValue(), seenNames);
            JsonNode rowsNode = sheet.get("rows");
            if (rowsNode == null || !rowsNode.isArray()) {
                throw new SprigException("工作表「" + name + "」的 rows 必须是二维数组（每行是单元格数组）");
            }
            if (rowsNode.size() > OdsSheet.MAX_WRITE_ROWS) {
                throw new SprigException("工作表「" + name + "」行数 " + rowsNode.size() + " 超过 " + OdsSheet.MAX_WRITE_ROWS + " 行写入预算");
            }
            List<List<OdsCellSpec>> rows = new ArrayList<>();
            for (int r = 0; r < rowsNode.size(); r++) {
                JsonNode rowNode = rowsNode.get(r);
                if (!rowNode.isArray()) {
                    throw new SprigException("工作表「" + name + "」第 " + (r + 1) + " 行必须是数组");
                }
                if (rowNode.size() > OdsSheet.MAX_COLS) {
                    throw new SprigException("工作表「" + name + "」第 " + (r + 1) + " 行有 " + rowNode.size()
                            + " 列，超过 " + OdsSheet.MAX_COLS + " 列上限");
                }
                totalCells += rowNode.size();
                if (totalCells > OdsSheet.MAX_WRITE_CELLS) {
                    throw new SprigException("工作簿单元格总数超过 " + OdsSheet.MAX_WRITE_CELLS + " 个写入预算，请拆分文件");
                }
                List<OdsCellSpec> row = new ArrayList<>();
                for (int c = 0; c < rowNode.size(); c++) {
                    row.add(jsonCell(rowNode.get(c), name, r + 1, c + 1));
                }
                rows.add(row);
            }
            inputs.add(new SheetInput(name, rows));
        }
        return inputs;
    }

    private static OdsCellSpec jsonCell(JsonNode node, String sheet, int row, int col) {
        String where = "工作表「" + sheet + "」" + OdfDom.coord(row, col);
        if (node == null || node.isNull()) {
            return OdsCellSpec.blank();
        }
        if (node.isTextual()) {
            String text = TextSlicing.normalizeNewlines(node.textValue());
            if (text.length() > MAX_CELL_CHARS) {
                throw new SprigException(where + " 文本超过 " + MAX_CELL_CHARS + " 字符上限");
            }
            return OdsCellSpec.text(text);
        }
        if (node.isNumber()) {
            String display = node.asText();
            double value = node.doubleValue();
            if (!Double.isFinite(value) || !JSON_NUMBER.matcher(display).matches()) {
                throw new SprigException(where + " 的数字不合法或超出可表示范围: " + display);
            }
            return OdsCellSpec.number(display, display);
        }
        if (node.isBoolean()) {
            return OdsCellSpec.bool(node.booleanValue());
        }
        throw new SprigException(where + " 仅支持字符串、数字、布尔或 null，不支持对象/数组；公式请写入后用 set_cell 设置");
    }

    // ---------------------------------------------------------------- TSV/CSV 输入

    private static List<SheetInput> parseDelimited(String raw) {
        String text = TextSlicing.normalizeNewlines(raw);
        char delimiter = detectDelimiter(text);
        List<List<String>> records = parseRecords(text, delimiter);
        if (records.isEmpty()) {
            throw new SprigException("newValue 没有可解析的 TSV/CSV 数据");
        }
        if (records.size() > OdsSheet.MAX_WRITE_ROWS) {
            throw new SprigException("TSV/CSV 行数 " + records.size() + " 超过 " + OdsSheet.MAX_WRITE_ROWS + " 行写入预算");
        }
        List<List<OdsCellSpec>> rows = new ArrayList<>();
        long totalCells = 0;
        for (int r = 0; r < records.size(); r++) {
            List<String> fields = records.get(r);
            if (fields.size() > OdsSheet.MAX_COLS) {
                throw new SprigException("TSV/CSV 第 " + (r + 1) + " 行有 " + fields.size() + " 列，超过 " + OdsSheet.MAX_COLS + " 列上限");
            }
            totalCells += fields.size();
            if (totalCells > OdsSheet.MAX_WRITE_CELLS) {
                throw new SprigException("TSV/CSV 单元格总数超过 " + OdsSheet.MAX_WRITE_CELLS + " 个写入预算，请拆分文件");
            }
            List<OdsCellSpec> row = new ArrayList<>();
            for (String field : fields) {
                if (field.length() > MAX_CELL_CHARS) {
                    throw new SprigException("TSV/CSV 第 " + (r + 1) + " 行存在超过 " + MAX_CELL_CHARS + " 字符的单元格");
                }
                row.add(autoDetect(field));
            }
            rows.add(row);
        }
        Set<String> names = new HashSet<>();
        String name = validateSheetName("Sheet1", names);
        return List.of(new SheetInput(name, rows));
    }

    private static OdsCellSpec autoDetect(String raw) {
        if (raw == null || raw.isEmpty()) {
            return OdsCellSpec.blank();
        }
        String trimmed = raw.trim();
        if (trimmed.equalsIgnoreCase("true") || trimmed.equalsIgnoreCase("false")) {
            return OdsCellSpec.bool(Boolean.parseBoolean(trimmed.toLowerCase(Locale.ROOT)));
        }
        if (raw.equals(trimmed) && DELIMITED_NUMBER.matcher(trimmed).matches()) {
            try {
                if (Double.isFinite(Double.parseDouble(trimmed))) {
                    return OdsCellSpec.number(trimmed, trimmed);
                }
            } catch (NumberFormatException ignored) {
                // 超出 double 范围则按文本保留。
            }
        }
        return OdsCellSpec.text(raw);
    }

    private static char detectDelimiter(String text) {
        int tabs = 0;
        int commas = 0;
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (!quoted) {
                if (ch == '\t') {
                    tabs++;
                } else if (ch == ',') {
                    commas++;
                } else if (ch == '\n') {
                    break;
                }
            }
        }
        return tabs > 0 && tabs >= commas ? '\t' : ',';
    }

    private static List<List<String>> parseRecords(String text, char delimiter) {
        List<List<String>> records = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean quotedField = false;
        int i = 0;
        while (i < text.length()) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i += 2;
                        continue;
                    }
                    inQuotes = false;
                    i++;
                    continue;
                }
                field.append(ch);
                i++;
                continue;
            }
            if (ch == '"' && field.length() == 0 && !quotedField) {
                inQuotes = true;
                quotedField = true;
                i++;
                continue;
            }
            if (ch == delimiter) {
                row.add(field.toString());
                field.setLength(0);
                quotedField = false;
                i++;
                continue;
            }
            if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(field.toString());
                field.setLength(0);
                quotedField = false;
                records.add(row);
                row = new ArrayList<>();
                i++;
                continue;
            }
            field.append(ch);
            i++;
        }
        if (inQuotes) {
            throw new SprigException("TSV/CSV 中存在未闭合的双引号，无法解析；请转义为两个双引号或补全引号");
        }
        if (field.length() > 0 || !row.isEmpty() || quotedField) {
            row.add(field.toString());
            records.add(row);
        }
        while (!records.isEmpty()) {
            List<String> last = records.get(records.size() - 1);
            if (last.size() == 1 && last.get(0).isEmpty()) {
                records.remove(records.size() - 1);
            } else {
                break;
            }
        }
        return records;
    }

    private static String validateSheetName(String raw, Set<String> seenLower) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new SprigException("工作表名称不能为空");
        }
        if (name.length() > 64) {
            throw new SprigException("工作表名称过长（" + name.length() + " 字符），请控制在 64 字符以内: " + name);
        }
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch < 0x20 || ch == 0x7F) {
                throw new SprigException("工作表名称不能包含控制字符: " + raw);
            }
            if (FORBIDDEN_NAME_CHARS.indexOf(ch) >= 0) {
                throw new SprigException("工作表名称不能包含 / \\ ? * [ ] : ! 等字符: " + name);
            }
        }
        if (name.startsWith("'") || name.endsWith("'")) {
            throw new SprigException("工作表名称不能以单引号开头或结尾: " + name);
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (!seenLower.add(lower)) {
            throw new SprigException("工作表名称重复（不区分大小写）: " + name + "；请使用唯一名称");
        }
        return name;
    }

    private static Counts countCells(List<SheetInput> inputs) {
        int text = 0;
        int number = 0;
        int bool = 0;
        for (SheetInput input : inputs) {
            for (List<OdsCellSpec> row : input.rows()) {
                for (OdsCellSpec spec : row) {
                    switch (spec.kind()) {
                        case TEXT -> text++;
                        case NUMBER -> number++;
                        case BOOLEAN -> bool++;
                        default -> {
                        }
                    }
                }
            }
        }
        return new Counts(text, number, bool);
    }

    // ---------------------------------------------------------------- 生成与核对

    private static void buildAndSave(List<SheetInput> inputs, Path tempOutput) {
        OdfSpreadsheetDocument document = null;
        try {
            document = OdfSpreadsheetDocument.newSpreadsheetDocument();
            OfficeSpreadsheetElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                    root.removeChild(child);
                }
            }
            for (SheetInput input : inputs) {
                TableTableElement table = dom.newOdfElement(TableTableElement.class);
                OdfDom.setAttr(table, OdfDom.NS_TABLE, "table", "name", input.name());
                int columns = 1;
                for (List<OdsCellSpec> row : input.rows()) {
                    columns = Math.max(columns, row.size());
                }
                TableTableColumnElement column = dom.newOdfElement(TableTableColumnElement.class);
                OdfDom.setAttr(column, OdfDom.NS_TABLE, "table", "number-columns-repeated", String.valueOf(columns));
                table.appendChild(column);
                for (List<OdsCellSpec> rowSpec : input.rows()) {
                    TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
                    if (rowSpec.isEmpty()) {
                        row.appendChild(dom.newOdfElement(TableTableCellElement.class));
                    } else {
                        for (OdsCellSpec spec : rowSpec) {
                            row.appendChild(OdsWriter.newCell(dom, spec, null));
                        }
                    }
                    table.appendChild(row);
                }
                root.appendChild(table);
            }
            OdfContainer.save(document, tempOutput, OdfKind.ODS);
            document.close();
            document = null;
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException("新建 ODS 文档失败: " + OdfContainer.message(ex), ex);
        } finally {
            if (document != null) {
                try {
                    document.close();
                } catch (RuntimeException ignored) {
                    // 已失败路径，释放失败不覆盖原始异常。
                }
            }
        }
    }

    private static void verify(List<SheetInput> inputs, Path tempOutput) {
        try (OdfContainer.Loaded loaded = OdfContainer.open(tempOutput, OdfKind.ODS)) {
            OdsBook book = OdsBook.build(loaded);
            List<String> expectedNames = inputs.stream().map(SheetInput::name).toList();
            if (!expectedNames.equals(book.names())) {
                throw new SprigException("新建 ODS 校验失败：工作表名称/顺序期望 " + expectedNames + "，实际 " + book.names());
            }
            for (int s = 0; s < inputs.size(); s++) {
                SheetInput input = inputs.get(s);
                OdsSheet sheet = book.sheet(s);
                OdsSheet.Layout layout = sheet.layout();
                if (sheet.rowElements().size() != input.rows().size()) {
                    throw new SprigException("新建 ODS 校验失败：工作表「" + input.name() + "」行数期望 "
                            + input.rows().size() + "，实际 " + sheet.rowElements().size());
                }
                int expectedContent = 0;
                for (int r = 0; r < input.rows().size(); r++) {
                    List<OdsCellSpec> row = input.rows().get(r);
                    for (int c = 0; c < row.size(); c++) {
                        OdsCellSpec spec = row.get(c);
                        OdsSheet.Located located = sheet.locate(r + 1, c + 1);
                        if (located == null || located.cell() == null) {
                            throw new SprigException("新建 ODS 校验失败：工作表「" + input.name() + "」" + OdfDom.coord(r + 1, c + 1) + " 缺失");
                        }
                        if (!spec.empty()) {
                            expectedContent++;
                        }
                        OdsWriter.verifyCellValue(located, spec, input.name() + "!" + OdfDom.coord(r + 1, c + 1));
                    }
                }
                if (layout.contentCells() != expectedContent || layout.formulaCount() != 0 || layout.merges() != 0) {
                    throw new SprigException("新建 ODS 校验失败：工作表「" + input.name() + "」内容计数/公式/合并与预期不一致");
                }
            }
        }
    }
}
