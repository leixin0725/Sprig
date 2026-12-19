package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import org.apache.poi.xslf.usermodel.XMLSlideShow;

import java.util.ArrayList;
import java.util.List;

/**
 * 幻灯片结构指纹：逐页记录顶层形状的类型、锚点（位置/大小）与文本/表格/图片/图表摘要。
 * 修改后重开比对：目标文本必须为新值，其余形状文本、全部形状几何、幻灯片数、其余备注必须与修改前一致。
 */
final class PptxFingerprint {

    private static final double ANCHOR_TOLERANCE = 0.05;

    record ShapeSnap(int index, String kind, PptxSlideContent.Anchor anchor, String text) {
    }

    record SlideSnap(int number, List<ShapeSnap> shapes, String notes) {
    }

    record Checked(int slides, int shapes) {
    }

    private PptxFingerprint() {
    }

    static List<SlideSnap> of(XMLSlideShow show) {
        List<SlideSnap> snapshots = new ArrayList<>();
        for (PptxSlideContent.Slide slide : PptxContentReader.read(show)) {
            List<ShapeSnap> shapes = new ArrayList<>();
            for (PptxSlideContent.Shape shape : slide.shapes()) {
                shapes.add(snapshot(shape));
            }
            snapshots.add(new SlideSnap(slide.number(), List.copyOf(shapes), slide.notes()));
        }
        return snapshots;
    }

    private static ShapeSnap snapshot(PptxSlideContent.Shape shape) {
        String kind;
        String text;
        if (shape instanceof PptxSlideContent.TextShape value) {
            kind = "text";
            text = value.text();
        } else if (shape instanceof PptxSlideContent.TableShape value) {
            kind = "table";
            text = tableText(value);
        } else if (shape instanceof PptxSlideContent.PictureShape value) {
            kind = "picture";
            text = value.fileName() + "|" + value.format() + "|" + value.pixelWidth() + "x" + value.pixelHeight()
                    + "|" + value.linked() + "|" + PptxSlideFormatter.number(value.displayWidth())
                    + "x" + PptxSlideFormatter.number(value.displayHeight());
        } else if (shape instanceof PptxSlideContent.ChartShape value) {
            kind = "chart";
            text = chartText(value);
        } else if (shape instanceof PptxSlideContent.GroupShape value) {
            kind = "group";
            text = String.join("\u001e", value.childTexts());
        } else if (shape instanceof PptxSlideContent.ObjectShape value) {
            kind = "object";
            text = value.progId() + "|" + value.fullName();
        } else if (shape instanceof PptxSlideContent.DiagramShape) {
            kind = "diagram";
            text = "";
        } else if (shape instanceof PptxSlideContent.OtherShape value) {
            kind = "other:" + value.typeLabel();
            text = "";
        } else {
            kind = "unknown";
            text = "";
        }
        return new ShapeSnap(shape.index(), kind, shape.anchor(), text);
    }

    private static String tableText(PptxSlideContent.TableShape table) {
        StringBuilder builder = new StringBuilder();
        for (List<String> row : table.cells()) {
            for (String cell : row) {
                builder.append(cell).append('\u001f');
            }
            builder.append('\u001e');
        }
        return builder.toString();
    }

    private static String chartText(PptxSlideContent.ChartShape shape) {
        PptxChartExtractor.ChartData chart = shape.chart();
        StringBuilder builder = new StringBuilder(chart.title()).append('\u001e');
        for (PptxChartExtractor.Series series : chart.series()) {
            builder.append(series.name()).append('\u001f')
                    .append(String.join("\u001f", series.categories())).append('\u001f')
                    .append(String.join("\u001f", series.values())).append('\u001e');
        }
        builder.append('\u001d').append(String.join("\u001e", chart.missing()));
        return builder.toString();
    }

    static Checked verify(List<SlideSnap> before, List<SlideSnap> after, int targetSlide,
                          int targetShapeIndex, boolean notesTarget, String expectedNewText) {
        if (before.size() != after.size()) {
            throw new SprigException("写入后核对失败：幻灯片数由 " + before.size() + " 变为 " + after.size() + "，已中止");
        }
        int checkedShapes = 0;
        for (int i = 0; i < before.size(); i++) {
            SlideSnap oldSlide = before.get(i);
            SlideSnap newSlide = after.get(i);
            int slideNo = oldSlide.number();
            if (oldSlide.shapes().size() != newSlide.shapes().size()) {
                throw new SprigException("写入后核对失败：第 " + slideNo + " 张幻灯片形状数由 "
                        + oldSlide.shapes().size() + " 变为 " + newSlide.shapes().size() + "，已中止");
            }
            for (int j = 0; j < oldSlide.shapes().size(); j++) {
                ShapeSnap oldShape = oldSlide.shapes().get(j);
                ShapeSnap newShape = newSlide.shapes().get(j);
                if (oldShape.index() != newShape.index()) {
                    throw new SprigException("写入后核对失败：第 " + slideNo + " 张形状序号发生变化，已中止");
                }
                if (!oldShape.kind().equals(newShape.kind())) {
                    throw new SprigException("写入后核对失败：第 " + slideNo + " 张形状 " + oldShape.index()
                            + " 的类型由 " + oldShape.kind() + " 变为 " + newShape.kind() + "，已中止");
                }
                if (!sameAnchor(oldShape.anchor(), newShape.anchor())) {
                    throw new SprigException("写入后核对失败：第 " + slideNo + " 张形状 " + oldShape.index()
                            + " 的位置/大小发生变化（" + anchorText(oldShape.anchor()) + " → "
                            + anchorText(newShape.anchor()) + "），已中止");
                }
                boolean targetShape = !notesTarget && slideNo == targetSlide && oldShape.index() == targetShapeIndex;
                if (targetShape) {
                    if (!expectedNewText.equals(newShape.text())) {
                        throw new SprigException("写入后核对失败：第 " + slideNo + " 张形状 " + oldShape.index()
                                + " 目标文本不是期望的新值（实际为「" + abbreviate(newShape.text())
                                + "」），已中止");
                    }
                } else if (!oldShape.text().equals(newShape.text())) {
                    throw new SprigException("写入后核对失败：第 " + slideNo + " 张形状 " + oldShape.index()
                            + "（非目标形状）的文本发生变化，已中止");
                }
                checkedShapes++;
            }
            boolean targetNotes = notesTarget && slideNo == targetSlide;
            if (targetNotes) {
                if (!expectedNewText.equals(newSlide.notes())) {
                    throw new SprigException("写入后核对失败：第 " + slideNo + " 张备注不是期望的新值（实际为「"
                            + abbreviate(newSlide.notes()) + "」），已中止");
                }
            } else if (!oldSlide.notes().equals(newSlide.notes())) {
                throw new SprigException("写入后核对失败：第 " + slideNo + " 张备注（非目标）发生变化，已中止");
            }
        }
        return new Checked(before.size(), checkedShapes);
    }

    private static boolean sameAnchor(PptxSlideContent.Anchor left, PptxSlideContent.Anchor right) {
        if (left == null || right == null) {
            return left == right;
        }
        return Math.abs(left.x() - right.x()) <= ANCHOR_TOLERANCE
                && Math.abs(left.y() - right.y()) <= ANCHOR_TOLERANCE
                && Math.abs(left.width() - right.width()) <= ANCHOR_TOLERANCE
                && Math.abs(left.height() - right.height()) <= ANCHOR_TOLERANCE;
    }

    private static String anchorText(PptxSlideContent.Anchor anchor) {
        if (anchor == null) {
            return "无锚点";
        }
        return PptxSlideFormatter.number(anchor.x()) + "," + PptxSlideFormatter.number(anchor.y())
                + "," + PptxSlideFormatter.number(anchor.width()) + "," + PptxSlideFormatter.number(anchor.height());
    }

    private static String abbreviate(String text) {
        String single = text == null ? "" : text.replace('\n', ' ');
        return single.length() <= 60 ? single : single.substring(0, 57) + "...";
    }
}
