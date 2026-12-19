package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentMutationRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 新建 XLSX 的输入解析：优先 newValue 的 JSON（{"sheets":[{"name":"数据","rows":[...]}]}），
 * 否则取 values.sheets 的 JSON；非 JSON 文本按 TSV/CSV 纯文本解析为单张 Sheet1（含引号、转义引号与内嵌换行）。
 * TSV/CSV 字段一律按文本写入并保留前导零；首行只是普通数据，不套用表头样式。
 */
final class XlsxCreatePayload {

    static final String PLAIN_SHEET_NAME = "Sheet1";

    private XlsxCreatePayload() {
    }

    /** 单元格输入：text / number / bool 至多一个非空；全空或空字符串表示留空（不创建单元格）。 */
    record CellData(String text, Double number, Boolean bool) {
        static final CellData EMPTY = new CellData(null, null, null);

        boolean isEmpty() {
            return (text != null && text.isEmpty()) || (text == null && number == null && bool == null);
        }
    }

    record SheetData(String name, List<List<CellData>> rows) {
    }

    /** plainText=true 表示来自 TSV/CSV，创建结果需提示“按文本写入、首行不设表头样式”。 */
    record ParseResult(List<SheetData> sheets, boolean plainText) {
    }

    static ParseResult parse(DocumentMutationRequest request) {
        String newValue = request.newValue();
        boolean fromNewValue = newValue != null && !newValue.isBlank();
        String raw = fromNewValue ? newValue : request.values().get("sheets");
        if (raw == null || raw.isBlank()) {
            throw new SprigException("新建 XLSX 需要提供 sheets 数据：newValue 可为 JSON "
                    + "{\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"姓名\",\"成绩\"],[\"张三\",90]]}]}，或 values.sheets 提供同样 JSON，或 TSV/CSV 纯文本");
        }
        String trimmed = raw.stripLeading();
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return new ParseResult(parseJson(raw), false);
        }
        if (!fromNewValue) {
            throw new SprigException("values.sheets 需为 JSON（例如 {\"sheets\":[...]}）；TSV/CSV 纯文本请直接作为 newValue 提供");
        }
        return new ParseResult(parseText(raw), true);
    }

    private static List<SheetData> parseJson(String raw) {
        Object root;
        try {
            root = MiniJson.parse(raw);
        } catch (SprigException ex) {
            throw new SprigException("新建 XLSX 的 JSON 解析失败：" + ex.getMessage()
                    + "；需要类似 {\"sheets\":[{\"name\":\"数据\",\"rows\":[[\"姓名\",\"成绩\"],[\"张三\",90]]}]}", ex);
        }
        Object sheetsNode;
        if (root instanceof Map<?, ?> map) {
            sheetsNode = map.get("sheets");
            if (sheetsNode == null) {
                throw new SprigException("新建 XLSX 的 JSON 缺少 sheets 数组；需要类似 {\"sheets\":[{\"name\":\"数据\",\"rows\":[...]}]}");
            }
        } else if (root instanceof List<?> list) {
            sheetsNode = list;
        } else {
            throw new SprigException("新建 XLSX 的 JSON 顶层必须是 {\"sheets\":[...]} 或 sheets 数组");
        }
        if (!(sheetsNode instanceof List<?> sheetList) || sheetList.isEmpty()) {
            throw new SprigException("新建 XLSX 的 sheets 必须为非空数组，至少包含一张工作表");
        }
        List<SheetData> result = new ArrayList<>();
        for (int si = 0; si < sheetList.size(); si++) {
            Object sheetNode = sheetList.get(si);
            if (!(sheetNode instanceof Map<?, ?> sheetMap)) {
                throw new SprigException("新建 XLSX 的 sheets[" + si + "] 必须是对象（含 name 与 rows）");
            }
            Object nameNode = sheetMap.get("name");
            if (!(nameNode instanceof String sheetName)) {
                throw new SprigException("新建 XLSX 的 sheets[" + si + "] 缺少字符串 name（工作表名）");
            }
            result.add(new SheetData(sheetName, parseRows(sheetMap.get("rows"), sheetName)));
        }
        return List.copyOf(result);
    }

    private static List<List<CellData>> parseRows(Object rowsNode, String sheetName) {
        if (rowsNode == null) {
            return List.of();
        }
        if (!(rowsNode instanceof List<?> rowList)) {
            throw new SprigException("新建 XLSX 的工作表「" + sheetName + "」rows 必须是二维数组");
        }
        List<List<CellData>> rows = new ArrayList<>(rowList.size());
        for (int r = 0; r < rowList.size(); r++) {
            Object rowNode = rowList.get(r);
            if (!(rowNode instanceof List<?> cells)) {
                throw new SprigException("新建 XLSX 的工作表「" + sheetName + "」第 " + (r + 1) + " 行必须是数组");
            }
            List<CellData> row = new ArrayList<>(cells.size());
            for (int c = 0; c < cells.size(); c++) {
                row.add(toCell(cells.get(c), sheetName, r, c));
            }
            rows.add(List.copyOf(row));
        }
        return List.copyOf(rows);
    }

    private static CellData toCell(Object value, String sheetName, int row, int col) {
        if (value == null) {
            return CellData.EMPTY;
        }
        if (value instanceof String text) {
            return new CellData(text, null, null);
        }
        if (value instanceof Double number) {
            if (!Double.isFinite(number)) {
                throw new SprigException("新建 XLSX 的工作表「" + sheetName + "」第 " + (row + 1) + " 行第 "
                        + (col + 1) + " 列的数字超出可表示范围");
            }
            return new CellData(null, number, null);
        }
        if (value instanceof Boolean bool) {
            return new CellData(null, null, bool);
        }
        throw new SprigException("新建 XLSX 的工作表「" + sheetName + "」第 " + (row + 1) + " 行第 " + (col + 1)
                + " 列的值类型不支持（仅支持字符串、数字、布尔或 null）");
    }

    private static List<SheetData> parseText(String raw) {
        String text = raw;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        char delimiter = detectDelimiter(text);
        List<List<String>> records = parseRecords(text, delimiter);
        List<List<CellData>> rows = new ArrayList<>();
        for (List<String> record : records) {
            List<CellData> cells = new ArrayList<>(record.size());
            boolean anyValue = false;
            for (String field : record) {
                if (field.isEmpty()) {
                    cells.add(CellData.EMPTY);
                } else {
                    cells.add(new CellData(field, null, null));
                    anyValue = true;
                }
            }
            if (anyValue) {
                rows.add(List.copyOf(cells));
            }
        }
        if (rows.isEmpty()) {
            throw new SprigException("新建 XLSX 的 TSV/CSV 内容为空，未解析到任何非空数据行");
        }
        return List.of(new SheetData(PLAIN_SHEET_NAME, List.copyOf(rows)));
    }

    private static char detectDelimiter(String text) {
        boolean inQuotes = false;
        boolean atFieldStart = true;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        i++;
                    } else {
                        inQuotes = false;
                    }
                }
                continue;
            }
            if (ch == '"' && atFieldStart) {
                inQuotes = true;
                atFieldStart = false;
                continue;
            }
            if (ch == '\n') {
                break;
            }
            if (ch == '\t') {
                return '\t';
            }
            atFieldStart = ch == ',';
        }
        return ',';
    }

    private static List<List<String>> parseRecords(String text, char delimiter) {
        List<List<String>> records = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        boolean any = false;
        boolean afterQuote = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                        afterQuote = true;
                    }
                } else {
                    field.append(ch);
                }
                continue;
            }
            if (ch == '"' && field.length() == 0 && !afterQuote) {
                inQuotes = true;
                any = true;
                continue;
            }
            if (ch == delimiter) {
                row.add(field.toString());
                field.setLength(0);
                any = true;
                afterQuote = false;
                continue;
            }
            if (ch == '\n') {
                if (any || field.length() > 0 || !row.isEmpty() || afterQuote) {
                    row.add(field.toString());
                    records.add(row);
                }
                row = new ArrayList<>();
                field.setLength(0);
                any = false;
                afterQuote = false;
                continue;
            }
            field.append(ch);
            any = true;
        }
        if (inQuotes) {
            throw new SprigException("新建 XLSX 的 TSV/CSV 文本引号未闭合（内容可能被截断）");
        }
        if (any || field.length() > 0 || !row.isEmpty() || afterQuote) {
            row.add(field.toString());
            records.add(row);
        }
        return records;
    }
}
