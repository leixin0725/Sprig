package com.sprig.ui;

import javafx.animation.PauseTransition;
import javafx.geometry.Bounds;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Popup;
import javafx.stage.Screen;
import javafx.stage.Window;
import javafx.util.Duration;

/**
 * Obsidian 风格带尖角高对比胶囊气泡提示。
 * 支持普通 JavaFX 节点以及由 Win32 非客户区驱动的外部悬停（如最大化按钮）。
 */
final class BubbleTooltip {
    private static final String TEXT_KEY = "sprig.bubbleTooltip.text";
    private static final String INSTALLED_KEY = "sprig.bubbleTooltip.installed";
    private static final Duration SHOW_DELAY = Duration.millis(420);
    private static final double ANCHOR_GAP = 4.0;
    private static final double SCREEN_MARGIN = 6.0;
    private static final double ARROW_HALF_WIDTH = 6.0;
    private static final double CORNER_INSET = 10.0;

    private static PauseTransition timer;
    private static Popup popup;
    private static VBox root;
    private static Region arrow;
    private static Label body;
    private static Node pendingAnchor;
    private static Node activeAnchor;

    private BubbleTooltip() {}

    record Placement(double x, double y, boolean above, double arrowOffsetX) {}

    private static void ensureUi() {
        if (popup != null) return;
        arrow = new Region();
        arrow.getStyleClass().add("bubble-tooltip-arrow");
        arrow.setMouseTransparent(true);
        body = new Label();
        body.getStyleClass().add("bubble-tooltip-body");
        body.setMouseTransparent(true);
        root = new VBox(arrow, body);
        root.getStyleClass().add("bubble-tooltip");
        root.setAlignment(Pos.CENTER);
        root.setMouseTransparent(true);
        popup = new Popup();
        popup.setAutoHide(false);
        popup.setAutoFix(false);
        popup.setConsumeAutoHidingEvents(false);
        popup.getContent().add(root);
    }

    private static PauseTransition ensureTimer() {
        if (timer == null) {
            timer = new PauseTransition(SHOW_DELAY);
            timer.setOnFinished(event -> {
                if (pendingAnchor != null) showNow(pendingAnchor);
            });
        }
        return timer;
    }

    static void install(Node anchor, String text) {
        anchor.getProperties().put(TEXT_KEY, text);
        if (Boolean.TRUE.equals(anchor.getProperties().put(INSTALLED_KEY, Boolean.TRUE))) {
            return;
        }
        anchor.addEventHandler(MouseEvent.MOUSE_ENTERED, e -> schedule(anchor));
        anchor.addEventHandler(MouseEvent.MOUSE_EXITED, e -> hide(anchor));
        anchor.addEventHandler(MouseEvent.MOUSE_PRESSED, e -> hide(anchor));
        anchor.sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (oldScene != null && (anchor == pendingAnchor || anchor == activeAnchor)) {
                hide(anchor);
            }
        });
    }

    static void updateText(Node anchor, String text) {
        anchor.getProperties().put(TEXT_KEY, text);
        if (anchor == activeAnchor && popup != null && popup.isShowing()) {
            if (text == null || text.isBlank()) hide(anchor);
            else showNow(anchor);
        }
    }

    static String text(Node anchor) {
        Object value = anchor.getProperties().get(TEXT_KEY);
        return value instanceof String s ? s : null;
    }

    /** 供 Win32 非客户区（HTMAXBUTTON）手动同步悬停显示与取消。 */
    static void setExternalHover(Node anchor, boolean hovered) {
        if (hovered) schedule(anchor);
        else hide(anchor);
    }

    static void schedule(Node anchor) {
        String content = text(anchor);
        if (content == null || content.isBlank()) {
            hide(anchor);
            return;
        }
        if (anchor == pendingAnchor && ((timer != null && timer.getStatus() == javafx.animation.Animation.Status.RUNNING)
                || (anchor == activeAnchor && popup != null && popup.isShowing()))) {
            return;
        }
        hideAll();
        pendingAnchor = anchor;
        ensureTimer().playFromStart();
    }

    static void hide(Node anchor) {
        if (anchor == pendingAnchor || anchor == activeAnchor) {
            hideAll();
        }
    }

    static void hideAll() {
        if (timer != null) timer.stop();
        pendingAnchor = null;
        activeAnchor = null;
        if (popup != null && popup.isShowing()) popup.hide();
    }

    /** 计算水平居中、不超出屏幕边界并在下方空间不足时翻转到上方的锚点位置。 */
    static Placement computeAnchorPosition(double anchorMinX, double anchorMaxX,
                                           double anchorMinY, double anchorMaxY,
                                           double bubbleWidth, double bubbleHeight,
                                           double screenMinX, double screenMaxX,
                                           double screenMinY, double screenMaxY,
                                           double gap, double screenMargin) {
        double centerX = (anchorMinX + anchorMaxX) / 2.0;
        double minX = screenMinX + screenMargin;
        double maxX = Math.max(minX, screenMaxX - screenMargin - bubbleWidth);
        double x = Math.clamp(centerX - bubbleWidth / 2.0, minX, maxX);

        boolean above = anchorMaxY + gap + bubbleHeight > screenMaxY - screenMargin
                && anchorMinY - gap - bubbleHeight >= screenMinY + screenMargin;
        double y = above ? anchorMinY - gap - bubbleHeight : anchorMaxY + gap;

        double maxArrowShift = Math.max(0, bubbleWidth / 2.0 - CORNER_INSET - ARROW_HALF_WIDTH);
        double arrowOffset = Math.clamp(centerX - (x + bubbleWidth / 2.0), -maxArrowShift, maxArrowShift);
        return new Placement(x, y, above, arrowOffset);
    }

    private static void showNow(Node anchor) {
        Scene scene = anchor.getScene();
        Window owner = scene == null ? null : scene.getWindow();
        String content = text(anchor);
        if (owner == null || !owner.isShowing() || !owner.isFocused()
                || !anchor.isVisible() || anchor.isDisabled() || content == null || content.isBlank()) {
            hideAll();
            return;
        }
        Bounds bounds = anchor.localToScreen(anchor.getBoundsInLocal());
        if (bounds == null || bounds.isEmpty()) {
            hideAll();
            return;
        }
        ensureUi();
        syncTheme(scene);
        body.setText(content);
        root.getChildren().setAll(arrow, body);
        arrow.getStyleClass().remove("above");
        root.applyCss();
        root.layout();
        double width = Math.ceil(root.prefWidth(-1));
        double height = Math.ceil(root.prefHeight(-1));
        Rectangle2D screen = screenFor(bounds);
        Placement pos = computeAnchorPosition(
                bounds.getMinX(), bounds.getMaxX(), bounds.getMinY(), bounds.getMaxY(),
                width, height, screen.getMinX(), screen.getMaxX(), screen.getMinY(), screen.getMaxY(),
                ANCHOR_GAP, SCREEN_MARGIN);
        if (pos.above()) {
            arrow.getStyleClass().add("above");
            root.getChildren().setAll(body, arrow);
        }
        arrow.setTranslateX(pos.arrowOffsetX());
        activeAnchor = anchor;
        if (!popup.isShowing()) {
            popup.show(owner, pos.x(), pos.y());
        } else {
            popup.setX(pos.x());
            popup.setY(pos.y());
        }
    }

    private static void syncTheme(Scene ownerScene) {
        var targetSheets = popup.getScene().getStylesheets();
        var ownerSheets = ownerScene.getStylesheets();
        if (!targetSheets.equals(ownerSheets)) {
            targetSheets.setAll(ownerSheets);
        }
        // 复制主窗口根内联变量（含自定义强调色与当前缩放字号），确保弹层同步变色。
        String rootStyle = ownerScene.getRoot() == null ? "" : ownerScene.getRoot().getStyle();
        if (!rootStyle.equals(root.getStyle())) {
            root.setStyle(rootStyle);
        }
    }

    private static Rectangle2D screenFor(Bounds bounds) {
        return Screen.getScreensForRectangle(bounds.getMinX(), bounds.getMinY(),
                        Math.max(1, bounds.getWidth()), Math.max(1, bounds.getHeight()))
                .stream().findFirst().orElseGet(Screen::getPrimary).getVisualBounds();
    }
}
