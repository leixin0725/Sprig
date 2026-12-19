package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import org.apache.poi.xwpf.usermodel.XWPFHeaderFooter;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 把已打开的 XWPF 文档解释为 {@link WordContent}：正文段落（不含表格内段落）、表格逻辑网格、页眉页脚、图片序号与标题路径。
 */
final class WordContentReader {

    private WordContentReader() {
    }

    static WordContent read(Path file) {
        ContainerSecurity.ZipReport report = WordContainer.requireDocx(file);
        WordRevisions.Scan revisions = WordRevisions.scan(file);
        try (XWPFDocument document = WordContainer.open(file)) {
            return build(file, document, report, revisions);
        } catch (IOException ex) {
            throw new SprigException("读取 DOCX 失败: " + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            throw new SprigException("解析 DOCX 内容失败（文件可能已损坏或包含不支持的 Word 结构）: " + message(ex), ex);
        }
    }

    private static WordContent build(Path file, XWPFDocument document, ContainerSecurity.ZipReport report,
                                     WordRevisions.Scan revisions) {
        List<WordContent.Paragraph> paragraphs = readParagraphs(document);
        List<WordTableGrid> tables = new ArrayList<>();
        List<XWPFTable> rawTables = document.getTables();
        for (int i = 0; i < rawTables.size(); i++) {
            tables.add(WordTableGrid.analyze(rawTables.get(i), i + 1));
        }
        List<WordContent.Part> headers = readParts(document.getHeaderList(), "header", "页眉");
        List<WordContent.Part> footers = readParts(document.getFooterList(), "footer", "页脚");
        List<WordContent.ImageInfo> images = new ArrayList<>();
        for (WordImageScanner.Source source : WordImageScanner.scan(document)) {
            images.add(new WordContent.ImageInfo(source.number(), source.extension(), source.byteLength(),
                    source.available()));
        }
        String fileName = file.getFileName() == null ? "" : file.getFileName().toString();
        WordContent draft = new WordContent(file, fileName, "", paragraphs, tables, headers, footers, images,
                report.activeContent(), report.macroContent(), report.activityHits(), revisions);
        String title = resolveTitle(draft, fileName);
        return new WordContent(file, fileName, title, paragraphs, tables, headers, footers, images,
                report.activeContent(), report.macroContent(), report.activityHits(), revisions);
    }

    private static List<WordContent.Paragraph> readParagraphs(XWPFDocument document) {
        List<XWPFParagraph> raw = document.getParagraphs();
        List<WordContent.Paragraph> result = new ArrayList<>(raw.size());
        String[] headingStack = new String[6];
        for (int i = 0; i < raw.size(); i++) {
            XWPFParagraph paragraph = raw.get(i);
            String text = paragraph.getText() == null ? "" : paragraph.getText();
            int level = WordXml.headingLevel(paragraph);
            if (level > 0) {
                headingStack[level - 1] = TextSlicing.singleLine(text, 60);
                for (int deeper = level; deeper < headingStack.length; deeper++) {
                    headingStack[deeper] = null;
                }
            }
            String path = Arrays.stream(headingStack).filter(Objects::nonNull)
                    .collect(Collectors.joining(" > "));
            result.add(new WordContent.Paragraph(i + 1, text, WordXml.styleId(paragraph), level, path,
                    paragraphNotes(paragraph)));
        }
        return List.copyOf(result);
    }

    private static List<String> paragraphNotes(XWPFParagraph paragraph) {
        List<String> labels = WordXml.complexityLabels(paragraph.getCTP());
        String text = paragraph.getText() == null ? "" : paragraph.getText();
        List<String> notes = new ArrayList<>();
        if (text.isBlank()) {
            if (labels.isEmpty()) {
                notes.add("为空段或仅含空白（无有效文字）");
            } else {
                notes.add("无有效文字（仅含" + String.join("、", labels) + "）");
            }
        }
        for (String label : labels) {
            notes.add(WordXml.readNoteForLabel(label));
        }
        return List.copyOf(notes);
    }

    private static List<WordContent.Part> readParts(List<? extends XWPFHeaderFooter> rawParts, String kind,
                                                    String labelPrefix) {
        List<WordContent.Part> result = new ArrayList<>();
        for (int i = 0; i < rawParts.size(); i++) {
            XWPFHeaderFooter part = rawParts.get(i);
            result.add(new WordContent.Part(kind, i + 1, labelPrefix + " " + (i + 1), partText(part)));
        }
        return List.copyOf(result);
    }

    private static String partText(XWPFHeaderFooter part) {
        List<String> lines = new ArrayList<>();
        for (IBodyElement element : part.getBodyElements()) {
            if (element instanceof XWPFParagraph paragraph) {
                addLine(lines, paragraph.getText());
            } else if (element instanceof XWPFTable table) {
                for (XWPFTableRow row : table.getRows()) {
                    for (XWPFTableCell cell : row.getTableCells()) {
                        for (String line : WordTableGrid.cellText(cell).split("\n", -1)) {
                            addLine(lines, line);
                        }
                    }
                }
            }
        }
        return String.join("\n", lines);
    }

    private static void addLine(List<String> lines, String line) {
        if (line != null && !line.isBlank()) {
            lines.add(line);
        }
    }

    private static String resolveTitle(WordContent content, String fileName) {
        for (WordContent.Paragraph paragraph : content.paragraphs()) {
            if (paragraph.heading() && !paragraph.empty()) {
                return TextSlicing.singleLine(paragraph.text(), 80);
            }
        }
        String first = content.firstText();
        return first.isBlank() ? fileName : TextSlicing.singleLine(first, 60);
    }

    private static String message(RuntimeException ex) {
        return ex.getMessage() == null || ex.getMessage().isBlank() ? ex.getClass().getSimpleName() : ex.getMessage();
    }
}
