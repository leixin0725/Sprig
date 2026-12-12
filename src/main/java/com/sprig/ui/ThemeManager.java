package com.sprig.ui;

import com.sprig.domain.AppTheme;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import javafx.stage.Window;
import javafx.stage.WindowEvent;

import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

/**
 * 全窗口主题管理器：同步切换主窗口 Scene、弹窗 DialogPane 与 Markdown WebView 样式。
 */
public final class ThemeManager {

    final SimpleDoubleProperty readingZoom = new SimpleDoubleProperty(1);

    private static final String WORKBENCH_CSS = stylesheetPath("/styles/workbench.css");
    private static final String WINDOWS_FONT_CSS = stylesheetPath("/styles/windows-font.css");
    private static final String LIGHT_CSS = stylesheetPath("/styles/app-light.css");
    private static final String DARK_CSS = stylesheetPath("/styles/app-dark.css");

    private final Set<Scene> scenes = new CopyOnWriteArraySet<>();
    private final Set<Window> trackedWindows = Collections.newSetFromMap(new WeakHashMap<>());
    private final List<Consumer<MarkdownRenderService.Theme>> markdownThemeListeners = new CopyOnWriteArrayList<>();
    private volatile AppTheme currentTheme = AppTheme.LIGHT;

    public ThemeManager(AppTheme initialTheme) {
        ReadingFonts.load();
        this.currentTheme = initialTheme == null ? AppTheme.LIGHT : initialTheme;
    }

    public AppTheme currentTheme() {
        return currentTheme;
    }

    public MarkdownRenderService.Theme currentMarkdownTheme() {
        return toMarkdownTheme(currentTheme);
    }

    public void attachScene(Scene scene) {
        if (scene == null) {
            return;
        }
        scenes.add(scene);
        applyStylesheet(scene.getStylesheets(), currentTheme);
        observeSceneWindow(scene);
    }

    public void addMarkdownThemeListener(Consumer<MarkdownRenderService.Theme> listener) {
        Objects.requireNonNull(listener, "listener must not be null");
        markdownThemeListeners.add(listener);
        listener.accept(currentMarkdownTheme());
    }

    public void removeMarkdownThemeListener(Consumer<MarkdownRenderService.Theme> listener) {
        markdownThemeListeners.remove(listener);
    }

    public void setTheme(AppTheme theme) {
        AppTheme target = theme == null ? AppTheme.LIGHT : theme;
        this.currentTheme = target;
        for (Scene scene : scenes) {
            applyStylesheet(scene.getStylesheets(), target);
        }
        for (Window window : List.copyOf(trackedWindows)) {
            Win32WindowBridge.applyWindowTheme(window, target);
        }
        MarkdownRenderService.Theme mdTheme = toMarkdownTheme(target);
        for (Consumer<MarkdownRenderService.Theme> listener : markdownThemeListeners) {
            listener.accept(mdTheme);
        }
    }

    public void styleDialog(Dialog<?> dialog) {
        if (dialog == null) {
            return;
        }
        applyStylesheet(dialog.getDialogPane().getStylesheets(), currentTheme);
        Scene scene = dialog.getDialogPane().getScene();
        if (scene != null) {
            observeSceneWindow(scene);
        } else {
            dialog.getDialogPane().sceneProperty().addListener((obs, old, attached) -> {
                if (attached != null) observeSceneWindow(attached);
            });
        }
    }

    private void observeSceneWindow(Scene scene) {
        Window window = scene.getWindow();
        if (window != null) {
            trackWindow(window);
            return;
        }
        scene.windowProperty().addListener((obs, old, attached) -> {
            if (attached != null) trackWindow(attached);
        });
    }

    private void trackWindow(Window window) {
        if (!trackedWindows.add(window)) {
            Win32WindowBridge.applyWindowTheme(window, currentTheme);
            return;
        }
        if (window.isShowing()) {
            Win32WindowBridge.applyWindowTheme(window, currentTheme);
        }
        window.addEventHandler(WindowEvent.WINDOW_SHOWN, e ->
                Win32WindowBridge.applyWindowTheme(window, currentTheme));
    }

    private static void applyStylesheet(List<String> stylesheets, AppTheme theme) {
        stylesheets.remove(WINDOWS_FONT_CSS);
        stylesheets.remove(WORKBENCH_CSS);
        stylesheets.remove(LIGHT_CSS);
        stylesheets.remove(DARK_CSS);
        stylesheets.add(theme == AppTheme.DARK ? DARK_CSS : LIGHT_CSS);
        stylesheets.add(WORKBENCH_CSS);
        if (ReadingFonts.USE_WINDOWS_FONT) stylesheets.add(WINDOWS_FONT_CSS);
    }

    private static MarkdownRenderService.Theme toMarkdownTheme(AppTheme theme) {
        return theme == AppTheme.DARK
                ? MarkdownRenderService.Theme.DARK
                : MarkdownRenderService.Theme.LIGHT;
    }

    private static String stylesheetPath(String resourcePath) {
        URL url = ThemeManager.class.getResource(resourcePath);
        if (url == null) {
            throw new IllegalStateException("找不到样式文件: " + resourcePath);
        }
        return url.toExternalForm();
    }
}
