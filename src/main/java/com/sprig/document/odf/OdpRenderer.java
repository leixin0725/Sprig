package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.TextSlicing;
import org.w3c.dom.Element;

import java.nio.file.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** ODP 单元渲染：整页/文本框/备注/表格/图片/图表说明；frame:M 为页内顶层形状编号（不含备注内形状）。 */
final class OdpRenderer {

    private static final Pattern FRAME_TAG = Pattern.compile("^frame:([1-9]\\d{0,6})$");

    private OdpRenderer() {
    }

    static String excerpt(OdpModel model) {
        for (OdpModel.Slide slide : model.slides()) {
            String title = TextSlicing.singleLine(slide.titleText(), 80);
            if (!title.isEmpty()) {
                return title + " · 第 " + slide.number() + " 页";
            }
        }
        for (OdpModel.Slide slide : model.slides()) {
            for (OdpModel.Frame frame : slide.frames()) {
                String text = TextSlicing.singleLine(frame.text(), 160);
                if (!text.isEmpty()) {
                    return text;
                }
                for (OdfTable.Grid grid : frame.tables()) {
                    for (int r = 1; r <= grid.rows(); r++) {
                        for (OdfTable.GridCell cell : grid.row(r)) {
                            if (cell.hasContent() && !cell.text().isBlank()) {
                                return TextSlicing.singleLine(cell.text(), 160);
                            }
                        }
                    }
                }
            }
            String notes = TextSlicing.singleLine(slide.notes(), 160);
            if (!notes.isEmpty()) {
                return notes;
            }
        }
        return "（无文字内容）";
    }

    static List<String> missingOf(OdfContainer.Loaded loaded, OdpModel model) {
        List<String> missing = new ArrayList<>();
        int animations = 0;
        boolean chartMissing = false;
        for (OdpModel.Slide slide : model.slides()) {
            if (slide.animation()) {
                animations++;
            }
            chartMissing |= slide.chartMissing();
        }
        if (animations > 0) {
            missing.add("有 " + animations + " 页包含动画/切换效果，未解析动画时序与触发关系");
        }
        if (chartMissing) {
            missing.add("部分图表对象的数据未能提取（图表数据缺失），仅保留了所在形状的说明");
        }
        if (model.slideCount() == 0) {
            missing.add("演示文稿不包含幻灯片（draw:page 数为 0）");
        }
        return missing;
    }


    static String titleOf(OdpModel model, Path file) {
        for (OdpModel.Slide slide : model.slides()) {
            String title = TextSlicing.singleLine(slide.titleText(), 80);
            if (!title.isEmpty()) {
                return title;
            }
        }
        return file.getFileName().toString();
    }


    static String frameLocation(OdpModel.Slide slide, OdpModel.Frame frame) {
        if (frame.title()) {
            return "slide:" + slide.number() + "!title";
        }
        if (frame.body()) {
            return "slide:" + slide.number() + "!body";
        }
        return "slide:" + slide.number() + "!frame:" + frame.number();
    }

    static OdpModel.Frame resolveFrame(OdpModel.Slide slide, String target) {
        if ("title".equals(target)) {
            OdpModel.Frame frame = slide.titleFrame();
            if (frame == null) {
                throw new SprigException("第 " + slide.number() + " 页没有标题框（presentation:class=title 或标题样式）；可用 slide:"
                        + slide.number() + "!frame:M 定位具体文本框");
            }
            return frame;
        }
        if ("body".equals(target)) {
            OdpModel.Frame frame = slide.bodyFrame();
            if (frame == null) {
                throw new SprigException("第 " + slide.number() + " 页没有正文框（presentation:class=body 或非空正文形状）；可用 slide:"
                        + slide.number() + "!frame:M 定位具体文本框");
            }
            return frame;
        }
        Matcher matcher = FRAME_TAG.matcher(target);
        if (matcher.matches()) {
            int number = Integer.parseInt(matcher.group(1));
            if (number < 1 || number > slide.frames().size()) {
                throw new SprigException("第 " + slide.number() + " 页没有 frame:" + number + "（共 " + slide.frames().size()
                        + " 个顶层形状/文本框）");
            }
            return slide.frames().get(number - 1);
        }
        throw new SprigException("不支持的幻灯片局部定位: " + target + "（支持 frame:M、title、body、notes）");
    }

    static String unitText(OdfContainer.Loaded loaded, OdpModel model, int slideNumber, String target) {
        OdpModel.Slide slide = model.slide(slideNumber);
        if (target.isEmpty()) {
            return slideBody(loaded, slide);
        }
        if ("notes".equals(target)) {
            return notesBody(loaded, slide);
        }
        return frameBody(loaded, slide, resolveFrame(slide, target));
    }

    static String slideBody(OdfContainer.Loaded loaded, OdpModel.Slide slide) {
        StringBuilder body = new StringBuilder();
        body.append("第 ").append(slide.number()).append(" 页（slide:").append(slide.number()).append("）");
        String title = slide.titleText();
        if (!title.isEmpty()) {
            body.append(" · 标题：").append(TextSlicing.singleLine(title, 80));
        }
        body.append('\n');
        int tables = 0;
        int images = slide.notesImages().size();
        for (OdpModel.Frame frame : slide.frames()) {
            tables += frame.tables().size();
            images += frame.images().size();
        }
        body.append("对象：顶层形状/文本框 ").append(slide.frames().size()).append(" 个，表格 ").append(tables)
                .append(" 个，图片 ").append(images).append(" 张，备注：").append(slide.notes().isEmpty() && slide.notesImages().isEmpty() ? "无" : "有")
                .append('\n');
        if (slide.frames().isEmpty()) {
            body.append("（本页没有文本框、表格或图片）\n");
        }
        for (OdpModel.Frame frame : slide.frames()) {
            appendFrame(body, loaded, slide, frame);
        }
        if (!slide.notes().isEmpty() || !slide.notesImages().isEmpty()) {
            appendNotes(body, loaded, slide);
        }
        return body.toString();
    }

    static String frameBody(OdfContainer.Loaded loaded, OdpModel.Slide slide, OdpModel.Frame frame) {
        StringBuilder body = new StringBuilder();
        appendFrame(body, loaded, slide, frame);
        return body.toString();
    }

    static void appendFrame(StringBuilder body, OdfContainer.Loaded loaded, OdpModel.Slide slide,
                                    OdpModel.Frame frame) {
        String location = frameLocation(slide, frame);
        body.append('[').append(location).append(" · ").append(frame.kindLabel()).append("]\n");
        boolean any = false;
        if (!frame.text().isEmpty()) {
            body.append(frame.text()).append('\n');
            any = true;
        }
        for (OdfTable.Grid grid : frame.tables()) {
            appendTable(body, grid);
            any = true;
        }
        for (OdfImages.Ref image : frame.images()) {
            body.append("图片 image:").append(image.index()).append(' ').append(OdfImages.describe(loaded.document(), image))
                    .append('（').append(OdfImages.shortHref(image)).append("）\n");
            any = true;
        }
        if (!frame.chartText().isEmpty()) {
            body.append(frame.chartText()).append('\n');
            any = true;
        }
        if (frame.chartMissing()) {
            body.append("图表对象：数据未能提取（图表数据缺失，仅保留对象引用）\n");
            any = true;
        }
        if (!any) {
            body.append("（空白形状）\n");
        }
    }

    static void appendTable(StringBuilder body, OdfTable.Grid grid) {
        body.append("表格「").append(grid.name()).append("」").append(grid.rows()).append(" 行 × ").append(grid.cols()).append(" 列\n");
        for (int r = 1; r <= grid.rows(); r++) {
            List<String> cells = new ArrayList<>();
            for (OdfTable.GridCell cell : grid.row(r)) {
                if (!cell.covered() && cell.hasContent()) {
                    cells.add(OdfDom.coord(r, cell.col()) + "=" + TextSlicing.singleLine(cell.text(), 200));
                }
            }
            if (!cells.isEmpty()) {
                body.append("  ").append(String.join(" | ", cells)).append('\n');
            }
        }
    }

    static String notesBody(OdfContainer.Loaded loaded, OdpModel.Slide slide) {
        StringBuilder body = new StringBuilder();
        body.append("第 ").append(slide.number()).append(" 页（slide:").append(slide.number()).append("!notes）\n");
        if (slide.notes().isEmpty() && slide.notesImages().isEmpty()) {
            body.append("（本页没有备注）\n");
            return body.toString();
        }
        appendNotes(body, loaded, slide);
        return body.toString();
    }

    static void appendNotes(StringBuilder body, OdfContainer.Loaded loaded, OdpModel.Slide slide) {
        body.append("[slide:").append(slide.number()).append("!notes · 备注]\n");
        if (!slide.notes().isEmpty()) {
            body.append(slide.notes()).append('\n');
        }
        for (OdfImages.Ref image : slide.notesImages()) {
            body.append("备注图片 image:").append(image.index()).append(' ').append(OdfImages.describe(loaded.document(), image))
                    .append('（').append(OdfImages.shortHref(image)).append("）\n");
        }
    }

}
