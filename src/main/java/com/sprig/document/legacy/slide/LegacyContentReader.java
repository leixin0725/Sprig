package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;
import org.apache.poi.hslf.usermodel.HSLFGroupShape;
import org.apache.poi.hslf.usermodel.HSLFNotes;
import org.apache.poi.hslf.usermodel.HSLFObjectShape;
import org.apache.poi.hslf.usermodel.HSLFPictureData;
import org.apache.poi.hslf.usermodel.HSLFPictureShape;
import org.apache.poi.hslf.usermodel.HSLFShape;
import org.apache.poi.hslf.usermodel.HSLFSlide;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hslf.usermodel.HSLFTable;
import org.apache.poi.hslf.usermodel.HSLFTableCell;
import org.apache.poi.hslf.usermodel.HSLFTextParagraph;
import org.apache.poi.hslf.usermodel.HSLFTextShape;
import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.sl.usermodel.TextShape;

import java.awt.Dimension;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * 把 HSLF 旧版演示文稿抽取为只读内容模型。HSLF 每段文本常含尾随换行且可能带空占位段，
 * 统一规范换行并去掉首尾空白，供读取、检索与渲染说明共用；不解析旧版图表与嵌入 OLE 内部内容。
 */
final class LegacyContentReader {

    private LegacyContentReader() {
    }

    static List<LegacySlideContent.Slide> read(HSLFSlideShow show) {
        try {
            List<LegacySlideContent.Slide> slides = new ArrayList<>();
            int number = 0;
            for (HSLFSlide slide : show.getSlides()) {
                number++;
                slides.add(readSlide(slide, number));
            }
            return slides;
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SprigException("解析旧版 PPT 内容失败: " + LegacyPptFile.friendly(ex), ex);
        }
    }

    private static LegacySlideContent.Slide readSlide(HSLFSlide slide, int number) {
        List<String> missing = new ArrayList<>();
        List<LegacySlideContent.Shape> shapes = new ArrayList<>();
        String declaredTitle = declaredTitle(slide);
        // HSLFSlide.getShapes() 每次调用都会重新包装形状对象；只取一次列表，标题判定才能用同一对象引用。
        List<HSLFShape> rawShapes = slide.getShapes();
        HSLFTextShape titleShape = findTitleShape(rawShapes, declaredTitle);
        int pictureOrdinal = 0;
        int index = 0;
        for (HSLFShape shape : rawShapes) {
            index++;
            if (shape instanceof HSLFObjectShape object) {
                missing.add("第 " + number + " 张幻灯片包含嵌入对象/OLE（形状 " + index + "，旧版图表或嵌入对象），内容未解析");
                shapes.add(new LegacySlideContent.ObjectShape(index, safe(object::getProgId), safe(object::getFullName)));
            } else if (shape instanceof HSLFTable table) {
                shapes.add(readTable(table, index));
            } else if (shape instanceof HSLFGroupShape group) {
                List<String> texts = new ArrayList<>();
                collectGroup(group.getShapes(), number, texts, missing);
                shapes.add(new LegacySlideContent.GroupShape(index, List.copyOf(texts)));
            } else if (shape instanceof HSLFPictureShape picture) {
                pictureOrdinal++;
                shapes.add(readPicture(picture, index, number, pictureOrdinal, missing));
            } else if (shape instanceof HSLFTextShape text) {
                String value = text(text.getText());
                String label = shape == titleShape ? "标题" : placeholderLabel(text);
                shapes.add(new LegacySlideContent.TextShape(index, label, value));
            } else {
                shapes.add(new LegacySlideContent.OtherShape(index, "其他形状"));
            }
        }
        String title = titleShape != null ? text(titleShape.getText()) : declaredTitle;
        return new LegacySlideContent.Slide(number, title, List.copyOf(shapes), notesText(slide), List.copyOf(missing));
    }

    private static LegacySlideContent.TableShape readTable(HSLFTable table, int index) {
        int rows = table.getNumberOfRows();
        int columns = table.getNumberOfColumns();
        List<List<String>> cells = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            List<String> values = new ArrayList<>();
            for (int column = 0; column < columns; column++) {
                HSLFTableCell cell;
                try {
                    cell = table.getCell(row, column);
                } catch (RuntimeException ex) {
                    cell = null;
                }
                values.add(cell == null ? "" : text(cell.getText()));
            }
            cells.add(List.copyOf(values));
        }
        return new LegacySlideContent.TableShape(index, rows, columns, List.copyOf(cells));
    }

    private static LegacySlideContent.PictureShape readPicture(HSLFPictureShape picture, int index, int slideNumber,
                                                               int ordinal, List<String> missing) {
        double displayWidth = 0;
        double displayHeight = 0;
        try {
            Rectangle2D anchor = picture.getAnchor();
            if (anchor != null) {
                displayWidth = anchor.getWidth();
                displayHeight = anchor.getHeight();
            }
        } catch (RuntimeException ignored) {
            // 锚点读取失败时仍保留图片格式与像素元数据。
        }
        try {
            HSLFPictureData data = picture.getPictureData();
            if (data == null) {
                missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 没有可读的图片数据");
                return new LegacySlideContent.PictureShape(index, ordinal, "未知", "", -1, -1, displayWidth, displayHeight);
            }
            String format = data.getType() == null ? "未知" : data.getType().name();
            String contentType = safe(data::getContentType);
            int pixelWidth = -1;
            int pixelHeight = -1;
            try {
                Dimension dimension = data.getImageDimensionInPixels();
                if (dimension != null) {
                    pixelWidth = dimension.width;
                    pixelHeight = dimension.height;
                }
            } catch (RuntimeException ignored) {
                // 尺寸不可读时保持未知并计入 missing。
            }
            if (pixelWidth <= 0 || pixelHeight <= 0) {
                missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 的像素尺寸未知");
            }
            return new LegacySlideContent.PictureShape(index, ordinal, format, contentType,
                    pixelWidth, pixelHeight, displayWidth, displayHeight);
        } catch (RuntimeException ex) {
            missing.add("第 " + slideNumber + " 张幻灯片图片 " + ordinal + " 读取失败: " + LegacyPptFile.friendly(ex));
            return new LegacySlideContent.PictureShape(index, ordinal, "未知", "", -1, -1, displayWidth, displayHeight);
        }
    }

    private static void collectGroup(List<HSLFShape> children, int slideNumber, List<String> texts,
                                     List<String> missing) {
        for (HSLFShape child : children) {
            if (child instanceof HSLFObjectShape) {
                missing.add("第 " + slideNumber + " 张幻灯片组合内嵌入对象/OLE 未解析");
            } else if (child instanceof HSLFTable table) {
                List<String> rowTexts = new ArrayList<>();
                for (int row = 0; row < table.getNumberOfRows(); row++) {
                    List<String> cells = new ArrayList<>();
                    for (int column = 0; column < table.getNumberOfColumns(); column++) {
                        try {
                            HSLFTableCell cell = table.getCell(row, column);
                            if (cell != null) {
                                cells.add(text(cell.getText()).replace('\n', ' '));
                            }
                        } catch (RuntimeException ignored) {
                            cells.add("");
                        }
                    }
                    if (!cells.isEmpty()) {
                        rowTexts.add(String.join(" | ", cells));
                    }
                }
                if (!rowTexts.isEmpty()) {
                    texts.add(String.join("\n", rowTexts));
                }
            } else if (child instanceof HSLFGroupShape group) {
                collectGroup(group.getShapes(), slideNumber, texts, missing);
            } else if (child instanceof HSLFTextShape text) {
                String value = text(text.getText());
                if (!value.isBlank()) {
                    texts.add(value);
                }
            }
        }
    }

    private static String declaredTitle(HSLFSlide slide) {
        try {
            String title = slide.getTitle();
            return title == null ? "" : text(title);
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static HSLFTextShape findTitleShape(List<HSLFShape> shapes, String declaredTitle) {
        for (HSLFShape shape : shapes) {
            if (shape instanceof HSLFTextShape text && hasTitleRun(text)) {
                return text;
            }
        }
        if (!declaredTitle.isBlank()) {
            for (HSLFShape shape : shapes) {
                if (shape instanceof HSLFTextShape text && declaredTitle.equals(text(text.getText()))) {
                    return text;
                }
            }
        }
        return null;
    }

    private static boolean hasTitleRun(HSLFTextShape shape) {
        try {
            for (HSLFTextParagraph paragraph : shape.getTextParagraphs()) {
                if (TextShape.TextPlaceholder.isTitle(paragraph.getRunType())) {
                    return true;
                }
            }
        } catch (RuntimeException ignored) {
            // 无法判断段落占位类型时退回按标题文本匹配。
        }
        return false;
    }

    private static String placeholderLabel(HSLFTextShape shape) {
        Placeholder placeholder = placeholderOf(shape);
        if (placeholder == Placeholder.CONTENT || placeholder == Placeholder.BODY) {
            return "正文";
        }
        return "文本";
    }

    private static String notesText(HSLFSlide slide) {
        HSLFNotes notes;
        try {
            notes = slide.getNotes();
        } catch (RuntimeException ex) {
            return "";
        }
        if (notes == null) {
            return "";
        }
        HSLFTextShape fallback = null;
        for (HSLFShape shape : notes.getShapes()) {
            if (!(shape instanceof HSLFTextShape text)) {
                continue;
            }
            Placeholder placeholder = placeholderOf(text);
            String value = text(text.getText());
            if (placeholder == Placeholder.BODY) {
                return value;
            }
            if (fallback == null && placeholder != Placeholder.HEADER && placeholder != Placeholder.FOOTER
                    && placeholder != Placeholder.DATETIME && placeholder != Placeholder.SLIDE_NUMBER
                    && placeholder != Placeholder.SLIDE_IMAGE) {
                fallback = text;
            }
        }
        return fallback == null ? "" : text(fallback.getText());
    }

    private static Placeholder placeholderOf(HSLFShape shape) {
        try {
            return shape instanceof org.apache.poi.hslf.usermodel.HSLFSimpleShape simple ? simple.getPlaceholder() : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 规范化换行并去首尾空白：HSLF 段落 run 常带尾随 \n，空占位段也会产生前导换行。 */
    static String text(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    private static String safe(java.util.function.Supplier<String> getter) {
        try {
            String value = getter.get();
            return value == null ? "" : value;
        } catch (RuntimeException ex) {
            return "";
        }
    }
}
