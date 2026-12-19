package com.sprig.document.legacy.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.model.PicturesTable;
import org.apache.poi.hwpf.usermodel.Paragraph;
import org.apache.poi.hwpf.usermodel.Picture;
import org.apache.poi.hwpf.usermodel.Range;
import org.apache.poi.hwpf.usermodel.Table;
import org.apache.poi.hwpf.usermodel.TableCell;
import org.apache.poi.hwpf.usermodel.TableRow;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 旧版 DOC 只读解析：OLE/宏边界检查 → HWPFDocument 读取段落 → 清理控制符 → 尽力提取基础表格与内嵌图片。
 *
 * <p>HWPF 的段落包含表格单元格内段落与行结束标记段落：纯行结束标记（清理后为空）不单独编号，
 * 其余按 HWPF 顺序编号并保留 inTable 与所属表格序号。表格通过 HWPF Table API 按物理单元格尽力提取。</p>
 */
final class LegacyWordContentReader {

    private LegacyWordContentReader() {
    }

    private record Raw(String text, boolean inTable, int tableLevel, boolean rowEnd, int start, int end) {
    }

    private record TableRange(int number, int start, int end) {
    }

    static LegacyWordContent read(Path file) {
        if (file == null) {
            throw new SprigException("文件路径不能为空");
        }
        if (!Files.isRegularFile(file)) {
            throw new SprigException("文件不存在或不可访问: " + file.getFileName());
        }
        String fileName = file.getFileName() == null ? "" : file.getFileName().toString();
        if (ContainerSecurity.looksLikeZip(file)) {
            throw new SprigException("非有效 DOC：检测到 ZIP/OOXML 容器；DOCX 请使用 Word 文档 (DOCX) 适配器读取: " + fileName);
        }
        if (!ContainerSecurity.looksLikeOle(file)) {
            throw new SprigException("非有效 DOC：文件不是 OLE 复合文档（缺少 OLE 魔数，扩展名与实际格式不符或文件已损坏）: " + fileName);
        }
        boolean macro;
        try {
            macro = ContainerSecurity.detectOleMacros(file);
        } catch (SprigException ex) {
            throw new SprigException("旧版 DOC 已损坏或不是有效的 Word 97-2003 复合文档: " + ex.getMessage(), ex);
        }
        try (InputStream in = Files.newInputStream(file); HWPFDocument document = new HWPFDocument(in)) {
            return build(file, fileName, macro, document);
        } catch (EncryptedDocumentException ex) {
            throw encrypted(fileName, ex);
        } catch (IOException | RuntimeException ex) {
            if (hasEncryptedCause(ex)) {
                throw encrypted(fileName, ex);
            }
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            String detail = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName() : ex.getMessage();
            throw new SprigException("旧版 DOC 解析失败（文件可能已损坏、不是 Word 97-2003 文档或格式过旧）: "
                    + detail, ex);
        }
    }

    private static SprigException encrypted(String fileName, Exception cause) {
        return new SprigException("旧版 DOC 已加密或受密码保护，无法读取: " + fileName
                + "；请先在 Word 中取消密码保护后另存为未加密的 .doc（旧版 DOC 仅支持只读）", cause);
    }

    private static boolean hasEncryptedCause(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 8) {
            if (current instanceof EncryptedDocumentException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static LegacyWordContent build(Path file, String fileName, boolean macro, HWPFDocument document) {
        Range range = document.getRange();
        int rawCount = range.numParagraphs();
        List<Raw> raws = new ArrayList<>(Math.max(0, rawCount));
        for (int i = 0; i < rawCount; i++) {
            Paragraph paragraph = range.getParagraph(i);
            String text = paragraph.text();
            raws.add(new Raw(text == null ? "" : text, paragraph.isInTable(), paragraph.getTableLevel(),
                    paragraph.isTableRowEnd(), paragraph.getStartOffset(), paragraph.getEndOffset()));
        }
        List<String> warnings = new ArrayList<>();
        List<LegacyWordContent.TableData> tables = new ArrayList<>();
        List<TableRange> tableRanges = new ArrayList<>();
        extractTables(range, raws, tables, tableRanges, warnings);
        List<LegacyWordContent.Paragraph> paragraphs = buildParagraphs(raws, tableRanges);
        List<LegacyWordContent.ImageInfo> images = extractImages(document, warnings);
        String title = resolveTitle(paragraphs, fileName);
        return new LegacyWordContent(file, fileName, title, paragraphs, tables, images, macro, warnings);
    }

    private static List<LegacyWordContent.Paragraph> buildParagraphs(List<Raw> raws, List<TableRange> tableRanges) {
        List<LegacyWordContent.Paragraph> paragraphs = new ArrayList<>();
        for (Raw raw : raws) {
            String cleaned = LegacyText.clean(raw.text());
            if (raw.rowEnd() && cleaned.isBlank()) {
                // 行结束标记只是结构控制符；其单元格文字已由前面的段落承载。
                continue;
            }
            int tableNumber = raw.inTable() ? tableNumberFor(tableRanges, raw.start()) : 0;
            List<String> notes = paragraphNotes(raw, cleaned);
            paragraphs.add(new LegacyWordContent.Paragraph(paragraphs.size() + 1, cleaned, raw.inTable(),
                    tableNumber, notes));
        }
        return List.copyOf(paragraphs);
    }

    private static List<String> paragraphNotes(Raw raw, String cleaned) {
        List<String> notes = new ArrayList<>();
        if (cleaned.isBlank()) {
            notes.add("为空段或仅含 Word 控制符（无有效文字）");
        }
        if (LegacyText.hasCode(raw.text(), '\u0001') || LegacyText.hasCode(raw.text(), '\u0008')) {
            notes.add("原段落含图片/图形对象占位符，已清理控制符；图片可用 image:N 提取");
        }
        if (LegacyText.hasCode(raw.text(), '\u0002')) {
            notes.add("含脚注/尾注引用，注释内容未读取");
        }
        if (LegacyText.hasCode(raw.text(), '\u0013')) {
            notes.add("含域，仅读取域结果文字（域代码已清理）");
        }
        return List.copyOf(new LinkedHashSet<>(notes));
    }

    private static int tableNumberFor(List<TableRange> ranges, int paragraphStart) {
        int best = 0;
        int bestSpan = Integer.MAX_VALUE;
        for (TableRange range : ranges) {
            if (paragraphStart >= range.start() && paragraphStart < range.end()) {
                int span = range.end() - range.start();
                if (span < bestSpan) {
                    best = range.number();
                    bestSpan = span;
                }
            }
        }
        return best;
    }

    private static void extractTables(Range range, List<Raw> raws, List<LegacyWordContent.TableData> tables,
                                      List<TableRange> tableRanges, List<String> warnings) {
        Set<Integer> seenStarts = new HashSet<>();
        for (int i = 0; i < raws.size(); i++) {
            Raw current = raws.get(i);
            if (!current.inTable()) {
                continue;
            }
            Raw previous = i > 0 ? raws.get(i - 1) : null;
            boolean tableStart = previous == null || !previous.inTable()
                    || previous.tableLevel() < current.tableLevel();
            if (!tableStart) {
                continue;
            }
            Table table;
            try {
                table = range.getTable(range.getParagraph(i));
            } catch (RuntimeException ex) {
                warnings.add("表格结构提取失败（HWPF 限制），其单元格文字仍可按段落读取");
                continue;
            }
            if (table == null || !seenStarts.add(table.getStartOffset())) {
                continue;
            }
            int number = tables.size() + 1;
            try {
                LegacyWordContent.TableData data = extractTable(table, number);
                tables.add(data);
                tableRanges.add(new TableRange(number, table.getStartOffset(), table.getEndOffset()));
            } catch (RuntimeException ex) {
                warnings.add("表格 " + number + " 结构提取失败（HWPF 限制），其单元格文字仍可按段落读取");
            }
        }
    }

    private static LegacyWordContent.TableData extractTable(Table table, int number) {
        int rowCount = table.numRows();
        List<List<String>> rows = new ArrayList<>(Math.max(0, rowCount));
        int colCount = 0;
        boolean merged = false;
        for (int r = 0; r < rowCount; r++) {
            TableRow row = table.getRow(r);
            int cellCount = row.numCells();
            List<String> texts = new ArrayList<>(Math.max(0, cellCount));
            for (int c = 0; c < cellCount; c++) {
                TableCell cell = row.getCell(c);
                texts.add(LegacyText.clean(cell.text()));
                merged |= isMerged(cell);
            }
            colCount = Math.max(colCount, cellCount);
            rows.add(texts);
        }
        for (List<String> row : rows) {
            while (row.size() < colCount) {
                row.add("");
            }
        }
        String preview = "";
        if (!rows.isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (String cell : rows.get(0)) {
                parts.add(TextSlicing.singleLine(cell, 40));
            }
            preview = String.join(" | ", parts);
        }
        List<String> notes = new ArrayList<>();
        if (merged) {
            notes.add("表格 " + number + " 含合并单元格：按 HWPF 物理单元格顺序读取（行/列从 1 起），"
                    + "未做逻辑合并还原；合并区域可能为空或重复，不支持写入");
        }
        return new LegacyWordContent.TableData(number, rowCount, colCount, merged,
                rows.stream().map(List::copyOf).toList(), preview, List.copyOf(notes));
    }

    private static boolean isMerged(TableCell cell) {
        return cell.isMerged() || cell.isFirstMerged() || cell.isVerticallyMerged() || cell.isFirstVerticallyMerged();
    }

    private static List<LegacyWordContent.ImageInfo> extractImages(HWPFDocument document, List<String> warnings) {
        List<LegacyWordContent.ImageInfo> images = new ArrayList<>();
        try {
            PicturesTable pictures = document.getPicturesTable();
            if (pictures == null) {
                return List.of();
            }
            int number = 1;
            for (Picture picture : pictures.getAllPictures()) {
                int size = 0;
                try {
                    byte[] content = picture.getContent();
                    size = content == null ? 0 : content.length;
                } catch (RuntimeException ex) {
                    size = 0;
                }
                String extension = "";
                try {
                    extension = String.valueOf(picture.suggestFileExtension());
                } catch (RuntimeException ex) {
                    extension = "";
                }
                images.add(new LegacyWordContent.ImageInfo(number++, extension, size, size > 0));
            }
        } catch (RuntimeException ex) {
            warnings.add("内嵌图片列表提取失败（HWPF 限制），image:N 视觉提取不可用");
        }
        return List.copyOf(images);
    }

    private static String resolveTitle(List<LegacyWordContent.Paragraph> paragraphs, String fileName) {
        for (LegacyWordContent.Paragraph paragraph : paragraphs) {
            if (!paragraph.empty()) {
                return TextSlicing.singleLine(paragraph.text(), 60);
            }
        }
        return fileName;
    }
}
