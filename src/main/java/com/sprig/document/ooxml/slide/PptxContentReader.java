package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.sl.usermodel.PictureData;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFChart;
import org.apache.poi.xslf.usermodel.XSLFGraphicFrame;
import org.apache.poi.xslf.usermodel.XSLFGroupShape;
import org.apache.poi.xslf.usermodel.XSLFNotes;
import org.apache.poi.xslf.usermodel.XSLFObjectShape;
import org.apache.poi.xslf.usermodel.XSLFPictureData;
import org.apache.poi.xslf.usermodel.XSLFPictureShape;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xslf.usermodel.XSLFTableRow;
import org.apache.poi.xslf.usermodel.XSLFTextShape;

import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

/**
 * 把 XSLF 演示文稿抽取为只读内容模型。形状序号等于 {@code slide.getShapes()} 的 1 起下标；
 * SmartArt、嵌入 OLE、外链图片与缺失的图表缓存不猜测内容，统一记录到 missing。
 */
final class PptxContentReader {

    private PptxContentReader() {
    }

    static List<PptxSlideContent.Slide> read(XMLSlideShow show) {
        try {
            List<PptxSlideContent.Slide> slides = new ArrayList<>();
            int number = 0;
            for (XSLFSlide slide : show.getSlides()) {
                number++;
                slides.add(readSlide(slide, number));
            }
            return slides;
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SprigException("解析 PPTX 幻灯片内容失败: " + message(ex), ex);
        }
    }

    private static PptxSlideContent.Slide readSlide(XSLFSlide slide, int number) {
        List<String> missing = new ArrayList<>();
        List<PptxSlideContent.Shape> shapes = new ArrayList<>();
        int pictureOrdinal = 0;
        int chartOrdinal = 0;
        int index = 0;
        for (XSLFShape shape : slide.getShapes()) {
            index++;
            if (shape instanceof XSLFPictureShape) {
                pictureOrdinal++;
            } else if (shape instanceof XSLFGraphicFrame frame && !(shape instanceof XSLFTable) && frame.hasChart()) {
                chartOrdinal++;
            }
            shapes.add(readShape(shape, index, number, pictureOrdinal, chartOrdinal, missing));
        }
        return new PptxSlideContent.Slide(number, titleOf(slide), List.copyOf(shapes), notesText(slide), List.copyOf(missing));
    }

    private static PptxSlideContent.Shape readShape(XSLFShape shape, int index, int slideNumber,
                                                    int pictureOrdinal, int chartOrdinal, List<String> missing) {
        PptxSlideContent.Anchor anchor = anchorOf(shape);
        if (shape instanceof XSLFObjectShape object) {
            missing.add("第 " + slideNumber + " 张幻灯片包含嵌入 OLE 对象（形状 " + index + "），未解析其内容");
            return new PptxSlideContent.ObjectShape(index, safe(object::getProgId), safe(object::getFullName), anchor);
        }
        if (shape instanceof XSLFTable table) {
            return readTable(table, index, anchor);
        }
        if (shape instanceof XSLFGraphicFrame frame) {
            return readFrame(frame, index, slideNumber, chartOrdinal, anchor, missing);
        }
        if (shape instanceof XSLFGroupShape group) {
            List<String> texts = new ArrayList<>();
            collectGroup(group.getShapes(), slideNumber, texts, missing);
            return new PptxSlideContent.GroupShape(index, List.copyOf(texts), anchor);
        }
        if (shape instanceof XSLFPictureShape picture) {
            return readPicture(picture, index, slideNumber, pictureOrdinal, anchor, missing);
        }
        if (shape instanceof XSLFTextShape text) {
            return new PptxSlideContent.TextShape(index, textLabel(text.getPlaceholder()),
                    normalize(text.getText()), anchor);
        }
        return new PptxSlideContent.OtherShape(index, typeLabel(shape), anchor);
    }

    private static PptxSlideContent.Shape readFrame(XSLFGraphicFrame frame, int index, int slideNumber,
                                                    int chartOrdinal, PptxSlideContent.Anchor anchor,
                                                    List<String> missing) {
        if (frame.hasDiagram()) {
            missing.add("第 " + slideNumber + " 张幻灯片包含 SmartArt/图示（形状 " + index + "），文本未提取");
            return new PptxSlideContent.DiagramShape(index, anchor);
        }
        if (!frame.hasChart()) {
            return new PptxSlideContent.OtherShape(index, "图形框", anchor);
        }
        try {
            XSLFChart chart = frame.getChart();
            if (chart == null) {
                missing.add("第 " + slideNumber + " 张幻灯片图表（形状 " + index + "）无法读取");
                return new PptxSlideContent.ChartShape(index, chartOrdinal,
                        new PptxChartExtractor.ChartData("", List.of(),
                                List.of("图表 " + chartOrdinal + " 无法读取")), anchor);
            }
            PptxChartExtractor.ChartData data = PptxChartExtractor.extract(chart, chartOrdinal);
            missing.addAll(data.missing());
            return new PptxSlideContent.ChartShape(index, chartOrdinal, data, anchor);
        } catch (RuntimeException ex) {
            missing.add("第 " + slideNumber + " 张幻灯片图表（形状 " + index + "）读取失败: " + message(ex));
            return new PptxSlideContent.ChartShape(index, chartOrdinal,
                    new PptxChartExtractor.ChartData("", List.of(),
                            List.of("图表 " + chartOrdinal + " 读取失败: " + message(ex))), anchor);
        }
    }

    private static PptxSlideContent.TableShape readTable(XSLFTable table, int index, PptxSlideContent.Anchor anchor) {
        int rows = table.getNumberOfRows();
        int columns = table.getNumberOfColumns();
        List<List<String>> cells = new ArrayList<>();
        for (XSLFTableRow row : table.getRows()) {
            List<String> values = new ArrayList<>();
            for (XSLFTableCell cell : row.getCells()) {
                values.add(cell == null ? "" : normalize(cell.getText()));
            }
            cells.add(List.copyOf(values));
        }
        return new PptxSlideContent.TableShape(index, rows, columns, List.copyOf(cells), anchor);
    }

    private static PptxSlideContent.PictureShape readPicture(XSLFPictureShape picture, int index, int slideNumber,
                                                             int ordinal, PptxSlideContent.Anchor anchor,
                                                             List<String> missing) {
        double displayWidth = anchor == null ? 0 : anchor.width();
        double displayHeight = anchor == null ? 0 : anchor.height();
        boolean linked = false;
        try {
            linked = picture.isExternalLinkedPicture();
        } catch (RuntimeException ignored) {
            // 外链标记读取失败时按普通内嵌图片处理，后续仍以图片数据是否存在为准。
        }
        try {
            XSLFPictureData data = picture.getPictureData();
            if (data == null) {
                missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 没有可读的内嵌数据（可能为外链图片）");
                return new PptxSlideContent.PictureShape(index, ordinal, "", "未知", -1, -1,
                        displayWidth, displayHeight, true, anchor);
            }
            String fileName = data.getFileName();
            if (fileName == null || fileName.isBlank()) {
                fileName = "image" + ordinal;
            }
            PictureData.PictureType type = data.getType();
            String format = type == null ? "未知" : type.name();
            int pixelWidth = -1;
            int pixelHeight = -1;
            try {
                Dimension dimension = data.getImageDimensionInPixels();
                if (dimension != null) {
                    pixelWidth = dimension.width;
                    pixelHeight = dimension.height;
                }
            } catch (RuntimeException ignored) {
                // 尺寸无法读取时保留未知，并在 missing 说明。
            }
            if (pixelWidth <= 0 || pixelHeight <= 0) {
                missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 的像素尺寸未知");
            }
            if (linked) {
                missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 为外链图片，仅读取到本地预览数据");
            }
            return new PptxSlideContent.PictureShape(index, ordinal, fileName, format, pixelWidth, pixelHeight,
                    displayWidth, displayHeight, linked, anchor);
        } catch (RuntimeException ex) {
            missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 读取失败: " + message(ex));
            return new PptxSlideContent.PictureShape(index, ordinal, "", "未知", -1, -1,
                    displayWidth, displayHeight, linked, anchor);
        }
    }

    private static void collectGroup(List<XSLFShape> children, int slideNumber, List<String> texts,
                                     List<String> missing) {
        for (XSLFShape child : children) {
            if (child instanceof XSLFTextShape text) {
                String value = normalize(text.getText());
                if (!value.isBlank()) {
                    texts.add(value);
                }
            } else if (child instanceof XSLFTable table) {
                List<String> rowTexts = new ArrayList<>();
                for (XSLFTableRow row : table.getRows()) {
                    List<String> cells = new ArrayList<>();
                    for (XSLFTableCell cell : row.getCells()) {
                        if (cell != null) {
                            cells.add(normalize(cell.getText()).replace('\n', ' '));
                        }
                    }
                    if (!cells.isEmpty()) {
                        rowTexts.add(String.join(" | ", cells));
                    }
                }
                if (!rowTexts.isEmpty()) {
                    texts.add(String.join("\n", rowTexts));
                }
            } else if (child instanceof XSLFGroupShape group) {
                collectGroup(group.getShapes(), slideNumber, texts, missing);
            } else if (child instanceof XSLFGraphicFrame frame && frame.hasChart()) {
                missing.add("第 " + slideNumber + " 张幻灯片组合内图表数据未展开");
            } else if (child instanceof XSLFGraphicFrame frame && frame.hasDiagram()) {
                missing.add("第 " + slideNumber + " 张幻灯片组合内 SmartArt/图示文本未提取");
            } else if (child instanceof XSLFObjectShape) {
                missing.add("第 " + slideNumber + " 张幻灯片组合内嵌入 OLE 对象未解析");
            }
        }
    }

    private static PptxSlideContent.Anchor anchorOf(XSLFShape shape) {
        try {
            if (shape instanceof XSLFTextShape text) {
                return PptxSlideContent.Anchor.of(text.getAnchor());
            }
            if (shape instanceof XSLFTable table) {
                return PptxSlideContent.Anchor.of(table.getAnchor());
            }
            if (shape instanceof XSLFGroupShape group) {
                return PptxSlideContent.Anchor.of(group.getAnchor());
            }
            if (shape instanceof XSLFPictureShape picture) {
                return PptxSlideContent.Anchor.of(picture.getAnchor());
            }
            if (shape instanceof XSLFGraphicFrame frame) {
                return PptxSlideContent.Anchor.of(frame.getAnchor());
            }
        } catch (RuntimeException ignored) {
            // 部分图形没有可读锚点，按缺失处理；不阻断其余内容抽取。
        }
        return null;
    }

    static String titleOf(XSLFSlide slide) {
        for (XSLFShape shape : slide.getShapes()) {
            if (shape instanceof XSLFTextShape text && isTitle(text.getPlaceholder())) {
                String value = normalize(text.getText()).trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        try {
            String fallback = slide.getTitle();
            return fallback == null ? "" : normalize(fallback).trim();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    static String notesText(XSLFSlide slide) {
        XSLFNotes notes;
        try {
            notes = slide.getNotes();
        } catch (RuntimeException ex) {
            return "";
        }
        XSLFTextShape body = notesBody(notes);
        return body == null ? "" : normalize(body.getText());
    }

    /** 备注正文占位符；兼容占位符标记缺失时取非页眉/页脚/日期/页码/幻灯片图片的第一个文本形状。 */
    static XSLFTextShape notesBody(XSLFNotes notes) {
        if (notes == null) {
            return null;
        }
        XSLFTextShape fallback = null;
        for (XSLFShape shape : notes.getShapes()) {
            if (!(shape instanceof XSLFTextShape text)) {
                continue;
            }
            Placeholder placeholder = text.getPlaceholder();
            if (placeholder == Placeholder.BODY) {
                return text;
            }
            if (fallback == null && placeholder != Placeholder.HEADER && placeholder != Placeholder.FOOTER
                    && placeholder != Placeholder.DATETIME && placeholder != Placeholder.SLIDE_NUMBER
                    && placeholder != Placeholder.SLIDE_IMAGE) {
                fallback = text;
            }
        }
        return fallback;
    }

    static boolean isTitle(Placeholder placeholder) {
        return placeholder == Placeholder.TITLE || placeholder == Placeholder.CENTERED_TITLE
                || placeholder == Placeholder.VERTICAL_TEXT_TITLE;
    }

    /** 「第一个非标题文本占位符」：标题、日期、页眉页脚与页码占位符不属于正文目标。 */
    static boolean isBodyPlaceholder(Placeholder placeholder) {
        return placeholder == Placeholder.BODY || placeholder == Placeholder.CONTENT
                || placeholder == Placeholder.SUBTITLE || placeholder == Placeholder.VERTICAL_TEXT_BODY
                || placeholder == Placeholder.VERTICAL_OBJECT;
    }

    static String textLabel(Placeholder placeholder) {
        if (placeholder == null || placeholder == Placeholder.NONE) {
            return "文本";
        }
        if (isTitle(placeholder)) {
            return "标题";
        }
        if (placeholder == Placeholder.SUBTITLE) {
            return "副标题";
        }
        if (placeholder == Placeholder.BODY || placeholder == Placeholder.CONTENT
                || placeholder == Placeholder.VERTICAL_TEXT_BODY || placeholder == Placeholder.VERTICAL_OBJECT) {
            return "正文";
        }
        return switch (placeholder) {
            case DATETIME -> "日期";
            case FOOTER -> "页脚";
            case HEADER -> "页眉";
            case SLIDE_NUMBER -> "页码";
            default -> "占位符";
        };
    }

    private static String typeLabel(XSLFShape shape) {
        try {
            if (!(shape instanceof org.apache.poi.xslf.usermodel.XSLFSimpleShape simple) || simple.getShapeType() == null) {
                return "其他形状";
            }
            return switch (simple.getShapeType()) {
                case LINE, STRAIGHT_CONNECTOR_1 -> "连接线";
                case ELLIPSE -> "椭圆";
                case RECT -> "矩形";
                default -> "其他形状";
            };
        } catch (RuntimeException ex) {
            return "其他形状";
        }
    }

    static String normalize(String text) {
        return text == null ? "" : text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String safe(java.util.function.Supplier<String> getter) {
        try {
            String value = getter.get();
            return value == null ? "" : value;
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static String message(RuntimeException ex) {
        String text = ex.getMessage();
        return text == null || text.isBlank() ? ex.getClass().getSimpleName() : text;
    }
}
