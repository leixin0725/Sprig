package com.sprig.ui;

import javafx.scene.layout.Pane;
import javafx.scene.shape.ArcTo;
import javafx.scene.shape.ClosePath;
import javafx.scene.shape.LineTo;
import javafx.scene.shape.MoveTo;
import javafx.scene.shape.Path;
import javafx.scene.shape.PathElement;

import java.util.List;

/**
 * Chrome 风格激活标签页的单条连续矢量轮廓（顶部凸圆角 + 底部外扩凹圆角）。
 * 使用单一 Path 而非拼接左右角块，避免在 125%/150% DPI 或非默认缩放下出现亚像素接缝。
 */
final class ChromeTabShape extends Pane {
    private static final double DEFAULT_RADIUS_EM = 0.56;
    private static final double DEFAULT_TOP_INSET_EM = 0.28;
    private static final double BASE_FONT_PX = 14.3;

    private final Path fillPath = new Path();
    private final Path focusPath = new Path();
    private double radiusPx = BASE_FONT_PX * DEFAULT_RADIUS_EM;
    private double topInsetPx = BASE_FONT_PX * DEFAULT_TOP_INSET_EM;

    ChromeTabShape() {
        setMouseTransparent(true);
        setPickOnBounds(false);
        setMinSize(0, 0);
        fillPath.getStyleClass().add("chrome-tab-bg");
        fillPath.setMouseTransparent(true);
        focusPath.getStyleClass().add("chrome-tab-focus");
        focusPath.setMouseTransparent(true);
        getChildren().addAll(fillPath, focusPath);
    }

    void updateMetrics(double fontSize) {
        double unit = fontSize > 0 ? fontSize : BASE_FONT_PX;
        double nextRadius = unit * DEFAULT_RADIUS_EM;
        double nextTop = unit * DEFAULT_TOP_INSET_EM;
        if (Math.abs(nextRadius - radiusPx) < 0.01 && Math.abs(nextTop - topInsetPx) < 0.01) return;
        radiusPx = nextRadius;
        topInsetPx = nextTop;
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        double w = getWidth();
        double h = getHeight();
        fillPath.getElements().setAll(buildFillPath(w, h, topInsetPx, radiusPx));
        focusPath.getElements().setAll(buildFocusPath(w, h, topInsetPx, radiusPx));
    }

    /** 构建闭合的“上凸下凹”外扩圆角标签轮廓，尺寸不足时自动夹紧半径以防路径反转。 */
    static List<PathElement> buildFillPath(double width, double height, double topInset, double radius) {
        if (width <= 0 || height <= 0) return List.of();
        double top = Math.clamp(topInset, 0, Math.max(0, height - 2));
        double r = effectiveRadius(width, height, top, radius);
        if (r <= 0.01) {
            return List.of(
                    new MoveTo(0, height),
                    new LineTo(0, top),
                    new LineTo(width, top),
                    new LineTo(width, height),
                    new ClosePath());
        }
        return List.of(
                new MoveTo(0, height),
                arc(r, r, height - r, false),
                new LineTo(r, top + r),
                arc(2 * r, r, top, true),
                new LineTo(width - 2 * r, top),
                arc(width - r, r, top + r, true),
                new LineTo(width - r, height - r),
                arc(width, r, height, false),
                new ClosePath());
    }

    /** 仅沿标签主体顶部与两侧绘制焦点描边，匹配圆角轮廓而不出现方形外框。 */
    static List<PathElement> buildFocusPath(double width, double height, double topInset, double radius) {
        if (width <= 2 || height <= 2) return List.of();
        double top = Math.clamp(topInset, 0, Math.max(0, height - 2));
        double r = effectiveRadius(width, height, top, radius);
        double inset = 0.75;
        double innerR = Math.max(0, r - inset);
        if (r <= 0.01) {
            return List.of(
                    new MoveTo(inset, height - inset),
                    new LineTo(inset, top + inset),
                    new LineTo(width - inset, top + inset),
                    new LineTo(width - inset, height - inset));
        }
        return List.of(
                new MoveTo(r + inset, height - inset),
                new LineTo(r + inset, top + r),
                arc(2 * r, innerR, top + inset, true),
                new LineTo(width - 2 * r, top + inset),
                arc(width - r - inset, innerR, top + r, true),
                new LineTo(width - r - inset, height - inset));
    }

    static double effectiveRadius(double width, double height, double topInset, double radius) {
        double bodyHeight = Math.max(0, height - topInset);
        return Math.max(0, Math.min(radius, Math.min(width / 4.0, bodyHeight / 2.0)));
    }

    private static ArcTo arc(double x, double radius, double y, boolean sweep) {
        ArcTo arc = new ArcTo();
        arc.setRadiusX(radius);
        arc.setRadiusY(radius);
        arc.setX(x);
        arc.setY(y);
        arc.setLargeArcFlag(false);
        arc.setSweepFlag(sweep);
        return arc;
    }
}
