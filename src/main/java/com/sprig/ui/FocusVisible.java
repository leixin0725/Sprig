package com.sprig.ui;

import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseEvent;

/**
 * 为 JavaFX 21 模拟现代 :focus-visible 行为：
 * 仅在键盘导航切换焦点时为 Scene 根节点打开 :keyboard-focus 伪类，
 * 鼠标点击触发的焦点不显示全应用强调色外框。
 */
final class FocusVisible {
    private static final PseudoClass KEYBOARD_FOCUS = PseudoClass.getPseudoClass("keyboard-focus");
    private static final String INSTALLED_KEY = "sprig.focusVisible.installed";

    private FocusVisible() {}

    static void install(Scene scene) {
        if (scene == null) return;
        var properties = scene.getProperties();
        if (Boolean.TRUE.equals(properties.put(INSTALLED_KEY, Boolean.TRUE))) return;
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (isNavigationKey(event.getCode())) setKeyboardFocus(scene, true);
        });
        scene.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> setKeyboardFocus(scene, false));
    }

    static boolean isNavigationKey(KeyCode code) {
        if (code == null) return false;
        return switch (code) {
            case TAB, UP, DOWN, LEFT, RIGHT, HOME, END, PAGE_UP, PAGE_DOWN -> true;
            default -> false;
        };
    }

    private static void setKeyboardFocus(Scene scene, boolean active) {
        Node root = scene.getRoot();
        if (root != null) root.pseudoClassStateChanged(KEYBOARD_FOCUS, active);
    }
}
