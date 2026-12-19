package com.sprig.document.odf;

import org.odftoolkit.odfdom.doc.OdfSpreadsheetDocument;
import org.odftoolkit.odfdom.dom.element.office.OfficeSpreadsheetElement;
import org.odftoolkit.odfdom.dom.element.table.TableCoveredTableCellElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableCellElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableColumnElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableElement;
import org.odftoolkit.odfdom.dom.element.table.TableTableRowElement;
import org.odftoolkit.odfdom.dom.element.text.TextPElement;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import java.nio.file.Path;

/** ODS 测试夹具：程序化生成重复行/列、合并单元格、公式缓存、巨大空白尾行与预算边界样本。 */
final class OdsFixtures {

    private OdsFixtures() {
    }

    // ---------------------------------------------------------------- ODS 夹具

    /**
     * 一个 ODS 样本包含：
     * 「重复」：首行重复 2 次、每行 A 列重复 3 次（均为“重复”），第三行甲/乙/丙；
     * 「合并」：A1:B1 跨列、A2:A3 跨行；
     * 「公式」：C2 带 OpenFormula 与缓存值 30，C3 公式无缓存值。
     */
    static Path writeOdsRich(Path dir) throws Exception {
        Path file = dir.resolve("rich.ods");
        OdfSpreadsheetDocument document = OdfSpreadsheetDocument.newSpreadsheetDocument();
        try {
            OfficeSpreadsheetElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                    root.removeChild(child);
                }
            }
            // 重复
            TableTableElement repeated = newOdsTable(dom, root, "重复", 3);
            TableTableRowElement repeatedRow = dom.newOdfElement(TableTableRowElement.class);
            OdfDom.setAttr(repeatedRow, OdfDom.NS_TABLE, "table", "number-rows-repeated", "2");
            TableTableCellElement repeatedCell = newOdsCell(dom, "重复", "string", null, null);
            OdfDom.setAttr(repeatedCell, OdfDom.NS_TABLE, "table", "number-columns-repeated", "3");
            repeatedRow.appendChild(repeatedCell);
            repeated.appendChild(repeatedRow);
            TableTableRowElement third = dom.newOdfElement(TableTableRowElement.class);
            third.appendChild(newOdsCell(dom, "甲", "string", null, null));
            third.appendChild(newOdsCell(dom, "乙", "string", null, null));
            third.appendChild(newOdsCell(dom, "丙", "string", null, null));
            repeated.appendChild(third);
            // 合并
            TableTableElement merged = newOdsTable(dom, root, "合并", 3);
            TableTableRowElement mr1 = dom.newOdfElement(TableTableRowElement.class);
            TableTableCellElement mergeTitle = newOdsCell(dom, "合并标题", "string", null, null);
            OdfDom.setAttr(mergeTitle, OdfDom.NS_TABLE, "table", "number-columns-spanned", "2");
            mr1.appendChild(mergeTitle);
            mr1.appendChild(dom.newOdfElement(TableCoveredTableCellElement.class));
            mr1.appendChild(newOdsCell(dom, "右", "string", null, null));
            merged.appendChild(mr1);
            TableTableRowElement mr2 = dom.newOdfElement(TableTableRowElement.class);
            TableTableCellElement vertical = newOdsCell(dom, "纵向", "string", null, null);
            OdfDom.setAttr(vertical, OdfDom.NS_TABLE, "table", "number-rows-spanned", "2");
            mr2.appendChild(vertical);
            mr2.appendChild(newOdsCell(dom, "B2", "string", null, null));
            mr2.appendChild(newOdsCell(dom, "C2", "string", null, null));
            merged.appendChild(mr2);
            TableTableRowElement mr3 = dom.newOdfElement(TableTableRowElement.class);
            mr3.appendChild(dom.newOdfElement(TableCoveredTableCellElement.class));
            mr3.appendChild(newOdsCell(dom, "B3", "string", null, null));
            mr3.appendChild(newOdsCell(dom, "C3", "string", null, null));
            merged.appendChild(mr3);
            // 公式
            TableTableElement formulas = newOdsTable(dom, root, "公式", 3);
            TableTableRowElement fr1 = dom.newOdfElement(TableTableRowElement.class);
            fr1.appendChild(newOdsCell(dom, "名称", "string", null, null));
            fr1.appendChild(newOdsCell(dom, "数值", "string", null, null));
            fr1.appendChild(newOdsCell(dom, "合计", "string", null, null));
            formulas.appendChild(fr1);
            TableTableRowElement fr2 = dom.newOdfElement(TableTableRowElement.class);
            fr2.appendChild(newOdsCell(dom, "A", "string", null, null));
            fr2.appendChild(newOdsCell(dom, "10", "float", "10", null));
            TableTableCellElement cachedFormula = newOdsCell(dom, "30", "float", "30", "of:=SUM([.B2:.B3])");
            fr2.appendChild(cachedFormula);
            formulas.appendChild(fr2);
            TableTableRowElement fr3 = dom.newOdfElement(TableTableRowElement.class);
            fr3.appendChild(newOdsCell(dom, "B", "string", null, null));
            fr3.appendChild(newOdsCell(dom, "20", "float", "20", null));
            fr3.appendChild(newOdsCell(dom, null, null, null, "of:=SUM([.B2:.B3])"));
            formulas.appendChild(fr3);
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    /** 模拟 Calc 常见的巨大空白尾行/尾列：内容只在 A1:B1，末尾是 1048573 个空行 × 1024 空列。 */
    static Path writeOdsHugeEmptyTail(Path dir) throws Exception {
        Path file = dir.resolve("huge-tail.ods");
        OdfSpreadsheetDocument document = OdfSpreadsheetDocument.newSpreadsheetDocument();
        try {
            OfficeSpreadsheetElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                    root.removeChild(child);
                }
            }
            TableTableElement table = newOdsTable(dom, root, "尾行", 1024);
            TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
            row.appendChild(newOdsCell(dom, "甲", "string", null, null));
            row.appendChild(newOdsCell(dom, "1", "float", "1", null));
            table.appendChild(row);
            TableTableRowElement tail = dom.newOdfElement(TableTableRowElement.class);
            OdfDom.setAttr(tail, OdfDom.NS_TABLE, "table", "number-rows-repeated", "1048573");
            TableTableCellElement empty = dom.newOdfElement(TableTableCellElement.class);
            OdfDom.setAttr(empty, OdfDom.NS_TABLE, "table", "number-columns-repeated", "1024");
            tail.appendChild(empty);
            table.appendChild(tail);
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    /** 5000 行有内容的工作表，用于测试读取分页及 append_row 写入预算。 */
    static Path writeOdsManyRows(Path dir, int rows) throws Exception {
        Path file = dir.resolve("many-" + rows + ".ods");
        OdfSpreadsheetDocument document = OdfSpreadsheetDocument.newSpreadsheetDocument();
        try {
            OfficeSpreadsheetElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                    root.removeChild(child);
                }
            }
            TableTableElement table = newOdsTable(dom, root, "大表", 2);
            for (int r = 1; r <= rows; r++) {
                TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
                row.appendChild(newOdsCell(dom, "行" + r, "string", null, null));
                row.appendChild(newOdsCell(dom, String.valueOf(r), "float", String.valueOf(r), null));
                table.appendChild(row);
            }
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    /** 单行重复 rows 次、每次 A 列重复 colRepeat 次的稀疏样本（内容为“重复”），用于超限/预算测试。 */
    static Path writeOdsRepeatedContent(Path dir, String name, int rowRepeat, int colRepeat) throws Exception {
        Path file = dir.resolve(name + "-" + rowRepeat + "-" + colRepeat + ".ods");
        OdfSpreadsheetDocument document = OdfSpreadsheetDocument.newSpreadsheetDocument();
        try {
            OfficeSpreadsheetElement root = document.getContentRoot();
            OdfFileDom dom = (OdfFileDom) root.getOwnerDocument();
            for (Element child : OdfDom.childElements(root)) {
                if (OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                    root.removeChild(child);
                }
            }
            TableTableElement table = newOdsTable(dom, root, "重复", 1);
            TableTableRowElement row = dom.newOdfElement(TableTableRowElement.class);
            if (rowRepeat > 1) {
                OdfDom.setAttr(row, OdfDom.NS_TABLE, "table", "number-rows-repeated", String.valueOf(rowRepeat));
            }
            TableTableCellElement cell = newOdsCell(dom, "重复", "string", null, null);
            if (colRepeat > 1) {
                OdfDom.setAttr(cell, OdfDom.NS_TABLE, "table", "number-columns-repeated", String.valueOf(colRepeat));
            }
            row.appendChild(cell);
            table.appendChild(row);
            document.save(file.toFile());
        } finally {
            document.close();
        }
        return file;
    }

    private static TableTableElement newOdsTable(OdfFileDom dom, Element root, String name, int cols) {
        TableTableElement table = dom.newOdfElement(TableTableElement.class);
        OdfDom.setAttr(table, OdfDom.NS_TABLE, "table", "name", name);
        TableTableColumnElement column = dom.newOdfElement(TableTableColumnElement.class);
        OdfDom.setAttr(column, OdfDom.NS_TABLE, "table", "number-columns-repeated", String.valueOf(cols));
        table.appendChild(column);
        root.appendChild(table);
        return table;
    }

    private static TableTableCellElement newOdsCell(OdfFileDom dom, String text, String valueType,
                                                    String numeric, String formula) {
        TableTableCellElement cell = dom.newOdfElement(TableTableCellElement.class);
        if (valueType != null) {
            OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "value-type", valueType);
        }
        if (numeric != null) {
            OdfDom.setAttr(cell, OdfDom.NS_OFFICE, "office", "value", numeric);
        }
        if (formula != null) {
            OdfDom.setAttr(cell, OdfDom.NS_TABLE, "table", "formula", formula);
        }
        if (text != null) {
            TextPElement paragraph = dom.newOdfElement(TextPElement.class);
            paragraph.appendChild(dom.createTextNode(text));
            cell.appendChild(paragraph);
        }
        return cell;
    }

}
