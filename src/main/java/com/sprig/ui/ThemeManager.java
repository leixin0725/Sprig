package com.sprig.ui;

import com.sprig.domain.AppTheme;
import com.sprig.domain.AppearanceSettings;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.scene.Node;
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
 * 全局外观管理器：一次应用完整主题色板到主窗口、弹窗、浮层与 Markdown 阅读区。
 */
public final class ThemeManager {

    final SimpleDoubleProperty readingZoom = new SimpleDoubleProperty(1);

    private static final String WORKBENCH_CSS = stylesheetPath("/styles/workbench.css");
    private static final String WINDOWS_FONT_CSS = stylesheetPath("/styles/windows-font.css");
    private static final String LIGHT_CSS = stylesheetPath("/styles/app-light.css");
    private static final String DARK_CSS = stylesheetPath("/styles/app-dark.css");

    private final Set<Scene> scenes = new CopyOnWriteArraySet<>();
    private final Set<Window> trackedWindows = Collections.newSetFromMap(new WeakHashMap<>());
    private final Set<Node> styledRoots = Collections.newSetFromMap(new WeakHashMap<>());
    private final List<Consumer<ThemePalette.Resolved>> appearanceListeners = new CopyOnWriteArrayList<>();
    private volatile AppearanceSettings appearance = AppearanceSettings.defaults();
    private volatile ThemePalette.Resolved palette = ThemePalette.resolve(AppTheme.LIGHT, (String) null);

    public ThemeManager(AppTheme initialTheme) {
        this(AppearanceSettings.defaults().withTheme(initialTheme));
    }

    public ThemeManager(AppearanceSettings initialAppearance) {
        ReadingFonts.load();
        this.appearance = initialAppearance == null ? AppearanceSettings.defaults() : initialAppearance;
        this.palette = ThemePalette.resolve(this.appearance.theme(), this.appearance);
    }

    public AppearanceSettings currentAppearance() {
        return appearance;
    }

    public AppTheme currentTheme() {
        return appearance.theme();
    }

    public ThemePalette.Resolved currentPalette() {
        return palette;
    }

    public MarkdownRenderService.Theme currentMarkdownTheme() {
        return toMarkdownTheme(appearance.theme());
    }

    public void attachScene(Scene scene) {
        if (scene == null) return;
        scenes.add(scene);
        FocusVisible.install(scene);
        applyStylesheet(scene.getStylesheets(), appearance.theme());
        applyNodeStyle(scene.getRoot());
        observeSceneWindow(scene);
    }

    public void addAppearanceListener(Consumer<ThemePalette.Resolved> listener) {
        Objects.requireNonNull(listener, "listener must not be null");
        appearanceListeners.add(listener);
        listener.accept(palette);
    }

    public void removeAppearanceListener(Consumer<ThemePalette.Resolved> listener) {
        appearanceListeners.remove(listener);
    }

    /** 仅切换深浅，保留用户已配置的强调色。 */
    public void setTheme(AppTheme theme) {
        applyAppearance(appearance.withTheme(theme));
    }

    /** 原子应用主题与两种强调色，并同步所有已跟踪的原生根节点与阅读区。 */
    public void applyAppearance(AppearanceSettings next) {
        AppearanceSettings target = next == null ? AppearanceSettings.defaults() : next;
        this.appearance = target;
        ThemePalette.Resolved resolved = ThemePalette.resolve(target.theme(), target);
        this.palette = resolved;
        for (Scene scene : scenes) {
            applyStylesheet(scene.getStylesheets(), target.theme());
        }
        for (Node root : List.copyOf(styledRoots)) {
            applyNodeStyle(root);
        }
        for (Window window : List.copyOf(trackedWindows)) {
            Win32WindowBridge.applyWindowTheme(window, target.theme());
        }
        for (Consumer<ThemePalette.Resolved> listener : appearanceListeners) {
            listener.accept(resolved);
        }
    }

    /** 使对话框使用共享规则，并将当前色板注入其根节点。 */
    public void styleDialog(Dialog<?> dialog) {
        if (dialog == null) return;
        var pane = dialog.getDialogPane();
        applyStylesheet(pane.getStylesheets(), appearance.theme());
        ThemePalette.Resolved current = palette;
        applyNodeStyle(pane, current);
        Scene scene = pane.getScene();
        if (scene != null) {
            FocusVisible.install(scene);
            observeSceneWindow(scene);
        } else {
            pane.sceneProperty().addListener((obs, old, attached) -> {
                if (attached != null) {
                    FocusVisible.install(attached);
                    applyNodeStyle(pane, current);
                    observeSceneWindow(attached);
                }
            });
        }
    }

    /** 弹出层不继承主 Scene 的内联变量，显示前对弹层根节点复用同一解析结果。 */
    void stylePopupRoot(Node root) {
        applyNodeStyle(root);
    }

    void applyNodeStyle(ScaledWorkbench root) {
        applyNodeStyle((Node) root);
    }

    private void applyNodeStyle(Node root) {
        if (root == null) return;
        applyNodeStyle(root, palette);
    }

    private void applyNodeStyle(Node root, ThemePalette.Resolved resolved) {
        if (root == null) return;
        styledRoots.add(root);
        String font = root instanceof ScaledWorkbench scaled ? scaled.fontDeclaration() : "";
        root.setStyle(font + " " + resolved.nativeStyle());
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
            Win32WindowBridge.applyWindowTheme(window, appearance.theme());
            return;
        }
        if (window.isShowing()) {
            Win32WindowBridge.applyWindowTheme(window, appearance.theme());
        }
        window.addEventHandler(WindowEvent.WINDOW_SHOWN, e ->
                Win32WindowBridge.applyWindowTheme(window, appearance.theme()));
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
