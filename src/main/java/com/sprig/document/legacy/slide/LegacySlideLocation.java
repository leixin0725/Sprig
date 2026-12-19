package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 旧版 PPT 的定位语法：读取与渲染接受 {@code slide:N} / {@code slides:N-M}（可带 ! 片段后缀，便于回传检索命中）。
 * 页内形状序号与读取输出中的「形状 M」一致，从 1 起按顶层形状原始顺序编号。
 */
final class LegacySlideLocation {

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

    record Cursor(boolean overview, int slide, int offset, int end) {
    }

    private static final Pattern RANGE = Pattern.compile("^slides?:(\\d+)(?:-(\\d+))?$", Pattern.CASE_INSENSITIVE);
    // 单页续读为 slide:N@offset；多页范围续读在末尾附带 !结束页（如 slide:2@120!4），保证不越过原请求范围。
    private static final Pattern SLIDE_CURSOR = Pattern.compile("^slide:(\\d+)@(\\d+)(?:!(\\d+))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern OVERVIEW_CURSOR = Pattern.compile("^overview@(\\d+)$", Pattern.CASE_INSENSITIVE);

    private LegacySlideLocation() {
    }

    static SlideRange range(String location, int slideCount) {
        if (slideCount <= 0) {
            throw new SprigException("演示文稿不包含幻灯片，无法读取");
        }
        String raw = location == null ? "" : location.trim();
        int bang = raw.indexOf('!');
        String base = (bang >= 0 ? raw.substring(0, bang) : raw).trim();
        if (base.isEmpty()) {
            return new SlideRange(1, slideCount);
        }
        Matcher matcher = RANGE.matcher(base);
        if (!matcher.matches()) {
            throw new SprigException("幻灯片定位无效: " + location
                    + "（支持 slide:N 或 slides:N-M，N 从 1 起且不超过 " + slideCount + "）");
        }
        int start = parsePositive(matcher.group(1), location, slideCount);
        int end = matcher.group(2) == null ? start : parsePositive(matcher.group(2), location, slideCount);
        if (start > end || end > slideCount) {
            throw new SprigException("幻灯片范围超出演示文稿: " + location
                    + "（共 " + slideCount + " 张，N 从 1 起且不超过页数）");
        }
        return new SlideRange(start, end);
    }

    static Cursor cursor(String raw) {
        String value = raw == null ? "" : raw.trim();
        Matcher slide = SLIDE_CURSOR.matcher(value);
        if (slide.matches()) {
            int slideNumber = parseInt(slide.group(1), value);
            int offset = parseInt(slide.group(2), value);
            int end = slide.group(3) == null ? slideNumber : parseInt(slide.group(3), value);
            if (end < slideNumber) {
                throw new SprigException("读取游标无效: " + value + "（结束页不能早于当前页）");
            }
            return new Cursor(false, slideNumber, offset, end);
        }
        Matcher overview = OVERVIEW_CURSOR.matcher(value);
        if (overview.matches()) {
            return new Cursor(true, 0, parseInt(overview.group(1), value), 0);
        }
        throw new SprigException("读取游标无效: " + value + "（应为 slide:N@offset 或 overview@offset）");
    }

    static String slideCursor(int slide, int offset) {
        return "slide:" + slide + "@" + offset;
    }

    static String slideCursor(int slide, int offset, int end) {
        return slide == end ? slideCursor(slide, offset) : "slide:" + slide + "@" + offset + "!" + end;
    }

    static String overviewCursor(int offset) {
        return "overview@" + offset;
    }

    private static int parsePositive(String digits, String original, int slideCount) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            throw new SprigException("幻灯片定位无效: " + original + "（N 必须是整数）", ex);
        }
    }

    private static int parseInt(String digits, String original) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ex) {
            throw new SprigException("读取游标无效: " + original + "（偏移必须是整数）", ex);
        }
    }
}
