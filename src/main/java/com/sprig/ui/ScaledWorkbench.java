package com.sprig.ui;

import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;

/** 由根字号驱动原生布局，避免整棵场景树缩放后再次采样文字。 */
final class ScaledWorkbench extends StackPane {
    private static final double BASE_FONT_SIZE = 14.3;
    private final ThemeManager themes;
    private double fontPx = BASE_FONT_SIZE;

    ScaledWorkbench(Region content, ThemeManager themes) {
        super(content);
        this.themes = themes;
    }

    void setZoom(int percent) {
        double factor = percent / 100.0;
        fontPx = BASE_FONT_SIZE * factor;
        themes.readingZoom.set(factor);
        themes.applyNodeStyle(this);
    }

    String fontDeclaration() {
        return "-fx-font-size: " + fontPx + "px;";
    }
}
