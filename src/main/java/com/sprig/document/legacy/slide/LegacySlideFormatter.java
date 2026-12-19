package com.sprig.document.legacy.slide;

import com.sprig.document.support.TextSlicing;

import java.util.ArrayList;
import java.util.List;

/**
 * 旧版 PPT 的概览、幻灯片正文与检索单元格式化；形状序号与 {@code slide:N!shape:M} 一致，
 * 表格单元格定位为 {@code slide:N!table:T!B2}（列字母+行号，均从 1 起）。
 */
final class LegacySlideFormatter {

    record SearchUnit(String location, String kind, String title, String text) {
    }

    private LegacySlideFormatter() {
    }

    static String overviewText(String fileName, List<LegacySlideContent.Slide> slides) {
        StringBuilder builder = new StringBuilder();
        builder.append("演示文稿：").append(fileName == null || fileName.isBlank() ? "（未命名）" : fileName).append('\n');
        builder.append("幻灯片总数：").append(slides.size()).append('\n');
        builder.append("默认定位：slide:1\n");
        for (LegacySlideContent.Slide slide : slides) {
            builder.append("[幻灯片 ").append(slide.number()).append("] 标题：")
                    .append(slide.title().isBlank() ? "（无标题）" : TextSlicing.singleLine(slide.title(), 60))
                    .append(" | 形状：").append(slide.shapeCount())
                    .append(" | 备注：").append(slide.hasNotes() ? "有" : "无")
                    .append(" | 表格：").append(slide.tableCount())
                    .append(" | 图表：0")
                    .append(" | 图片：").append(slide.pictureCount())
                    .append('\n');
        }
        return builder.toString();
    }

    static String slideText(LegacySlideContent.Slide slide) {
        StringBuilder builder = new StringBuilder();
        builder.append("=== 幻灯片 ").append(slide.number());
        if (!slide.title().isBlank()) {
            builder.append(" · ").append(TextSlicing.singleLine(slide.title(), 80));
        }
        builder.append(" ===\n");
        for (LegacySlideContent.Shape shape : slide.shapes()) {
            appendShape(builder, shape);
        }
        builder.append("备注：");
        if (slide.hasNotes()) {
            builder.append('\n').append(slide.notes());
        } else {
            builder.append("（无）");
        }
        builder.append('\n');
        return builder.toString();
    }

    private static void appendShape(StringBuilder builder, LegacySlideContent.Shape shape) {
        if (shape instanceof LegacySlideContent.TextShape text) {
            builder.append("[形状 ").append(text.index()).append(" | ").append(text.label()).append(']');
            if (!text.text().isEmpty()) {
                builder.append(' ').append(text.text());
            }
            builder.append('\n');
        } else if (shape instanceof LegacySlideContent.TableShape table) {
            appendTable(builder, table);
        } else if (shape instanceof LegacySlideContent.PictureShape picture) {
            appendPicture(builder, picture);
        } else if (shape instanceof LegacySlideContent.GroupShape group) {
            appendGroup(builder, group);
        } else if (shape instanceof LegacySlideContent.ObjectShape object) {
            builder.append("[形状 ").append(object.index()).append(" | 嵌入对象] ")
                    .append(object.progId().isBlank() ? "（未知 ProgId）" : object.progId());
            if (!object.fullName().isBlank()) {
                builder.append("（").append(object.fullName()).append("）");
            }
            builder.append("；内容未解析（旧版图表/嵌入对象限制）\n");
        } else if (shape instanceof LegacySlideContent.OtherShape other) {
            builder.append("[形状 ").append(other.index()).append(" | 其他形状] ").append(other.typeLabel()).append('\n');
        }
    }

    private static void appendTable(StringBuilder builder, LegacySlideContent.TableShape table) {
        builder.append("[形状 ").append(table.index()).append(" | 表格] ")
                .append(table.rows()).append(" 行 × ").append(table.columns()).append(" 列\n");
        for (int row = 0; row < table.cells().size(); row++) {
            List<String> cells = table.cells().get(row);
            builder.append("  ");
            for (int column = 0; column < cells.size(); column++) {
                if (column > 0) {
                    builder.append(" | ");
                }
                builder.append(columnName(column)).append(row + 1).append(": ")
                        .append(TextSlicing.singleLine(cells.get(column), 300));
            }
            builder.append('\n');
        }
        if (table.rows() == 0 || table.columns() == 0) {
            builder.append("  （空表格）\n");
        }
    }

    private static void appendPicture(StringBuilder builder, LegacySlideContent.PictureShape picture) {
        builder.append("[形状 ").append(picture.index()).append(" | 图片 ").append(picture.ordinal()).append("] ");
        builder.append(picture.format());
        builder.append("（");
        if (!picture.contentType().isBlank()) {
            builder.append(picture.contentType()).append("；");
        }
        if (picture.pixelWidth() > 0 && picture.pixelHeight() > 0) {
            builder.append(picture.pixelWidth()).append(" × ").append(picture.pixelHeight()).append(" 像素");
        } else {
            builder.append("像素尺寸未知");
        }
        builder.append("；显示 ").append(number(picture.displayWidth())).append(" × ")
                .append(number(picture.displayHeight())).append(" pt）\n");
    }

    private static void appendGroup(StringBuilder builder, LegacySlideContent.GroupShape group) {
        builder.append("[形状 ").append(group.index()).append(" | 组合] ");
        if (group.childTexts().isEmpty()) {
            builder.append("（无可读文本）\n");
            return;
        }
        builder.append("组合内文本 ").append(group.childTexts().size()).append(" 段\n");
        for (String text : group.childTexts()) {
            for (String line : text.split("\n", -1)) {
                builder.append("  ").append(line).append('\n');
            }
        }
    }

    static List<SearchUnit> searchUnits(LegacySlideContent.Slide slide) {
        List<SearchUnit> units = new ArrayList<>();
        String title = hitTitle(slide);
        int tableOrdinal = 0;
        for (LegacySlideContent.Shape shape : slide.shapes()) {
            if (shape instanceof LegacySlideContent.TextShape text) {
                if (!text.text().isBlank()) {
                    units.add(new SearchUnit("slide:" + slide.number() + "!shape:" + text.index(),
                            text.label(), title, text.text()));
                }
            } else if (shape instanceof LegacySlideContent.TableShape table) {
                tableOrdinal++;
                for (int row = 0; row < table.cells().size(); row++) {
                    List<String> cells = table.cells().get(row);
                    for (int column = 0; column < cells.size(); column++) {
                        String text = cells.get(column);
                        if (!text.isBlank()) {
                            units.add(new SearchUnit("slide:" + slide.number() + "!table:" + tableOrdinal + "!"
                                    + columnName(column) + (row + 1), "表格单元格", title, text));
                        }
                    }
                }
            } else if (shape instanceof LegacySlideContent.GroupShape group) {
                if (!group.combinedText().isBlank()) {
                    units.add(new SearchUnit("slide:" + slide.number() + "!shape:" + group.index(),
                            "组合文本", title, group.combinedText()));
                }
            }
        }
        if (slide.hasNotes()) {
            units.add(new SearchUnit("slide:" + slide.number() + "!notes", "备注", title, slide.notes()));
        }
        return units;
    }

    private static String hitTitle(LegacySlideContent.Slide slide) {
        return slide.title().isBlank()
                ? "第 " + slide.number() + " 张幻灯片"
                : TextSlicing.singleLine(slide.title(), 80);
    }

    static String columnName(int columnIndex) {
        StringBuilder builder = new StringBuilder();
        int value = columnIndex;
        do {
            builder.insert(0, (char) ('A' + value % 26));
            value = value / 26 - 1;
        } while (value >= 0);
        return builder.toString();
    }

    static String number(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.005) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.valueOf(Math.round(value * 100.0) / 100.0);
    }
}
