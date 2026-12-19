package com.sprig.document.ooxml.word;

import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFPicture;
import org.apache.poi.xwpf.usermodel.XWPFPictureData;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.util.ArrayList;
import java.util.List;

/**
 * 按文档出现顺序收集内嵌图片：正文段落与表格单元格 → 页眉 → 页脚，嵌套表格递归处理。
 * 外链图片（无内嵌图片数据）也占一个序号并标记为不可用，保证序号与文档位置一致、不静默跳号。
 */
final class WordImageScanner {

    record Source(int number, String extension, int byteLength, boolean available, XWPFPictureData data) {
    }

    private WordImageScanner() {
    }

    static List<Source> scan(XWPFDocument document) {
        List<Source> sources = new ArrayList<>();
        for (IBodyElement element : document.getBodyElements()) {
            collectElement(element, sources);
        }
        for (XWPFHeader header : document.getHeaderList()) {
            collectPart(header, sources);
        }
        for (XWPFFooter footer : document.getFooterList()) {
            collectPart(footer, sources);
        }
        return List.copyOf(sources);
    }

    private static void collectPart(XWPFHeaderFooter part, List<Source> sources) {
        for (IBodyElement element : part.getBodyElements()) {
            collectElement(element, sources);
        }
    }

    private static void collectElement(IBodyElement element, List<Source> sources) {
        if (element instanceof XWPFParagraph paragraph) {
            collectParagraph(paragraph, sources);
        } else if (element instanceof XWPFTable table) {
            collectTable(table, sources);
        }
    }

    private static void collectTable(XWPFTable table, List<Source> sources) {
        for (XWPFTableRow row : table.getRows()) {
            for (XWPFTableCell cell : row.getTableCells()) {
                for (XWPFParagraph paragraph : cell.getParagraphs()) {
                    collectParagraph(paragraph, sources);
                }
                for (XWPFTable nested : cell.getTables()) {
                    collectTable(nested, sources);
                }
            }
        }
    }

    private static void collectParagraph(XWPFParagraph paragraph, List<Source> sources) {
        for (XWPFRun run : paragraph.getRuns()) {
            for (XWPFPicture picture : run.getEmbeddedPictures()) {
                XWPFPictureData data = null;
                try {
                    data = picture.getPictureData();
                } catch (RuntimeException ex) {
                    // 外链或损坏的图片无内嵌数据，保留序号并在视觉提取时列入 missing。
                    data = null;
                }
                String extension = data == null ? "" : String.valueOf(data.suggestFileExtension());
                long size = pictureSize(data);
                boolean available = data != null && size > 0;
                sources.add(new Source(sources.size() + 1, extension,
                        (int) Math.min(Integer.MAX_VALUE, Math.max(0, size)), available, data));
            }
        }
    }

    private static long pictureSize(XWPFPictureData data) {
        if (data == null) {
            return 0;
        }
        try {
            long size = data.getPackagePart().getSize();
            if (size >= 0) {
                return size;
            }
        } catch (RuntimeException ex) {
            // 回退到实际字节长度。
        }
        try {
            byte[] bytes = data.getData();
            return bytes == null ? 0 : bytes.length;
        } catch (RuntimeException ex) {
            return 0;
        }
    }
}
