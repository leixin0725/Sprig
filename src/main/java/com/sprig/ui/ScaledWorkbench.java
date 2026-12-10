package com.sprig.ui;

import javafx.scene.layout.Region;
import javafx.scene.transform.Scale;

/** 缩放后按可用空间重新布局，侧栏、原生控件和 WebView 共用同一比例。 */
final class ScaledWorkbench extends Region {
    private final Region content;
    private final Scale scale = new Scale(1, 1, 0, 0);

    ScaledWorkbench(Region content) {
        this.content = content;
        content.setManaged(false);
        content.getTransforms().add(scale);
        getChildren().add(content);
    }

    void setZoom(int percent) {
        double factor = percent / 100.0;
        scale.setX(factor);
        scale.setY(factor);
        requestLayout();
    }

    @Override
    protected void layoutChildren() {
        content.resizeRelocate(0, 0, getWidth() / scale.getX(), getHeight() / scale.getY());
    }

    @Override
    protected double computePrefWidth(double height) {
        return content.prefWidth(-1) * scale.getX();
    }

    @Override
    protected double computePrefHeight(double width) {
        return content.prefHeight(-1) * scale.getY();
    }
}
