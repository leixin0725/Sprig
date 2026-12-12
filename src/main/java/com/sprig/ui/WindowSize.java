package com.sprig.ui;

import javafx.geometry.Rectangle2D;

/** 只记录用户选择的普通窗口逻辑尺寸，跨屏适配和系统贴靠不覆盖它。 */
final class WindowSize {
    private double width;
    private double height;

    WindowSize(double width, double height) {
        remember(width, height);
    }

    void remember(double width, double height) {
        this.width = width;
        this.height = height;
    }

    double width() { return width; }
    double height() { return height; }

    Rectangle2D fit(Rectangle2D work, double x, double y, double scale) {
        double w = Math.min(work.getWidth(), Math.round(width * scale));
        double h = Math.min(work.getHeight(), Math.round(height * scale));
        return new Rectangle2D(Math.clamp(x, work.getMinX(), work.getMaxX() - w),
                Math.clamp(y, work.getMinY(), work.getMaxY() - h), w, h);
    }
}
