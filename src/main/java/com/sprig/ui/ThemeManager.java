package com.sprig.ui;

import com.sprig.domain.AppTheme;
import javafx.scene.Scene;
import javafx.scene.control.Dialog;

import java.net.URL;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

/**
 * 全窗口主题管理器：同步切换主窗口 Scene、弹窗 DialogPane 与 Markdown WebView 样式。
 */
public final class ThemeManager {

    private static final String WORKBENCH_CSS = stylesheetPath("/styles/workbench.css");
    private static final String LIGHT_CSS = stylesheetPath("/styles/app-light.css");
    private static final String DARK_CSS = stylesheetPath("/styles/app-dark.css");

    private final Set<Scene> scenes = new CopyOnWriteArraySet<>();
    private final List<Consumer<MarkdownRenderService.Theme>> markdownThemeListeners = new CopyOnWriteArrayList<>();
    private volatile AppTheme currentTheme = AppTheme.LIGHT;

    public ThemeManager(AppTheme initialTheme) {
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
    }

    private static void applyStylesheet(List<String> stylesheets, AppTheme theme) {
        stylesheets.remove(WORKBENCH_CSS);
        stylesheets.remove(LIGHT_CSS);
        stylesheets.remove(DARK_CSS);
        stylesheets.add(theme == AppTheme.DARK ? DARK_CSS : LIGHT_CSS);
        stylesheets.add(WORKBENCH_CSS);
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
