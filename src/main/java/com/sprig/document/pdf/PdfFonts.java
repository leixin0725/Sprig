package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType0Font;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 可嵌入中文字体 SprigSC400 的类路径加载与缺字检测。
 * PDFBox 3.0.8 的 PDType0Font.hasGlyph(codePoint) 对 Identity-H 子集字体会把 Unicode 当 CID 查询而误报，
 * 因此这里用 getStringWidth 实际编码来判断缺字（实测 2026-12-19，PDFBox 3.0.8）。
 */
final class PdfFonts {

    static final String RESOURCE = "/reading/fonts/SprigSC400.ttf";

    private PdfFonts() {
    }

    /** 新建正文使用子集嵌入，控制生成文件体积；字体资源必须通过 PdfAdapter 的类路径加载。 */
    static PDType0Font loadSubset(PDDocument document) {
        return load(document, true);
    }

    /** 表单外观后续还会被别的工具再次填充，按 PDFBox 建议完整嵌入（非子集），避免子集缺字。 */
    static PDType0Font loadForForm(PDDocument document) {
        return load(document, false);
    }

    private static PDType0Font load(PDDocument document, boolean subset) {
        InputStream resource = PdfAdapter.class.getResourceAsStream(RESOURCE);
        if (resource == null) {
            throw new SprigException("缺少可嵌入字体资源 " + RESOURCE + "，无法生成或填写 PDF");
        }
        try (InputStream stream = resource) {
            return PDType0Font.load(document, stream, subset);
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("加载可嵌入字体 SprigSC400 失败：" + PdfFiles.friendly(ex), ex);
        }
    }

    /** 返回 SprigSC400 无法显示的字符码点（去重、按出现顺序）；空列表表示全部可显示。 */
    static List<Integer> missingCodePoints(PDType0Font font, String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String probe = text.replace("\r", "").replace("\n", "").replace("\t", "    ");
        try {
            font.getStringWidth(probe);
            return List.of();
        } catch (IOException | RuntimeException ex) {
            // 整段失败时再逐字符定位，正常文本只付出一次整段编码的代价。
        }
        Set<Integer> missing = new LinkedHashSet<>();
        for (int index = 0; index < text.length(); ) {
            int codePoint = text.codePointAt(index);
            index += Character.charCount(codePoint);
            if (codePoint == '\n' || codePoint == '\r' || codePoint == '\t') {
                continue;
            }
            String single = new String(Character.toChars(codePoint));
            try {
                font.getStringWidth(single);
            } catch (IOException | RuntimeException ex) {
                missing.add(codePoint);
            }
        }
        return new ArrayList<>(missing);
    }

    static String describeMissing(List<Integer> missing, int limit) {
        StringBuilder builder = new StringBuilder();
        int shown = Math.min(limit, missing.size());
        for (int i = 0; i < shown; i++) {
            int codePoint = missing.get(i);
            if (builder.length() > 0) {
                builder.append("、");
            }
            builder.append("『").append(new String(Character.toChars(codePoint))).append("』(U+")
                    .append(String.format("%04X", codePoint)).append(")");
        }
        if (missing.size() > shown) {
            builder.append(" 等共 ").append(missing.size()).append(" 个不同字符");
        }
        return builder.toString();
    }
}
