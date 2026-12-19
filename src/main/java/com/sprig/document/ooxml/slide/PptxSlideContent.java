package com.sprig.document.ooxml.slide;

import java.awt.geom.Rectangle2D;
import java.util.List;

/**
 * PPTX 只读内容模型。每张幻灯片的顶层形状按原始顺序保留，{@code index} 即页内 1 起形状序号；
 * 读取、检索、概览与变更前后的不变量核对共用同一份抽取结果，避免定位漂移。
 */
final class PptxSlideContent {

    record Anchor(double x, double y, double width, double height) {
        static Anchor of(Rectangle2D rectangle) {
            if (rectangle == null) {
                return null;
            }
            return new Anchor(round(rectangle.getX()), round(rectangle.getY()),
                    round(rectangle.getWidth()), round(rectangle.getHeight()));
        }

        private static double round(double value) {
            return Math.round(value * 100.0) / 100.0;
        }
    }

    record Slide(int number, String title, List<Shape> shapes, String notes, List<String> missing) {
        int shapeCount() {
            return shapes.size();
        }

        int tableCount() {
            return (int) shapes.stream().filter(TableShape.class::isInstance).count();
        }

        int chartCount() {
            return (int) shapes.stream().filter(ChartShape.class::isInstance).count();
        }

        int pictureCount() {
            return (int) shapes.stream().filter(PictureShape.class::isInstance).count();
        }

        boolean hasNotes() {
            return notes != null && !notes.isBlank();
        }
    }

    sealed interface Shape permits TextShape, TableShape, PictureShape, ChartShape, GroupShape,
            ObjectShape, DiagramShape, OtherShape {
        int index();

        Anchor anchor();
    }

    record TextShape(int index, String label, String text, Anchor anchor) implements Shape {
    }

    record TableShape(int index, int rows, int columns, List<List<String>> cells, Anchor anchor) implements Shape {
    }

    record PictureShape(int index, int ordinal, String fileName, String format, int pixelWidth, int pixelHeight,
                        double displayWidth, double displayHeight, boolean linked, Anchor anchor) implements Shape {
    }

    record ChartShape(int index, int ordinal, PptxChartExtractor.ChartData chart, Anchor anchor) implements Shape {
    }

    record GroupShape(int index, List<String> childTexts, Anchor anchor) implements Shape {
        String combinedText() {
            return String.join("\n", childTexts);
        }
    }

    record ObjectShape(int index, String progId, String fullName, Anchor anchor) implements Shape {
    }

    record DiagramShape(int index, Anchor anchor) implements Shape {
    }

    record OtherShape(int index, String typeLabel, Anchor anchor) implements Shape {
    }
}
