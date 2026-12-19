package com.sprig.ui;

import javafx.event.Event;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

/** 主窗口工具栏兼作标题栏，关闭按钮走统一的未保存检查。 */
final class WindowBar {
    private static final double RESIZE_MARGIN = 5;
    private final Stage stage;
    private final Scene scene;
    private final Button minimize;
    private final Button maximize;
    private final Region dragArea;
    private final WindowSize windowSize;
    private Screen dragScreen;
    private Pointer drag;
    private Pointer resize;
    private boolean fallbackInstalled;

    WindowBar(Stage stage, Scene scene, HBox toolbar, Region dragArea, Button settingsButton,
              ThemeManager themes, WindowSize windowSize) {
        this.windowSize = windowSize;
        this.stage = stage;
        this.scene = scene;
        this.dragArea = dragArea;
        dragArea.setMinWidth(24);
        dragArea.setMaxHeight(Double.MAX_VALUE);
        dragArea.setPickOnBounds(true);

        minimize = Icons.button("minus", "最小化", this::minimize);
        maximize = Icons.button("square", "最大化", this::toggleMaximized);
        Button close = Icons.button("x", "关闭窗口", this::close);
        close.getStyleClass().add("window-close");
        HBox controls = new HBox(0, settingsButton, minimize, maximize, close);
        for (var node : controls.getChildren()) {
            if (node instanceof Button btn) {
                // 避免鼠标点击标题栏按钮后残留键盘焦点描边外框。
                btn.setFocusTraversable(false);
                btn.setMaxHeight(Double.MAX_VALUE);
            }
        }
        controls.setAlignment(Pos.CENTER_RIGHT);
        controls.setMaxHeight(Double.MAX_VALUE);
        controls.getStyleClass().add("window-controls");
        toolbar.getChildren().add(controls);
        stage.maximizedProperty().addListener((obs, old, current) -> updateMaximizeButton(current));
        stage.iconifiedProperty().addListener((obs, old, current) -> clearTransientStates());
        stage.focusedProperty().addListener((obs, old, current) -> {
            if (!current) clearTransientStates();
        });

        if (!Win32WindowBridge.install(stage, toolbar, maximize, this::toggleMaximized,
                themes::currentTheme, this::installFallback, windowSize)) {
            installFallback();
        }
    }

    private void installFallback() {
        if (fallbackInstalled) return;
        fallbackInstalled = true;
        dragArea.setOnMousePressed(this::startMove);
        dragArea.setOnMouseDragged(this::move);
        dragArea.setOnMouseReleased(this::finishMove);
        dragArea.setOnMouseClicked(event -> {
            if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY && event.getClickCount() == 2) {
                toggleMaximized();
            }
        });

        scene.addEventFilter(MouseEvent.MOUSE_MOVED, this::updateCursor);
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, this::startResize);
        scene.addEventFilter(MouseEvent.MOUSE_DRAGGED, this::resize);
        scene.addEventFilter(MouseEvent.MOUSE_RELEASED, event -> {
            if (resize != null) {
                windowSize.remember(stage.getWidth(), stage.getHeight());
                resize = null;
                updateCursor(event);
                event.consume();
            }
        });
    }

    private void minimize() {
        clearTransientStates();
        stage.setIconified(true);
    }

    private void close() {
        clearTransientStates();
        WindowEvent request = new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST);
        Event.fireEvent(stage, request);
        if (!request.isConsumed()) stage.hide();
    }

    private void toggleMaximized() {
        clearTransientStates();
        stage.setMaximized(!stage.isMaximized());
    }

    private void clearTransientStates() {
        BubbleTooltip.hideAll();
        minimize.disarm();
        maximize.disarm();
        maximize.getStyleClass().removeAll("nc-hover", "nc-pressed");
    }

    private void updateMaximizeButton(boolean maximized) {
        String name = maximized ? "还原窗口" : "最大化";
        maximize.setAccessibleText(name);
        Icons.setTooltip(maximize, name);
        maximize.setGraphic(Icons.glyph(maximized ? "copy" : "square"));
        scene.setCursor(Cursor.DEFAULT);
    }

    private record Pointer(double screenX, double screenY, double x, double y,
                           double width, double height, int horizontal, int vertical) {}

    private Pointer pointer(MouseEvent event, int horizontal, int vertical) {
        return new Pointer(event.getScreenX(), event.getScreenY(), stage.getX(), stage.getY(),
                stage.getWidth(), stage.getHeight(), horizontal, vertical);
    }

    private void startMove(MouseEvent event) {
        if (!event.isPrimaryButtonDown() || stage.isMaximized()) return;
        drag = pointer(event, 0, 0);
        dragScreen = screenAt(event);
    }

    private Screen screenAt(MouseEvent event) {
        return Screen.getScreensForRectangle(event.getScreenX(), event.getScreenY(), 1, 1)
                .stream().findFirst().orElse(null);
    }

    private void finishMove(MouseEvent event) {
        if (drag == null) return;
        drag = null;
        Screen target = screenAt(event);
        if (stage.isMaximized() || target == null || target.equals(dragScreen)) return;
        var bounds = windowSize.fit(target.getVisualBounds(), stage.getX(), stage.getY(), 1);
        stage.setWidth(bounds.getWidth());
        stage.setHeight(bounds.getHeight());
        stage.setX(bounds.getMinX());
        stage.setY(bounds.getMinY());
    }

    private void move(MouseEvent event) {
        if (drag == null || stage.isMaximized()) return;
        stage.setX(drag.x() + event.getScreenX() - drag.screenX());
        stage.setY(drag.y() + event.getScreenY() - drag.screenY());
    }

    private int edge(double coordinate, double length) {
        if (stage.isMaximized() || !stage.isResizable()) return 0;
        if (coordinate < RESIZE_MARGIN) return -1;
        return coordinate >= length - RESIZE_MARGIN ? 1 : 0;
    }

    private void updateCursor(MouseEvent event) {
        int x = edge(event.getSceneX(), scene.getWidth());
        int y = edge(event.getSceneY(), scene.getHeight());
        Cursor cursor = switch (x + 3 * y) {
            case -4, 4 -> Cursor.NW_RESIZE;
            case -2, 2 -> Cursor.NE_RESIZE;
            case -1, 1 -> Cursor.H_RESIZE;
            case -3, 3 -> Cursor.V_RESIZE;
            default -> Cursor.DEFAULT;
        };
        scene.setCursor(cursor);
    }

    private void startResize(MouseEvent event) {
        if (!event.isPrimaryButtonDown()) return;
        int x = edge(event.getSceneX(), scene.getWidth());
        int y = edge(event.getSceneY(), scene.getHeight());
        if (x == 0 && y == 0) return;
        resize = pointer(event, x, y);
        event.consume();
    }

    private void resize(MouseEvent event) {
        if (resize == null) return;
        if (resize.horizontal() != 0) {
            double delta = event.getScreenX() - resize.screenX();
            double width = Math.clamp(resize.width() + delta * resize.horizontal(),
                    stage.getMinWidth(), stage.getMaxWidth());
            stage.setWidth(width);
            if (resize.horizontal() < 0) stage.setX(resize.x() + resize.width() - width);
        }
        if (resize.vertical() != 0) {
            double delta = event.getScreenY() - resize.screenY();
            double height = Math.clamp(resize.height() + delta * resize.vertical(),
                    stage.getMinHeight(), stage.getMaxHeight());
            stage.setHeight(height);
            if (resize.vertical() < 0) stage.setY(resize.y() + resize.height() - height);
        }
        event.consume();
    }
}
