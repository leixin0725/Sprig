package com.sprig.document.legacy.slide;

import java.util.List;

/**
 * 旧版 PPT 只读内容模型；顶层形状按原始顺序保留，{@code index} 即页内 1 起形状序号。
 * 旧版图表、嵌入 OLE、SmartArt 等结构不解析，遇到时在 missing 明确说明。
 */
final class LegacySlideContent {

    record Slide(int number, String title, List<Shape> shapes, String notes, List<String> missing) {
        int shapeCount() {
            return shapes.size();
        }

        int tableCount() {
            return (int) shapes.stream().filter(TableShape.class::isInstance).count();
        }

        int pictureCount() {
            return (int) shapes.stream().filter(PictureShape.class::isInstance).count();
        }

        boolean hasNotes() {
            return notes != null && !notes.isBlank();
        }
    }

    sealed interface Shape permits TextShape, TableShape, PictureShape, GroupShape, ObjectShape, OtherShape {
        int index();
    }

    record TextShape(int index, String label, String text) implements Shape {
    }

    record TableShape(int index, int rows, int columns, List<List<String>> cells) implements Shape {
    }

    record PictureShape(int index, int ordinal, String format, String contentType, int pixelWidth, int pixelHeight,
                        double displayWidth, double displayHeight) implements Shape {
    }

    record GroupShape(int index, List<String> childTexts) implements Shape {
        String combinedText() {
            return String.join("\n", childTexts);
        }
    }

    record ObjectShape(int index, String progId, String fullName) implements Shape {
    }

    record OtherShape(int index, String typeLabel) implements Shape {
    }
}
