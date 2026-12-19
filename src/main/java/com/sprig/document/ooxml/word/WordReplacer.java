package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * DOCX 文本片段替换：在正文段落中查找唯一匹配，且匹配必须完整落在单个简单 run 内。
 *
 * <p>只改目标 run 的文本节点，保留 rPr 与段落 pPr；随后只替换 ZIP 中的 word/document.xml 并重开核对
 * 目标文本、其余段落与表格、样式、媒体/关系摘要、修订与活动内容。</p>
 */
final class WordReplacer {

    private static final Pattern LOCATION = Pattern.compile("^paragraph:(\\d+)$", Pattern.CASE_INSENSITIVE);
    private static final int SUMMARY_CLIP = 40;

    private WordReplacer() {
    }

    record Match(int paragraphIndex, XWPFParagraph paragraph, WordXml.ParagraphShape shape,
                 int start, int end, int runIndex, int localStart, int localEnd,
                 boolean replaceable, String reason) {
    }

    private record Edit(byte[] documentXml, int targetNumber, int targetRunIndex, int beforeRunCount,
                        String expectedParagraphText, String expectedRunText,
                        String beforePPrXml, String beforeRPrXml, String beforeStyleId,
                        WordSnapshots.DocumentSnapshot beforeSnapshot, WordContainer.ZipDigest beforeZip,
                        String oldDisplay, String newDisplay) {
    }

    static DocumentMutationDraft replace(Path source, Path tempOutput, DocumentMutationRequest request) {
        validateRequest(request);
        String oldValue = request.expectedOldValue();
        String newValue = request.newValue();
        Integer targetNumber = parseLocation(request.location());
        WordRevisions.requireWritable(source);
        WordContainer.ZipDigest beforeZip = WordContainer.digest(source);
        Edit edit;
        try (XWPFDocument document = WordContainer.open(source)) {
            edit = apply(document, source, targetNumber, oldValue, newValue, beforeZip);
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

    private static Edit apply(XWPFDocument document, Path source, Integer targetNumber, String oldValue,
                              String newValue, WordContainer.ZipDigest beforeZip) {
        List<XWPFParagraph> paragraphs = document.getParagraphs();
        if (targetNumber != null && targetNumber > paragraphs.size()) {
            throw new SprigException("段落 " + targetNumber + " 超出文档范围（文档正文共 " + paragraphs.size() + " 段）；未做任何修改");
        }
        List<Match> matches = findMatches(paragraphs, targetNumber, oldValue);
        if (matches.isEmpty()) {
            String scope = targetNumber == null ? "全篇正文段落" : "第 " + targetNumber + " 段";
            throw new SprigException("旧值不一致：" + scope + "中未找到 expectedOldValue『" + display(oldValue)
                    + "』，未做任何修改");
        }
        if (matches.size() > 1) {
            throw new SprigException(multipleMatches(matches, targetNumber, oldValue));
        }
        Match match = matches.get(0);
        if (!match.replaceable()) {
            throw new SprigException("无法安全替换第 " + (match.paragraphIndex() + 1) + " 段的目标文本："
                    + match.reason() + "；仅支持完全位于单个简单 run 内、且段落不含修订/批注/域/超链接/图片/制表符/换行等"
                    + "复杂结构的纯文本片段；未做任何修改");
        }
        return edit(document, match, newValue, beforeZip);
    }

    private static String multipleMatches(List<Match> matches, Integer targetNumber, String oldValue) {
        if (targetNumber == null) {
            String locations = matches.stream().map(match -> "paragraph:" + (match.paragraphIndex() + 1))
                    .distinct().collect(Collectors.joining("、"));
            return "多处匹配：expectedOldValue『" + display(oldValue) + "』在正文中共命中 " + matches.size()
                    + " 处（" + locations + "），请用 location=paragraph:N 指定唯一段落消歧后再替换；未做任何修改";
        }
        return "该段落内多处匹配：第 " + targetNumber + " 段中『" + display(oldValue) + "』共命中 " + matches.size()
                + " 处，无法自动确定替换目标；请缩短旧值使匹配唯一，或先在 Word 中人工调整；未做任何修改";
    }

    private static Edit edit(XWPFDocument document, Match match, String newValue,
                             WordContainer.ZipDigest beforeZip) {
        XWPFParagraph paragraph = match.paragraph();
        List<XWPFRun> runs = paragraph.getRuns();
        XWPFRun run = runs.get(match.runIndex());
        String runText = run.text() == null ? "" : run.text();
        String analysisText = match.shape().joinedText();
        String visible = paragraph.getText() == null ? "" : paragraph.getText();
        if (!visible.equals(analysisText)) {
            throw new SprigException("无法安全替换第 " + (match.paragraphIndex() + 1)
                    + " 段：段落可见文本与简单 run 文本不一致（可能存在未识别的复杂结构）；未做任何修改");
        }
        String expectedRunText = runText.substring(0, match.localStart()) + newValue + runText.substring(match.localEnd());
        String expectedParagraphText = analysisText.substring(0, match.start()) + newValue + analysisText.substring(match.end());
        String beforePPrXml = WordXml.xmlOf(paragraph.getCTP().getPPr());
        String beforeRPrXml = WordXml.xmlOf(run.getCTR().getRPr());
        String beforeStyleId = WordXml.styleId(paragraph);
        int beforeRunCount = runs.size();
        WordSnapshots.DocumentSnapshot beforeSnapshot = WordSnapshots.capture(document);
        WordXml.replaceRunText(run, expectedRunText);
        if (!expectedParagraphText.equals(paragraph.getText())) {
            throw new SprigException("替换校验失败：写入后段落文本与预期不一致，已中止（源文件未改动）");
        }
        byte[] xml = WordContainer.serializeDocument(document);
        return new Edit(xml, match.paragraphIndex() + 1, match.runIndex(), beforeRunCount,
                expectedParagraphText, expectedRunText, beforePPrXml, beforeRPrXml, beforeStyleId,
                beforeSnapshot, beforeZip, display(match.shape().joinedText().substring(match.start(), match.end())),
                newValue.isEmpty() ? "（空）" : TextSlicing.clip(newValue, SUMMARY_CLIP));
    }

    private static List<Match> findMatches(List<XWPFParagraph> paragraphs, Integer targetNumber, String oldValue) {
        List<Match> matches = new ArrayList<>();
        int first = targetNumber == null ? 1 : targetNumber;
        int last = targetNumber == null ? paragraphs.size() : targetNumber;
        for (int number = first; number <= last; number++) {
            XWPFParagraph paragraph = paragraphs.get(number - 1);
            WordXml.ParagraphShape shape = WordXml.analyzeParagraph(paragraph);
            String analysisText = shape.simple() ? shape.joinedText()
                    : (paragraph.getText() == null ? "" : paragraph.getText());
            int position = 0;
            while (true) {
                int index = analysisText.indexOf(oldValue, position);
                if (index < 0) {
                    break;
                }
                int end = index + oldValue.length();
                matches.add(match(number - 1, paragraph, shape, index, end));
                position = end;
            }
        }
        return matches;
    }

    private static Match match(int paragraphIndex, XWPFParagraph paragraph, WordXml.ParagraphShape shape,
                               int start, int end) {
        if (!shape.simple()) {
            return new Match(paragraphIndex, paragraph, shape, start, end, -1, -1, -1, false,
                    "所在段落为复杂结构（" + shape.reason() + "）");
        }
        int offset = 0;
        List<String> runTexts = shape.runTexts();
        for (int runIndex = 0; runIndex < runTexts.size(); runIndex++) {
            String runText = runTexts.get(runIndex);
            int runEnd = offset + runText.length();
            if (start >= offset && end <= runEnd) {
                return new Match(paragraphIndex, paragraph, shape, start, end, runIndex,
                        start - offset, end - offset, true, "");
            }
            offset = runEnd;
        }
        return new Match(paragraphIndex, paragraph, shape, start, end, -1, -1, -1, false,
                "旧值跨多个 run（匹配分布在不同格式的 run 中，或命中段内空 run 边界），无法只改一个 run 并保留其它文字样式");
    }

    private static void verifyReopened(XWPFDocument reopened, Edit edit) {
        List<XWPFParagraph> paragraphs = reopened.getParagraphs();
        WordSnapshots.DocumentSnapshot after = WordSnapshots.capture(reopened);
        WordSnapshots.DocumentSnapshot before = edit.beforeSnapshot();
        if (after.paragraphTexts().size() != before.paragraphTexts().size()) {
            throw new SprigException("写入校验失败：正文段落数由 " + before.paragraphTexts().size()
                    + " 变为 " + after.paragraphTexts().size() + "，已中止");
        }
        for (int i = 0; i < after.paragraphTexts().size(); i++) {
            String expected = i == edit.targetNumber() - 1 ? edit.expectedParagraphText() : before.paragraphTexts().get(i);
            if (!Objects.equals(expected, after.paragraphTexts().get(i))) {
                throw new SprigException("写入校验失败：第 " + (i + 1) + " 段文本与预期不符"
                        + (i == edit.targetNumber() - 1 ? "（目标段落未按新值写入）" : "（非目标段落发生变化）") + "，已中止");
            }
        }
        XWPFParagraph target = paragraphs.get(edit.targetNumber() - 1);
        List<XWPFRun> runs = target.getRuns();
        if (runs.size() != edit.beforeRunCount()) {
            throw new SprigException("写入校验失败：目标段落 run 数由 " + edit.beforeRunCount()
                    + " 变为 " + runs.size() + "，已中止");
        }
        XWPFRun targetRun = runs.get(edit.targetRunIndex());
        String actualRunText = targetRun.text() == null ? "" : targetRun.text();
        if (!edit.expectedRunText().equals(actualRunText)) {
            throw new SprigException("写入校验失败：目标 run 文本与预期不符，已中止");
        }
        if (!edit.beforePPrXml().equals(WordXml.xmlOf(target.getCTP().getPPr()))) {
            throw new SprigException("写入校验失败：目标段落的段落样式（pPr）发生变化，已中止");
        }
        if (!edit.beforeRPrXml().equals(WordXml.xmlOf(targetRun.getCTR().getRPr()))) {
            throw new SprigException("写入校验失败：目标 run 的字符样式（rPr）发生变化，已中止");
        }
        if (!edit.beforeStyleId().equals(WordXml.styleId(target))) {
            throw new SprigException("写入校验失败：目标段落样式 ID 发生变化，已中止");
        }
        if (!after.tables().equals(before.tables())) {
            throw new SprigException("写入校验失败：表格结构或单元格文本发生变化，已中止");
        }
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
        int otherParagraphs = Math.max(0, before.paragraphTexts().size() - 1);
        int cells = before.tables().stream().mapToInt(table -> table.physicalTexts().size()).sum();
        String summary = "第 " + edit.targetNumber() + " 段『" + edit.oldDisplay() + "』改为『" + edit.newDisplay()
                + "』，其余段落与表格不变";
        List<String> warnings = new ArrayList<>();
        warnings.add("仅替换单个简单 run 内的纯文本片段，保留该 run 的字符样式与所在段落的段落样式；"
                + "不重排页面，也不更新目录、交叉引用或域缓存");
        warnings.add("跨 run、超链接/域/批注/修订/图片/制表符/换行等复杂结构不支持自动替换；新值不能含换行、制表符等控制字符");
        Set<String> invariants = new LinkedHashSet<>();
        invariants.add("重开核对：第 " + edit.targetNumber() + " 段文本已更新为目标文本，目标 run 文本为『"
                + TextSlicing.clip(edit.expectedRunText(), SUMMARY_CLIP) + "』");
        invariants.add("重开核对：其余 " + otherParagraphs + " 个正文段落文本逐项未变");
        invariants.add("重开核对：表格数 " + before.tables().size() + "、表格行列/合并结构与 " + cells
                + " 个物理单元格文本逐项未变");
        invariants.add("重开核对：目标段落 pPr、目标 run 的 rPr 样式属性与段落样式 ID 未变，目标段落 run 数未变");
        invariants.add(zipInvariant);
        invariants.add("重开后核对：未检测到修订（w:ins/w:del/trackRevisions），未检测到宏/ActiveX/嵌入对象等活动内容");
        return new DocumentMutationDraft(summary, warnings, List.copyOf(invariants));
    }

    private static void validateRequest(DocumentMutationRequest request) {
        String oldValue = request.expectedOldValue();
        String newValue = request.newValue();
        if (oldValue == null || oldValue.isEmpty()) {
            throw new SprigException("expectedOldValue 不能为空：不允许空旧值替换（全篇或指定段落均不允许）；请给出要替换的原文");
        }
        if (newValue == null) {
            throw new SprigException("缺少 newValue：请给出替换后的文本（允许空字符串，表示删除匹配片段）");
        }
        for (int i = 0; i < newValue.length(); i++) {
            char ch = newValue.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t' || Character.isISOControl(ch)) {
                throw new SprigException("newValue 不能包含换行、制表符或其他控制字符；replace_text 仅替换单个 run 内的单行文本，"
                        + "多行内容请分段处理");
            }
        }
    }

    private static Integer parseLocation(String location) {
        String raw = location == null ? "" : location.trim();
        if (raw.isEmpty()) {
            return null;
        }
        Matcher matcher = LOCATION.matcher(raw);
        if (!matcher.matches()) {
            throw new SprigException("replace_text 仅支持 location=paragraph:N（或留空在全篇正文段落中查找唯一匹配）；不支持: " + raw);
        }
        try {
            int number = Integer.parseInt(matcher.group(1));
            if (number <= 0) {
                throw new SprigException("location 中的段落序号必须为正整数: " + raw);
            }
            return number;
        } catch (NumberFormatException ex) {
            throw new SprigException("location 中的段落序号无效: " + raw, ex);
        }
    }

    private static String display(String value) {
        return value == null ? "" : value.replace("\r", " ").replace("\n", " ").replace("\t", " ");
    }
}
