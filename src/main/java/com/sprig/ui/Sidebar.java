package com.sprig.ui;

import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;

/** 侧栏的宽度与面板展开状态独立于中央分屏。 */
final class Sidebar extends BorderPane {
    private final SplitPane columns = new SplitPane();
    private final SplitPane panels = new SplitPane();
    private double width = 240;
    private double ratio = .52;

    Sidebar(Node topics, WorkspaceFilesPanel files, Node center) {
        TitledPane tree = section("话题", topics);
        TitledPane documents = section("工作区文件", files);
        documents.setGraphic(files.addButton());
        documents.setContentDisplay(ContentDisplay.RIGHT);
        panels.setOrientation(Orientation.VERTICAL);
        panels.getItems().addAll(tree, documents);
        panels.setDividerPosition(0, ratio);
        panels.setMinWidth(135);
        SplitPane.setResizableWithParent(panels, false);
        columns.getItems().addAll(panels, center);
        columns.widthProperty().addListener((o, old, size) -> {
            if (old.doubleValue() == 0 && size.doubleValue() > 0) resize();
        });
        VBox bar = new VBox(6, Icons.button("panel-left", "切换侧栏 (Ctrl+B)", this::toggle),
                Icons.button("messages-square", "话题", () -> reveal(tree)),
                Icons.button("folder", "工作区文件", () -> reveal(documents)));
        bar.getStyleClass().add("activity-bar");
        bar.setPrefWidth(44);
        setLeft(bar);
        setCenter(columns);
    }

    private TitledPane section(String name, Node node) {
        TitledPane pane = new TitledPane(name, node);
        pane.setAnimated(false);
        pane.setMinHeight(26);
        pane.expandedProperty().addListener((o, old, expanded) -> {
            if (!expanded && panels.getDividerPositions().length > 0 && panels.getHeight() > 0) {
                double value = panels.getDividerPositions()[0];
                if (value > .1 && value < .9) ratio = value;
            }
            pane.setMaxHeight(expanded ? Double.MAX_VALUE : 28);
            if (expanded) panels.setDividerPosition(0, ratio);
        });
        return pane;
    }

    private void reveal(TitledPane pane) {
        if (!shown()) toggle();
        pane.setExpanded(true);
        pane.getContent().requestFocus();
    }

    boolean shown() { return columns.getItems().contains(panels); }
    double savedWidth() { return shown() && panels.getWidth() > 0 ? panels.getWidth() : width; }

    void restore(boolean visible, double size) {
        if (shown() != visible) toggle();
        width = Math.max(135, size);
        resize();
    }

    private void resize() {
        if (shown() && columns.getWidth() > 0) {
            columns.setDividerPosition(0, Math.min(.75, width / columns.getWidth()));
        }
    }

    void toggle() {
        if (shown()) {
            width = savedWidth();
            columns.getItems().remove(panels);
        } else {
            columns.getItems().add(0, panels);
            resize();
            var fade = new javafx.animation.FadeTransition(javafx.util.Duration.millis(120), panels);
            fade.setFromValue(.45);
            fade.setToValue(1);
            fade.play();
        }
    }
}
