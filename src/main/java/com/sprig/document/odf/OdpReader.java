package com.sprig.document.odf;

import com.fasterxml.jackson.databind.JsonNode;
import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODP 读取实现：概览、整页/局部范围、长内容续读；只读静态文字内容，不伪造整页渲染。 */
final class OdpReader {

    private static final String CURSOR = "odp1.";
    static final List<String> READ_MISSING = List.of(
            "无整页视觉渲染：未内置排版引擎，幻灯片版式、字体与图形位置无法还原；嵌入图片可用 renderVisual 的 image:N 提取",
            "复杂动画、切换效果、图表与嵌入对象可能未完整读取；图表数据取不到时会在读取结果与概览中标 missing",
            "未读取批注（comments）与备注以外的演示对象；表格仅输出有内容的非覆盖单元格");
    private static final Pattern SLIDES_RANGE = Pattern.compile("^slides:([1-9]\\d{0,6})(?:-([1-9]\\d{0,6}))?$");
    private static final Pattern SLIDE_ONE = Pattern.compile("^slide:([1-9]\\d{0,6})(?:!(frame:([1-9]\\d{0,6})|title|body|notes))?$");
    private static final Pattern FRAME_TAG = Pattern.compile("^frame:([1-9]\\d{0,6})$");

    private OdpReader() {
    }

    static DocumentReadResult read(OdfContainer.Loaded loaded, OdpModel model, DocumentReadRequest request) {
        Path file = loaded.file();
        String title = OdpRenderer.titleOf(model, file);
        List<String> missing = new ArrayList<>(READ_MISSING);
        missing.addAll(OdpRenderer.missingOf(loaded, model));
        if (request.mode() == DocumentReadRequest.Mode.CONTINUE) {
            return continueRead(loaded, model, request, title, missing);
        }
        if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
            return overview(loaded, model, file, request.maxChars(), title, missing);
        }
        if (request.location().isBlank()) {
            throw new SprigException("RANGE 读取需要 location：slide:N、slides:N-M、slide:N!frame:M、slide:N!title、slide:N!body 或 slide:N!notes");
        }
        SlideLocation location = parseLocation(model, request.location());
        return rangeRead(loaded, model, location, request.maxChars(), title, missing);
    }

    private record SlideLocation(int start, int end, String target, boolean range, boolean clamped) {
        String label() {
            if (range) {
                return "slides:" + start + (end != start ? "-" + end : "");
            }
            return "slide:" + start + (target.isEmpty() ? "" : "!" + target);
        }
    }

    private static SlideLocation parseLocation(OdpModel model, String raw) {
        String location = raw.trim();
        int count = model.slideCount();
        Matcher rangeMatcher = SLIDES_RANGE.matcher(location);
        if (rangeMatcher.matches()) {
            int start = Integer.parseInt(rangeMatcher.group(1));
            int end = rangeMatcher.group(2) == null ? start : Integer.parseInt(rangeMatcher.group(2));
            if (end < start) {
                throw new SprigException("幻灯片范围起止颠倒: " + location);
            }
            if (start > count) {
                throw new SprigException("幻灯片序号 " + start + " 超出范围（共 " + count + " 页）");
            }
            boolean clamped = end > count;
            return new SlideLocation(start, Math.min(end, count), "", true, clamped);
        }
        Matcher one = SLIDE_ONE.matcher(location);
        if (!one.matches()) {
            throw new SprigException("不支持的读取位置: " + location
                    + "（支持 slide:N、slides:N-M、slide:N!frame:M、slide:N!title、slide:N!body、slide:N!notes）");
        }
        int number = Integer.parseInt(one.group(1));
        if (number > count) {
            throw new SprigException("幻灯片序号 " + number + " 超出范围（共 " + count + " 页）");
        }
        String target = one.group(2) == null ? "" : one.group(2);
        if (target.startsWith("frame:")) {
            OdpModel.Slide slide = model.slide(number);
            int frameNumber = Integer.parseInt(FRAME_TAG.matcher(target).matches() ? target.substring("frame:".length()) : "0");
            if (frameNumber < 1 || frameNumber > slide.frames().size()) {
                throw new SprigException("第 " + number + " 页没有 " + target + "（共 " + slide.frames().size() + " 个顶层形状/文本框）");
            }
        }
        return new SlideLocation(number, number, target, false, false);
    }


    private static List<String> overviewLines(OdfContainer.Loaded loaded, OdpModel model, Path file) {
        List<String> lines = new ArrayList<>();
        lines.add("文档：" + file.getFileName() + "（ODP，OpenDocument 演示文稿）");
        int frames = 0;
        int tables = 0;
        int notesPages = 0;
        for (OdpModel.Slide slide : model.slides()) {
            frames += slide.frames().size();
            for (OdpModel.Frame frame : slide.frames()) {
                tables += frame.tables().size();
            }
            if (!slide.notes().isEmpty() || !slide.notesImages().isEmpty()) {
                notesPages++;
            }
        }
        lines.add("幻灯片：" + model.slideCount() + " 页；顶层形状/文本框：" + frames + " 个；表格：" + tables + " 个；图片："
                + model.images().count() + " 张；含备注页：" + notesPages + " 页");
        for (OdpModel.Slide slide : model.slides()) {
            int slideTables = 0;
            int slideImages = slide.notesImages().size();
            int textFrames = 0;
            for (OdpModel.Frame frame : slide.frames()) {
                slideTables += frame.tables().size();
                slideImages += frame.images().size();
                if (!frame.text().isBlank()) {
                    textFrames++;
                }
            }
            StringBuilder line = new StringBuilder("- slide:").append(slide.number()).append(" · 标题：");
            String title = TextSlicing.singleLine(slide.titleText(), 60);
            line.append(title.isEmpty() ? "（无标题）" : title);
            line.append(" ｜ 形状 ").append(slide.frames().size()).append("（文本框 ").append(textFrames)
                    .append("、表格 ").append(slideTables).append("、图片 ").append(slideImages).append("）｜ 备注：")
                    .append(slide.notes().isEmpty() && slide.notesImages().isEmpty() ? "无" : "有");
            if (slide.animation()) {
                line.append(" ｜ 含动画");
            }
            if (slide.chartMissing()) {
                line.append(" ｜ 图表数据缺失");
            }
            lines.add(line.toString());
        }
        if (model.slideCount() == 0) {
            lines.add("（演示文稿不包含幻灯片）");
        }
        lines.add("定位提示：slide:N 或 slides:N-M 读取整页；slide:N!frame:M / !title / !body / !notes 读取局部；图片视觉输入用 image:N");
        return lines;
    }

    private static DocumentReadResult overview(OdfContainer.Loaded loaded, OdpModel model, Path file, int maxChars,
                                               String title, List<String> missing) {
        List<String> lines = overviewLines(loaded, model, file);
        OdfPaging.LinePage page = OdfPaging.pageLines(lines, 0, 0, maxChars);
        String continuation = page.complete() ? null
                : OdfCursor.encode(CURSOR, "k", "o", "l", page.nextLine(), "o", page.nextOffset());
        String coverage = "演示文稿概览（幻灯片 " + model.slideCount() + " 页）"
                + (page.complete() ? "；已全部返回" : "；概览未读完，请按 continuation 续读");
        DocumentFragment fragment = new DocumentFragment("overview", page.body(), "OUTLINE", List.of(), page.complete());
        return new DocumentReadResult(DocumentFormat.ODP, "", title, coverage, page.complete(), continuation,
                List.of(fragment), missing);
    }

    private record UnitsPage(List<DocumentFragment> fragments, boolean complete, int nextSlide, int nextOffset, int chars) {
    }

    private static UnitsPage pageSlides(List<String> texts, IntFunction<String> locations, int start, int end,
                                        int fromSlide, int fromOffset, int maxChars) {
        if (fromSlide < start || fromSlide > end || fromOffset < 0) {
            throw new SprigException("幻灯片续读游标已失效，请重新读取");
        }
        String firstText = texts.get(fromSlide - start);
        if (fromOffset > firstText.length()) {
            throw new SprigException("幻灯片续读游标偏移量超出内容长度，请重新读取");
        }
        List<DocumentFragment> fragments = new ArrayList<>();
        int used = 0;
        for (int slide = fromSlide; slide <= end; slide++) {
            String text = texts.get(slide - start);
            int offset = slide == fromSlide ? fromOffset : 0;
            int remaining = text.length() - offset;
            int available = maxChars - used;
            String location = locations.apply(slide);
            if (remaining <= available) {
                fragments.add(new DocumentFragment(location, text.substring(offset), "TEXT_LAYER", List.of(), true));
                used += remaining;
                continue;
            }
            if (available <= 0) {
                return new UnitsPage(fragments, false, slide, offset, used);
            }
            fragments.add(new DocumentFragment(location, text.substring(offset, offset + available), "TEXT_LAYER",
                    List.of(), false));
            used += available;
            return new UnitsPage(fragments, false, slide, offset + available, used);
        }
        return new UnitsPage(fragments, true, 0, 0, used);
    }

    private static List<String> buildTexts(OdfContainer.Loaded loaded, OdpModel model, int start, int end, String target) {
        List<String> texts = new ArrayList<>();
        for (int slide = start; slide <= end; slide++) {
            texts.add(OdpRenderer.unitText(loaded, model, slide, target));
        }
        return texts;
    }

    private static IntFunction<String> locations(int start, String target) {
        return slide -> "slide:" + slide + (target.isEmpty() ? "" : "!" + target);
    }

    private static DocumentReadResult rangeRead(OdfContainer.Loaded loaded, OdpModel model, SlideLocation location,
                                                int maxChars, String title, List<String> missing) {
        List<String> texts = buildTexts(loaded, model, location.start(), location.end(), location.target());
        UnitsPage page = pageSlides(texts, locations(location.start(), location.target()), location.start(),
                location.end(), location.start(), 0, maxChars);
        String continuation = page.complete() ? null : OdfCursor.encode(CURSOR, "k", "s", "a", location.start(),
                "b", location.end(), "i", page.nextSlide(), "o", page.nextOffset(), "t", location.target());
        String coverage = readCoverage(location, page, false);
        return new DocumentReadResult(DocumentFormat.ODP, "", title, coverage, page.complete(), continuation,
                page.fragments(), missing);
    }

    private static String readCoverage(SlideLocation location, UnitsPage page, boolean continuation) {
        StringBuilder coverage = new StringBuilder(location.label());
        coverage.append("（本次返回 ").append(page.fragments().size()).append(" 个片段，正文 ").append(page.chars()).append(" 字符");
        if (location.clamped()) {
            coverage.append("；请求终点超出页数，已截断到 slide:").append(location.end());
        }
        coverage.append(page.complete() ? "；请求范围已读完" : "；未读完，请按 continuation 续读").append("）");
        return coverage.toString();
    }

    private static DocumentReadResult continueRead(OdfContainer.Loaded loaded, OdpModel model,
                                                   DocumentReadRequest request, String title, List<String> missing) {
        JsonNode cursor = OdfCursor.decode(CURSOR, request.cursor(), "ODP 读取");
        String kind = OdfCursor.textField(cursor, "k", "ODP 读取");
        if ("o".equals(kind)) {
            List<String> lines = overviewLines(loaded, model, loaded.file());
            int line = OdfCursor.intField(cursor, "l", "ODP 读取");
            int offset = OdfCursor.intField(cursor, "o", "ODP 读取");
            if (line > lines.size() || (line < lines.size() && offset > lines.get(line).length())) {
                throw new SprigException("ODP 概览续读游标已失效，请重新读取 OVERVIEW");
            }
            OdfPaging.LinePage page = OdfPaging.pageLines(lines, line, offset, request.maxChars());
            String continuation = page.complete() ? null
                    : OdfCursor.encode(CURSOR, "k", "o", "l", page.nextLine(), "o", page.nextOffset());
            String coverage = "演示文稿概览（续读自第 " + (line + 1) + " 行）"
                    + (page.complete() ? "；已全部返回" : "；概览未读完，请按 continuation 续读");
            return new DocumentReadResult(DocumentFormat.ODP, "", title, coverage, page.complete(), continuation,
                    List.of(new DocumentFragment("overview", page.body(), "OUTLINE", List.of(), page.complete())), missing);
        }
        if (!"s".equals(kind)) {
            throw new SprigException("ODP 读取续读游标类型未知，请重新读取");
        }
        int a = OdfCursor.intField(cursor, "a", "ODP 读取");
        int b = OdfCursor.intField(cursor, "b", "ODP 读取");
        int i = OdfCursor.intField(cursor, "i", "ODP 读取");
        int offset = OdfCursor.intField(cursor, "o", "ODP 读取");
        String target = OdfCursor.textField(cursor, "t", "ODP 读取");
        if (a < 1 || b < a || b > model.slideCount() || i < a || i > b) {
            throw new SprigException("ODP 幻灯片续读游标已失效（页数或范围已变化），请重新读取");
        }
        List<String> texts = buildTexts(loaded, model, a, b, target);
        UnitsPage page = pageSlides(texts, locations(a, target), a, b, i, offset, request.maxChars());
        String continuation = page.complete() ? null : OdfCursor.encode(CURSOR, "k", "s", "a", a, "b", b,
                "i", page.nextSlide(), "o", page.nextOffset(), "t", target);
        SlideLocation location = new SlideLocation(a, b, target, target.isEmpty() && a != b, false);
        String coverage = readCoverage(location, page, true) + "；续读自 slide:" + i + (offset > 0 ? "@" + offset : "");
        return new DocumentReadResult(DocumentFormat.ODP, "", title, coverage, page.complete(), continuation,
                page.fragments(), missing);
    }

}
