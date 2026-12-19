package com.sprig.document.pdf;

import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.font.encoding.GlyphList;
import org.apache.pdfbox.pdmodel.font.encoding.SymbolEncoding;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 仅增强阅读副本。先按局部基线绑定上下标，避免 PDFBox 按行排序后丢失归属。 */
final class PdfReadingStripper extends PDFTextStripper {
    private static final double IMAGE_SHARE = 0.08;
    private static final int DENSE_PATHS = 24;
    private static final double SCRIPT_RATIO = 0.82;
    private static final int NEIGHBOURS = 32;
    private static final double SINGLE_SCRIPT_GAP = 0.6;
    private static final double PAIRED_SCRIPT_GAP = 0.95;
    private final Map<TextPosition, String> output = new IdentityHashMap<>();
    private boolean uncertain;
    private boolean math;
    private double imageShare;
    private int paths;
    private int fills;
    private int strokes;

    @Override
    protected void processOperator(Operator op, List<COSBase> args) throws IOException {
        switch (op.getName()) {
            case "Do" -> {
                if (!args.isEmpty() && args.getFirst() instanceof COSName name && getResources() != null
                        && getResources().isImageXObject(name)) {
                    image();
                }
            }
            case "BI" -> image();
            case "l", "c", "v", "y" -> paths++;
            case "f", "f*", "F" -> fills++;
            case "S", "s", "B", "B*" -> strokes++;
            default -> { }
        }
        super.processOperator(op, args);
    }

    private void image() {
        var box = getCurrentPage().getCropBox();
        var matrix = getGraphicsState().getCurrentTransformationMatrix();
        imageShare += Math.abs(matrix.getScaleX() * matrix.getScaleY()
                - matrix.getShearX() * matrix.getShearY()) / (box.getWidth() * box.getHeight());
    }

    String caution() {
        List<String> hints = new ArrayList<>();
        if (uncertain || math && strokes > 0) hints.add("公式结构待核对");
        if (imageShare >= IMAGE_SHARE || paths + fills + strokes >= DENSE_PATHS) hints.add("图形未转写");
        return String.join("、", hints);
    }

    boolean hasDrawing() {
        return imageShare > 0 || strokes > 0 || fills > 0;
    }

    @Override
    protected void writePage() throws IOException {
        for (List<TextPosition> article : getCharactersByArticle()) {
            for (TextPosition p : article) output.put(p, decode(p));
            // 分数线、根号与上下标可能共享同一局部基线，避免把分母误拼成指数。
            math |= article.stream().anyMatch(p -> "=".equals(p.getUnicode()));
            if (math && strokes == 0) bindScripts(article);
        }
        super.writePage();
    }

    private String decode(TextPosition p) {
        String value = p.getUnicode();
        if (value.length() != 1) return value;
        String font = p.getFont().getName();
        if (font == null) return value;
        font = font.substring(font.indexOf('+') + 1);
        char c = value.charAt(0);
        math |= font.equals("SymbolMT") || font.equals("MT-Extra") || font.equals("CambriaMath")
                || "∑∫√≤≥±χσμ".indexOf(c) >= 0;
        String decoded = symbol(font, c);
        if ("∑∫√".contains(decoded)) uncertain = true;
        return decoded;
    }

    static String symbol(String font, char c) {
        String value = String.valueOf(c);
        if (font.equals("MT-Extra") && c == 0xf04c) return "⋯";
        if (!font.equals("SymbolMT") || c < 0xf020 || c > 0xf0fe) return value;
        // Adobe 字形表将 mu 解释为微符号；SymbolMT 数学变量需要与用户输入的希腊字母匹配。
        if (c == 0xf06d) return "μ";
        String name = SymbolEncoding.INSTANCE.getName(c - 0xf000);
        String mapped = GlyphList.getAdobeGlyphList().toUnicode(name);
        if (mapped == null || mapped.isBlank() || mapped.codePoints().anyMatch(PdfReadingStripper::privateUse)) {
            return value;
        }
        return mapped;
    }

    static boolean privateUse(int c) {
        return Character.getType(c) == Character.PRIVATE_USE;
    }

    private void bindScripts(List<TextPosition> article) {
        List<TextPosition> sorted = article.stream().filter(p -> p.getDir() == 0 && !output.get(p).isBlank())
                .sorted(Comparator.comparingDouble(TextPosition::getXDirAdj)).toList();
        Map<TextPosition, Map<String, List<TextPosition>>> groups = new IdentityHashMap<>();
        for (int i = 0; i < sorted.size(); i++) {
            TextPosition script = sorted.get(i);
            if (!output.get(script).matches("[0-9a-z]")) continue;
            TextPosition base = findBase(sorted, i);
            if (base == null) continue;
            String slot = script.getYDirAdj() < base.getYDirAdj() ? "^" : "_";
            if (slot.equals("^") && (!Character.isDigit(output.get(script).charAt(0)) || uncertainExponent(sorted, i))) {
                uncertain = true;
                continue;
            }
            groups.computeIfAbsent(base, k -> new HashMap<>())
                    .computeIfAbsent(slot, k -> new ArrayList<>()).add(script);
        }
        var nested = java.util.Collections.newSetFromMap(new IdentityHashMap<TextPosition, Boolean>());
        groups.values().forEach(slots -> slots.values().forEach(nested::addAll));
        groups.forEach((base, slots) -> {
            if (slots.values().stream().anyMatch(list -> list.size() != 1)
                    || slots.size() == 1 && slots.values().iterator().next().getFirst().getXDirAdj()
                            - base.getXDirAdj() - base.getWidthDirAdj() > base.getXScale() * SINGLE_SCRIPT_GAP
                    || nested.contains(base) || slots.values().stream().anyMatch(l -> groups.containsKey(l.getFirst()))) {
                uncertain = true;
                return;
            }
            for (String slot : List.of("_", "^")) {
                if (!slots.containsKey(slot)) continue;
                TextPosition script = slots.get(slot).getFirst();
                output.put(base, output.get(base) + slot + output.get(script));
                output.put(script, "");
            }
        });
        article.removeIf(p -> output.get(p).isEmpty());
    }

    // 同高度的相邻字符可能属于整个指数，不能只把其中一个字符拼到主体上。
    private boolean uncertainExponent(List<TextPosition> sorted, int i) {
        TextPosition p = sorted.get(i);
        float size = p.getXScale();
        for (int j = Math.max(0, i - NEIGHBOURS); j < Math.min(sorted.size(), i + NEIGHBOURS + 1); j++) {
            TextPosition other = sorted.get(j);
            if (i != j && Math.abs(other.getYDirAdj() - p.getYDirAdj()) < size * 0.15
                    && Math.abs(other.getXDirAdj() - p.getXDirAdj()) < size
                    && output.get(other).matches("[+−0-9a-z-]")) return true;
        }
        return false;
    }

    private TextPosition findBase(List<TextPosition> sorted, int i) {
        TextPosition script = sorted.get(i);
        float size = script.getXScale();
        if (size <= 0) return null;
        for (int j = i - 1; j >= 0 && j >= i - NEIGHBOURS; j--) {
            TextPosition base = sorted.get(j);
            float em = base.getXScale();
            if (size > em * SCRIPT_RATIO || size < em * 0.45) continue;
            float gap = script.getXDirAdj() - base.getXDirAdj() - base.getWidthDirAdj();
            float dy = Math.abs(script.getYDirAdj() - base.getYDirAdj());
            if (gap < -em * 0.18 || gap > em * PAIRED_SCRIPT_GAP || dy < em * 0.18 || dy > em * 0.85) continue;
            if (output.get(base).matches("[a-zA-Zα-ωΑ-Ω)]")) return base;
            uncertain = true;
            return null;
        }
        return null;
    }

    @Override
    protected void writeString(String text, List<TextPosition> positions) throws IOException {
        StringBuilder original = new StringBuilder();
        StringBuilder decoded = new StringBuilder();
        for (TextPosition p : positions) {
            original.append(p.getUnicode());
            decoded.append(output.getOrDefault(p, p.getUnicode()));
        }
        super.writeString(text.contentEquals(original) ? decoded.toString() : text, positions);
    }
}
