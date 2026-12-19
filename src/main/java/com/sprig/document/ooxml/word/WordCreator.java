package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTPPr;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * DOCX 新建：newValue 纯文本按行成段，每个非空行一段；空行仅作分隔、不生成空段落，连续空行忽略；行内首尾空白保留。
 * values.title 非空时生成首个 Heading 1 标题段（同时写 w:outlineLvl=0，保证不同 Word 模板下都可识别）。
 */
final class WordCreator {

    private static final int SUMMARY_CLIP = 40;

    private WordCreator() {
    }

    static DocumentMutationDraft create(Path tempOutput, DocumentMutationRequest request) {
        if (tempOutput == null) {
            throw new SprigException("新建 DOCX 需要临时输出路径");
        }
        String newValue = request.newValue();
        if (newValue == null) {
            throw new SprigException("新建 DOCX 需要 newValue 纯文本（可为空字符串，将生成空文档）");
        }
        List<String> warnings = new ArrayList<>(validateTitle(request));
        String title = normalizeTitle(request.values().get("title"), warnings);
        List<String> bodyLines = splitBodyLines(newValue);
        List<String> expected = new ArrayList<>();
        if (title != null) {
            expected.add(title);
        }
        expected.addAll(bodyLines);
        boolean emptyDocument = expected.isEmpty();
        if (emptyDocument) {
            expected.add("");
            warnings.add("newValue 为空或仅含空行，已生成只含 1 个空段落的空文档");
        }
        writeNewDocument(tempOutput, title, bodyLines, emptyDocument);
        verifyNewDocument(tempOutput, title, expected);
        Set<String> ignoredKeys = new LinkedHashSet<>(request.values().keySet());
        ignoredKeys.remove("title");
        if (!ignoredKeys.isEmpty()) {
            warnings.add("已忽略未支持的 values 键: " + String.join(", ", ignoredKeys));
        }
        warnings.add("纯文本按行成段：每个非空行生成一个段落，空行仅作分隔、不生成空段落；行首尾空白保留原样");
        warnings.add("仅写入纯文本段落与可选标题段，不生成列表、表格、图片或原有格式");
        List<String> invariants = new ArrayList<>();
        invariants.add("重开核对：文档共 " + expected.size() + " 段，逐段文本与输入一致"
                + (title != null ? "（含标题 1 段、正文 " + bodyLines.size() + " 段）" : "（正文 " + bodyLines.size() + " 段）"));
        if (title != null) {
            invariants.add("重开核对：标题段文本为『" + clip(title) + "』，识别为 Heading 1 且带 w:outlineLvl=0");
        }
        invariants.add("重开核对：无宏/ActiveX/嵌入对象等活动内容，无修订标记（w:ins/w:del/trackRevisions）");
        String summary;
        if (emptyDocument) {
            summary = "已新建 DOCX 空文档（1 个空段落）";
        } else {
            summary = "已新建 DOCX 文档：" + (title != null ? "标题『" + clip(title) + "』1 段、" : "")
                    + "正文 " + bodyLines.size() + " 段（共 " + expected.size() + " 段）";
        }
        return new DocumentMutationDraft(summary, warnings, invariants);
    }

    private static List<String> validateTitle(DocumentMutationRequest request) {
        String title = request.values().get("title");
        if (title == null) {
            return List.of();
        }
        for (int i = 0; i < title.length(); i++) {
            char ch = title.charAt(i);
            if (ch == '\n' || ch == '\r' || Character.isISOControl(ch)) {
                throw new SprigException("values.title 不能包含换行或控制字符；标题只生成单个段落，请把标题写在一行内");
            }
        }
        return List.of();
    }

    private static String normalizeTitle(String raw, List<String> warnings) {
        if (raw == null) {
            return null;
        }
        String title = raw.trim();
        if (title.isEmpty()) {
            warnings.add("values.title 为空或仅含空白，未生成标题段");
            return null;
        }
        return title;
    }

    private static List<String> splitBodyLines(String newValue) {
        String normalized = newValue.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = new ArrayList<>();
        for (String line : normalized.split("\n", -1)) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static void writeNewDocument(Path tempOutput, String title, List<String> bodyLines, boolean emptyDocument) {
        try (XWPFDocument document = new XWPFDocument()) {
            if (title != null) {
                XWPFParagraph heading = document.createParagraph();
                heading.setStyle("Heading1");
                CTPPr properties = heading.getCTP().isSetPPr() ? heading.getCTP().getPPr() : heading.getCTP().addNewPPr();
                if (properties.isSetOutlineLvl() && properties.getOutlineLvl() != null) {
                    properties.getOutlineLvl().setVal(BigInteger.ZERO);
                } else {
                    properties.addNewOutlineLvl().setVal(BigInteger.ZERO);
                }
                XWPFRun run = heading.createRun();
                run.setText(title);
            }
            for (String line : bodyLines) {
                XWPFParagraph paragraph = document.createParagraph();
                XWPFRun run = paragraph.createRun();
                run.setText(line);
            }
            if (emptyDocument) {
                document.createParagraph();
            }
            try (OutputStream out = Files.newOutputStream(tempOutput, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.CREATE)) {
                document.write(out);
            }
        } catch (IOException | RuntimeException ex) {
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            throw new SprigException("新建 DOCX 写入失败: " + message(ex), ex);
        }
    }

    private static void verifyNewDocument(Path tempOutput, String title, List<String> expected) {
        try (XWPFDocument reopened = WordContainer.open(tempOutput)) {
            List<XWPFParagraph> paragraphs = reopened.getParagraphs();
            if (paragraphs.size() != expected.size()) {
                throw new SprigException("新建校验失败：重开后段落数为 " + paragraphs.size() + "，预期 " + expected.size());
            }
            for (int i = 0; i < expected.size(); i++) {
                String actual = paragraphs.get(i).getText() == null ? "" : paragraphs.get(i).getText();
                if (!expected.get(i).equals(actual)) {
                    throw new SprigException("新建校验失败：重开后第 " + (i + 1) + " 段文本与输入不一致");
                }
            }
            if (title != null && WordXml.headingLevel(paragraphs.get(0)) != 1) {
                throw new SprigException("新建校验失败：标题段未被识别为 Heading 1 / w:outlineLvl=0");
            }
        } catch (IOException ex) {
            throw new SprigException("新建校验失败：无法重开生成的 DOCX: " + ex.getMessage(), ex);
        }
        ContainerSecurity.ZipReport report = WordContainer.requireDocx(tempOutput);
        if (report.activeContent()) {
            throw new SprigException("新建校验失败：生成的 DOCX 检测到活动内容");
        }
        if (WordRevisions.scan(tempOutput).hasRevisions()) {
            throw new SprigException("新建校验失败：生成的 DOCX 检测到修订标记");
        }
    }

    private static String clip(String value) {
        return TextSlicing.clip(value, SUMMARY_CLIP);
    }

    private static String message(Exception ex) {
        return ex.getMessage() == null || ex.getMessage().isBlank() ? ex.getClass().getSimpleName() : ex.getMessage();
    }
}
