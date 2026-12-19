package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 修订边界：扫描 word 下 XML 中的修订标记与 settings.xml 的 trackRevisions。
 *
 * <p>写入一律拒绝含修订或开启修订跟踪的文档：局部替换无法在保留修订语义的同时保证“其它内容不变”，
 * 强行写入还会把修订作者/时间与正文混在一起；要求用户先在 Word 中接受或拒绝修订并关闭跟踪。</p>
 */
final class WordRevisions {

    private static final Pattern REVISION_ELEMENT = Pattern.compile(
            "<(?:[A-Za-z_][\\w.-]*:)?(?:ins|del|delText|delInstrText|moveFrom|moveTo|moveFromRangeStart|moveFromRangeEnd"
                    + "|moveToRangeStart|moveToRangeEnd|cellIns|cellDel|cellMerge"
                    + "|(?:pPr|rPr|tblPr|trPr|tcPr|sectPr|tblGrid|numbering|tblPrEx)Change)\\b");
    private static final Pattern TRACK_REVISIONS = Pattern.compile(
            "<(?:[A-Za-z_][\\w.-]*:)?trackRevisions\\b");

    private WordRevisions() {
    }

    record Scan(boolean trackRevisions, boolean revisionMarkup, List<String> entries) {
        boolean hasRevisions() {
            return trackRevisions || revisionMarkup;
        }

        List<String> warnings() {
            List<String> notes = new ArrayList<>();
            if (revisionMarkup) {
                notes.add("检测到修订痕迹（w:ins/w:del 等）：读取仅含当前可见文字；写入会被拒绝");
            }
            if (trackRevisions) {
                notes.add("文档启用了修订跟踪（w:trackRevisions）：写入会被拒绝");
            }
            return notes;
        }
    }

    static Scan scan(Path file) {
        boolean track = false;
        boolean markup = false;
        Set<String> entries = new LinkedHashSet<>();
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                String name = entry.getName();
                if (entry.isDirectory() || !name.startsWith("word/") || !name.toLowerCase(Locale.ROOT).endsWith(".xml")) {
                    continue;
                }
                String xml;
                try (InputStream in = zip.getInputStream(entry)) {
                    // 修订标记只存在于 word 下的 XML 部件；单个 XML 已被容器扫描限制在 128 MiB 内。
                    xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
                if (TRACK_REVISIONS.matcher(xml).find()) {
                    track = true;
                    entries.add(name);
                }
                Matcher revision = REVISION_ELEMENT.matcher(xml);
                if (revision.find()) {
                    markup = true;
                    entries.add(name);
                }
            }
        } catch (IOException ex) {
            throw new SprigException("扫描 DOCX 修订信息失败: " + ex.getMessage(), ex);
        }
        return new Scan(track, markup, List.copyOf(entries));
    }

    /** 写前总闸：加密/非 ZIP 由 requireDocx 拒绝，活动内容与修订在此拒绝。 */
    static void requireWritable(Path source) {
        ContainerSecurity.ZipReport report = WordContainer.requireDocx(source);
        Scan scan = scan(source);
        requireNoActiveContent(report, source);
        requireNoRevisions(scan, source);
    }

    static void requireNoActiveContent(ContainerSecurity.ZipReport report, Path source) {
        if (!report.activeContent()) {
            return;
        }
        throw new SprigException("文档包含宏、ActiveX 或嵌入对象等活动内容（命中: "
                + String.join(", ", report.activityHits()) + "），已禁止写入: " + source.getFileName()
                + "；请先移除活动内容并另存为普通 .docx 后重试");
    }

    static void requireNoRevisions(Scan scan, Path source) {
        if (!scan.hasRevisions()) {
            return;
        }
        throw new SprigException("检测到修订痕迹或启用了修订跟踪（w:ins/w:del/trackRevisions），已拒绝写入: "
                + source.getFileName() + "；请先在 Word 中接受或拒绝全部修订并关闭修订跟踪后重试");
    }
}
