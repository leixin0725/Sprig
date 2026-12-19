package com.sprig.document.ooxml.word;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;

import java.util.ArrayList;
import java.util.List;

/**
 * 写入前后用于不变量核对的纯文本快照：正文段落文本、每个表格的结构（行/列/物理单元格/合并标记）与物理单元格文本。
 * 只包含可比较值，不持有可变的 POI 对象，便于重开后逐项比较。
 */
final class WordSnapshots {

    private WordSnapshots() {
    }

    record DocumentSnapshot(List<String> paragraphTexts, List<TableSnapshot> tables) {
    }

    record TableSnapshot(int rows, int cols, List<Integer> physicalCellsPerRow, List<String> mergeMarks,
                         List<String> physicalTexts) {
    }

    static DocumentSnapshot capture(XWPFDocument document) {
        List<String> paragraphs = new ArrayList<>();
        for (XWPFParagraph paragraph : document.getParagraphs()) {
            String text = paragraph.getText();
            paragraphs.add(text == null ? "" : text);
        }
        List<TableSnapshot> tables = new ArrayList<>();
        for (XWPFTable table : document.getTables()) {
            WordTableGrid.Structure structure = WordTableGrid.structure(table);
            tables.add(new TableSnapshot(structure.rows(), structure.cols(), structure.physicalCellsPerRow(),
                    structure.mergeMarks(), structure.physicalTexts()));
        }
        return new DocumentSnapshot(List.copyOf(paragraphs), List.copyOf(tables));
    }
}
