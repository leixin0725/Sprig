package com.sprig.document.odf;

import com.sprig.application.SprigException;
import org.odftoolkit.odfdom.dom.element.table.TableTableElement;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.List;

/** ODS 工作簿视图：office:spreadsheet 下的直接 table:table 子元素即工作表，保持文档顺序。 */
final class OdsBook {

    private final List<OdsSheet> sheets = new ArrayList<>();

    private OdsBook() {
    }

    static OdsBook build(OdfContainer.Loaded loaded) {
        OdsBook book = new OdsBook();
        int index = 0;
        for (Element child : OdfDom.childElements(loaded.contentRoot())) {
            if (!OdfDom.is(child, OdfDom.NS_TABLE, "table")) {
                continue;
            }
            if (!(child instanceof TableTableElement table)) {
                throw new SprigException("工作表元素类型异常，无法解析 table:table");
            }
            book.sheets.add(new OdsSheet(table, index));
            index++;
        }
        return book;
    }

    List<OdsSheet> sheets() {
        return sheets;
    }

    int size() {
        return sheets.size();
    }

    List<String> names() {
        return sheets.stream().map(OdsSheet::name).toList();
    }

    OdsSheet sheet(int index) {
        if (index < 0 || index >= sheets.size()) {
            throw new SprigException("工作表序号 " + (index + 1) + " 超出范围（共 " + sheets.size() + " 个工作表）");
        }
        return sheets.get(index);
    }

    /** 按名称查找；不存在或重名时给出可执行提示。 */
    OdsSheet require(String name) {
        List<OdsSheet> matches = new ArrayList<>();
        for (OdsSheet sheet : sheets) {
            if (sheet.name().equals(name)) {
                matches.add(sheet);
            }
        }
        if (matches.isEmpty()) {
            throw new SprigException("工作表「" + name + "」不存在；现有工作表: " + String.join("、", names()));
        }
        if (matches.size() > 1) {
            throw new SprigException("工作表名称「" + name + "」重复出现 " + matches.size()
                    + " 次，无法安全定位；请先在表格软件中重命名为唯一名称");
        }
        return matches.get(0);
    }

    int formulaCount() {
        int total = 0;
        for (OdsSheet sheet : sheets) {
            total += sheet.layout().formulaCount();
        }
        return total;
    }
}
