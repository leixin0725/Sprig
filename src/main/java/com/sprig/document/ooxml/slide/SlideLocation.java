package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 幻灯片定位语法。读取、检索、渲染接受 {@code slide:N} / {@code slides:N-M}（可带 ! 片段后缀，便于直接回传检索命中）；
 * 文字变更只接受 {@code slide:N!shape:M}、{@code slide:N!title}、{@code slide:N!body}、{@code slide:N!notes}。
 * 页内形状序号与读取输出中的「形状 M」一致，从 1 起按顶层形状原始顺序编号。
 */
final class SlideLocation {

    record SlideRange(int start, int end) {
        int count() {
            return end - start + 1;
        }

        boolean single() {
            return start == end;
        }

        String text() {
            return single() ? "slide:" + start : "slides:" + start + "-" + end;
        }
    }

    enum TargetKind { SHAPE, TITLE, BODY, NOTES }

    record Target(int slide, TargetKind kind, int shapeNumber) {
    }

    record Cursor(boolean overview, int slide, int offset, int end) {
    }

    private static final Pattern RANGE = Pattern.compile("^slides?:(\\d+)(?:-(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TARGET = Pattern.compile(
            "^slide:(\\d+)!(shape:(\\d+)|title|body|notes)$", Pattern.CASE_INSENSITIVE);
    // 单页续读为 slide:N@offset；多页范围续读在末尾附带 !结束页（如 slide:2@120!5），保证不越过原请求范围。
    private static final Pattern SLIDE_CURSOR = Pattern.compile("^slide:(\\d+)@(\\d+)(?:!(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OVERVIEW_CURSOR = Pattern.compile("^overview@(\\d+)$", Pattern.CASE_INSENSITIVE);

    private SlideLocation() {
    }

    static SlideRange range(String location, int slideCount) {
        if (slideCount <= 0) {
            throw new SprigException("演示文稿不包含幻灯片，无法读取");
        }
        String base = base(location);
        if (base.isEmpty()) {
            return new SlideRange(1, slideCount);
        }
        Matcher matcher = RANGE.matcher(base);
        if (!matcher.matches()) {
            throw invalidRange(location, slideCount);
        }
        int start = parsePositive(matcher.group(1), location, slideCount);
        int end = matcher.group(2) == null ? start : parsePositive(matcher.group(2), location, slideCount);
        if (start > end || end > slideCount) {
            throw outOfRange(location, slideCount);
        }
        return new SlideRange(start, end);
    }

    static Target target(String location, int slideCount) {
        String raw = location == null ? "" : location.trim();
        Matcher matcher = TARGET.matcher(raw);
        if (!matcher.matches()) {
            throw new SprigException("变更定位无效: " + raw
                    + "（仅支持 slide:N!shape:M、slide:N!title、slide:N!body、slide:N!notes）");
        }
        int slide = parsePositive(matcher.group(1), raw, slideCount);
        if (slide > slideCount) {
            throw outOfRange(raw, slideCount);
        }
        String action = matcher.group(2).toLowerCase(Locale.ROOT);
        if (action.startsWith("shape:")) {
            int shape = parsePositive(matcher.group(3), raw, slideCount);
            return new Target(slide, TargetKind.SHAPE, shape);
        }
        return new Target(slide, switch (action) {
            case "title" -> TargetKind.TITLE;
            case "body" -> TargetKind.BODY;
            default -> TargetKind.NOTES;
        }, 0);
    }

    /** 解析读取续读游标：slide:N@offset；概览续读为 overview@offset。非法游标给出可执行提示。 */
    static Cursor cursor(String raw) {
        String value = raw == null ? "" : raw.trim();
        Matcher slide = SLIDE_CURSOR.matcher(value);
        if (slide.matches()) {
            int slideNumber = parseCursorInt(slide.group(1), value);
            int offset = parseCursorInt(slide.group(2), value);
            int end = slide.group(3) == null ? slideNumber : parseCursorInt(slide.group(3), value);
            if (end < slideNumber) {
                throw new SprigException("读取游标无效: " + value + "（结束页不能早于当前页）");
            }
            return new Cursor(false, slideNumber, offset, end);
        }
        Matcher overview = OVERVIEW_CURSOR.matcher(value);
        if (overview.matches()) {
            return new Cursor(true, 0, parseCursorInt(overview.group(1), value), 0);
        }
        throw new SprigException("读取游标无效: " + value + "（应为 slide:N@offset 或 overview@offset）");
    }

    /** 单页读取（slide:N）续读游标。 */
    static String slideCursor(int slide, int offset) {
        return "slide:" + slide + "@" + offset;
    }

    /** 多页范围（slides:N-M）续读游标：附带结束页，续读时不会越过原范围。 */
    static String slideCursor(int slide, int offset, int end) {
        return slide == end ? slideCursor(slide, offset) : "slide:" + slide + "@" + offset + "!" + end;
    }

    static String overviewCursor(int offset) {
        return "overview@" + offset;
    }

    private static String base(String location) {
        String raw = location == null ? "" : location.trim();
        int bang = raw.indexOf('!');
        return (bang >= 0 ? raw.substring(0, bang) : raw).trim();
    }

    private static int parsePositive(String digits, String original, int slideCount) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            throw outOfRange(original, slideCount);
        }
    }

    private static int parseCursorInt(String digits, String original) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            throw new SprigException("读取游标无效: " + original + "（偏移必须是整数）", ex);
        }
    }

    private static SprigException invalidRange(String location, int slideCount) {
        return new SprigException("幻灯片定位无效: " + location
                + "（支持 slide:N 或 slides:N-M，N 从 1 起且不超过 " + slideCount + "）");
    }

    private static SprigException outOfRange(String location, int slideCount) {
        return new SprigException("幻灯片范围超出演示文稿: " + location
                + "（共 " + slideCount + " 张，N 从 1 起且不超过页数）");
    }
}
