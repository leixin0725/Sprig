package com.sprig.document.ooxml.slide;

import com.sprig.document.support.TextSlicing;

import java.util.ArrayList;
import java.util.List;

/**
 * 把内容模型格式化为概览、幻灯片正文与检索单元。形状行使用 `[形状 M | 类型] 文本`，
 * M 与 {@code slide:N!shape:M} 完全一致；表格定位为 {@code slide:N!table:T!B2}（列字母+行号，均从 1 起）。
 */
final class PptxSlideFormatter {

    record SearchUnit(String location, String kind, String title, String text) {
    }

    private PptxSlideFormatter() {
    }

    static String overviewText(String fileName, List<PptxSlideContent.Slide> slides) {
        StringBuilder builder = new StringBuilder();
        builder.append("演示文稿：").append(fileName == null || fileName.isBlank() ? "（未命名）" : fileName).append('\n');
        builder.append("幻灯片总数：").append(slides.size()).append('\n');
        builder.append("默认定位：slide:1\n");
        for (PptxSlideContent.Slide slide : slides) {
            builder.append("[幻灯片 ").append(slide.number()).append("] 标题：")
                    .append(slide.title().isBlank() ? "（无标题）" : TextSlicing.singleLine(slide.title(), 60))
                    .append(" | 形状：").append(slide.shapeCount())
                    .append(" | 备注：").append(slide.hasNotes() ? "有" : "无")
                    .append(" | 表格：").append(slide.tableCount())
                    .append(" | 图表：").append(slide.chartCount())
                    .append(" | 图片：").append(slide.pictureCount())
                    .append('\n');
        }
        return builder.toString();
    }

    static String slideText(PptxSlideContent.Slide slide) {
        StringBuilder builder = new StringBuilder();
        builder.append("=== 幻灯片 ").append(slide.number());
        if (!slide.title().isBlank()) {
            builder.append(" · ").append(TextSlicing.singleLine(slide.title(), 80));
        }
        builder.append(" ===\n");
        for (PptxSlideContent.Shape shape : slide.shapes()) {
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

    private static void appendShape(StringBuilder builder, PptxSlideContent.Shape shape) {
        if (shape instanceof PptxSlideContent.TextShape text) {
            builder.append("[形状 ").append(text.index()).append(" | ").append(text.label()).append(']');
            if (!text.text().isEmpty()) {
                builder.append(' ').append(text.text());
            }
            builder.append('\n');
        } else if (shape instanceof PptxSlideContent.TableShape table) {
            appendTable(builder, table);
        } else if (shape instanceof PptxSlideContent.PictureShape picture) {
            appendPicture(builder, picture);
        } else if (shape instanceof PptxSlideContent.ChartShape chart) {
            appendChart(builder, chart);
        } else if (shape instanceof PptxSlideContent.GroupShape group) {
            appendGroup(builder, group);
        } else if (shape instanceof PptxSlideContent.ObjectShape object) {
            builder.append("[形状 ").append(object.index()).append(" | 嵌入 OLE] ")
                    .append(object.progId().isBlank() ? "（未知 ProgId）" : object.progId());
            if (!object.fullName().isBlank()) {
                builder.append("（").append(object.fullName()).append("）");
            }
            builder.append('\n');
        } else if (shape instanceof PptxSlideContent.DiagramShape diagram) {
            builder.append("[形状 ").append(diagram.index()).append(" | SmartArt 图示] 文本未提取\n");
        } else if (shape instanceof PptxSlideContent.OtherShape other) {
            builder.append("[形状 ").append(other.index()).append(" | 其他形状] ").append(other.typeLabel()).append('\n');
        }
    }

    private static void appendTable(StringBuilder builder, PptxSlideContent.TableShape table) {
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

    private static void appendPicture(StringBuilder builder, PptxSlideContent.PictureShape picture) {
        builder.append("[形状 ").append(picture.index()).append(" | 图片 ").append(picture.ordinal()).append("] ");
        builder.append(picture.fileName().isBlank() ? "image" + picture.ordinal() : picture.fileName());
        builder.append("（").append(picture.format());
        if (picture.pixelWidth() > 0 && picture.pixelHeight() > 0) {
            builder.append("，").append(picture.pixelWidth()).append(" × ").append(picture.pixelHeight()).append(" 像素");
        } else {
            builder.append("，像素尺寸未知");
        }
        builder.append("；显示 ").append(number(picture.displayWidth())).append(" × ")
                .append(number(picture.displayHeight())).append(" pt");
        if (picture.linked()) {
            builder.append("；外链");
        }
        builder.append("）\n");
    }

    private static void appendChart(StringBuilder builder, PptxSlideContent.ChartShape shape) {
        PptxChartExtractor.ChartData chart = shape.chart();
        builder.append("[形状 ").append(shape.index()).append(" | 图表 ").append(shape.ordinal()).append("] 标题：")
                .append(chart.title().isBlank() ? "（无）" : TextSlicing.singleLine(chart.title(), 120)).append('\n');
        int seriesNo = 0;
        for (PptxChartExtractor.Series series : chart.series()) {
            seriesNo++;
            builder.append("  系列 ").append(seriesNo);
            if (!series.name().isBlank()) {
                builder.append("「").append(TextSlicing.singleLine(series.name(), 80)).append("」");
            }
            builder.append("：");
            List<String> categories = series.categories();
            List<String> values = series.values();
            int points = Math.max(categories.size(), values.size());
            if (points == 0) {
                builder.append("（无可读数据点）");
            }
            for (int point = 0; point < points; point++) {
                if (point > 0) {
                    builder.append("；");
                }
                String category = point < categories.size() ? categories.get(point) : "";
                String value = point < values.size() ? values.get(point) : "";
                builder.append(category.isBlank() ? "类别 " + (point + 1) : TextSlicing.singleLine(category, 80))
                        .append(" = ").append(value.isBlank() ? "（缺失）" : value);
            }
            builder.append('\n');
        }
        for (String missing : chart.missing()) {
            builder.append("  ！").append(missing).append('\n');
        }
    }

    private static void appendGroup(StringBuilder builder, PptxSlideContent.GroupShape group) {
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

    static List<SearchUnit> searchUnits(PptxSlideContent.Slide slide) {
        List<SearchUnit> units = new ArrayList<>();
        String title = hitTitle(slide);
        int tableOrdinal = 0;
        for (PptxSlideContent.Shape shape : slide.shapes()) {
            if (shape instanceof PptxSlideContent.TextShape text) {
                if (!text.text().isBlank()) {
                    units.add(new SearchUnit("slide:" + slide.number() + "!shape:" + text.index(),
                            text.label(), title, text.text()));
                }
            } else if (shape instanceof PptxSlideContent.TableShape table) {
                tableOrdinal++;
                addTableUnits(units, slide.number(), tableOrdinal, table, title);
            } else if (shape instanceof PptxSlideContent.ChartShape chart) {
                addChartUnits(units, slide.number(), chart, title);
            } else if (shape instanceof PptxSlideContent.GroupShape group) {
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

    private static void addTableUnits(List<SearchUnit> units, int slideNumber, int tableOrdinal,
                                      PptxSlideContent.TableShape table, String title) {
        for (int row = 0; row < table.cells().size(); row++) {
            List<String> cells = table.cells().get(row);
            for (int column = 0; column < cells.size(); column++) {
                String text = cells.get(column);
                if (text.isBlank()) {
                    continue;
                }
                units.add(new SearchUnit("slide:" + slideNumber + "!table:" + tableOrdinal + "!"
                        + columnName(column) + (row + 1), "表格单元格", title, text));
            }
        }
    }

    private static void addChartUnits(List<SearchUnit> units, int slideNumber,
                                      PptxSlideContent.ChartShape shape, String title) {
        PptxChartExtractor.ChartData chart = shape.chart();
        int chartNo = shape.ordinal();
        if (!chart.title().isBlank()) {
            units.add(new SearchUnit("slide:" + slideNumber + "!chart:" + chartNo + "!title", "图表", title, chart.title()));
        }
        int seriesNo = 0;
        for (PptxChartExtractor.Series series : chart.series()) {
            seriesNo++;
            if (!series.name().isBlank()) {
                units.add(new SearchUnit("slide:" + slideNumber + "!chart:" + chartNo + "!series:" + seriesNo,
                        "图表", title, series.name()));
            }
            int points = Math.max(series.categories().size(), series.values().size());
            for (int point = 0; point < points; point++) {
                String category = point < series.categories().size() ? series.categories().get(point) : "";
                String value = point < series.values().size() ? series.values().get(point) : "";
                String text = (category + " " + value).trim();
                if (!text.isBlank()) {
                    units.add(new SearchUnit("slide:" + slideNumber + "!chart:" + chartNo
                            + "!series:" + seriesNo + "!point:" + (point + 1), "图表", title, text));
                }
            }
        }
    }

    private static String hitTitle(PptxSlideContent.Slide slide) {
        return slide.title().isBlank()
                ? "第 " + slide.number() + " 张幻灯片"
                : TextSlicing.singleLine(slide.title(), 80);
    }

    /** 0 起列下标转 Excel 风格列名：0→A，25→Z，26→AA。 */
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
