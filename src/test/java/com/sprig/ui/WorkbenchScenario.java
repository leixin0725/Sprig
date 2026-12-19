package com.sprig.ui;

import com.sprig.bootstrap.SprigContext;
import com.sprig.domain.AppTheme;
import com.sprig.domain.RequestStatus;
import javafx.application.Platform;
import javafx.collections.SetChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ColorPicker;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.web.WebView;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** 需要桌面环境的离线冒烟场景。两次启动复用同一临时目录，不接触正式数据库。 */
public final class WorkbenchScenario {
    private static final AtomicReference<Throwable> FAILURE = new AtomicReference<>();
    private static Stage stage;
    private static MainWindow w;
    private static SprigContext ctx;

    @org.junit.jupiter.api.Test
    void workbenchLifecycle() throws Exception {
        Path data = Files.createTempDirectory("sprig-ui-");
        Platform.startup(() -> {
            Platform.setImplicitExit(false);
            Thread.currentThread().setUncaughtExceptionHandler((t, e) -> {
                e.printStackTrace(System.err);
                FAILURE.compareAndSet(null, e);
            });
        });
        try {
            start(data);
            HomeScenario.checkHome(w, ctx, data);
            String ws = fx(w::workspace);
            String parent = fx(() -> w.bench.layout.active.selected.id());
            var child = ctx.topicTreeService().createChildNode(ws, parent, "第二话题");
            ctx.fileService().writeTextFile(ws, "files/test.md", "# 资料\n\n正文 **重点 Bold**", null);
            fx(() -> { w.refreshNodes(ws, () -> {}); return null; });
            waitFor(() -> w.nodes.containsKey(child.id()) && w.catalog.entries().size() >= 3);
            ContentKey a = new ContentKey(ws, false, parent);
            ContentKey b = new ContentKey(ws, false, child.id());
            ContentKey file = new ContentKey(ws, true, "files/test.md");
            checkFiles(ws, child.dirRelativePath());
            if (Boolean.getBoolean("sprig.test.drag")) checkDrag(data, parent);
            checkUsageBar();
            checkPreview(a, b, file);
            if (Boolean.getBoolean("sprig.test.snapshot")) {
                fx(() -> { SceneSnapshot.save(stage, "workbench-light"); return null; });
            }
            checkSending(a, b);
            if (Boolean.getBoolean("sprig.test.drag")) assertEquals(3, ctx.chatService().fileSources(parent).size());
            checkInlineActions(data, a);
            HomeScenario.cancelLeave(w, file, a);
            checkSplit(a, b, file);
            HomeScenario.checkMenus(w, ctx);
            waitFor(() -> w.lookupAll(".web-view").stream().filter(v -> v.isVisible() && v instanceof WebView web
                    && web.getEngine().getDocument() != null).count() >= 3);
            fx(() -> {
                boolean adjusted = ReadingFonts.USE_WINDOWS_FONT && stage.getOutputScaleY() == 1.25;
                assertEquals(adjusted ? "17.5px" : "16.5px", script("getComputedStyle(document.body).fontSize"));
                return null;
            });
            checkWindowControls();
            checkThemeSwitch();
            if (Boolean.getBoolean("sprig.test.snapshot")) {
                fx(() -> { SceneSnapshot.save(stage, "workbench-dark"); return null; });
            }
            checkAccentSwitch();
            fx(() -> { w.sidebar.toggle(); return null; });
            stop();
            start(data);
            HomeScenario.openRecent(w, "回归工作区");
            waitFor(() -> w.lookupAll(".web-view").stream().filter(v -> v.isVisible() && v instanceof WebView web
                    && web.getEngine().getDocument() != null).count() >= 3);
            fx(() -> {
                assertEquals(3, w.bench.layout.groups().size());
                assertFalse(w.sidebar.shown());
                assertEquals(AppTheme.DARK, w.themeManager.currentTheme());
                assertEquals(14, ctx.settingsService().getSettings().maxToolRounds());
                assertEquals(110, ctx.settingsService().appearance().zoomPercent());
                assertEquals("#2F5D8C", ctx.settingsService().appearance().accentLight());
                assertEquals("#E0A458", ctx.settingsService().appearance().accentDark());
                assertEquals("#E0A458", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
                assertWebAccent("#E0A458");
                assertZoom(110);
                assertEquals(b, w.bench.layout.active.selected);
                assertEquals("未发送草稿", input().getText());
                assertNotNull(w.bench.layout.owner(file));
                assertNotNull(w.bench.layout.owner(a));
                key(KeyCode.B);
                assertTrue(w.sidebar.shown());
                key(KeyCode.DIGIT1);
                assertEquals(a, w.bench.layout.active.selected);
                key(KeyCode.W);
                assertEquals(2, w.bench.layout.groups().size());
                w.bench.open(b, true, false);
                assertEquals("未发送草稿", input().getText());
                return null;
            });
            assertEquals(2, ctx.chatService().loadMessages(parent).size());
            assertEquals("REJECTED", ctx.chatService().events(parent).getLast().decision());
            assertNull(FAILURE.get());
            System.out.println("WORKBENCH SCENARIO PASSED");
        } finally {
            if (stage != null) stop();
            Platform.exit();
        }
    }

    private static void checkUsageBar() throws Exception {
        fx(() -> {
            assertNotNull(w.lookup(".usage-bar"));
            ThemeManager theme = new ThemeManager(AppTheme.LIGHT);
            UsageBar bar = new UsageBar(theme);
            Stage sample = new Stage();
            Scene scene = new Scene(bar, 620, 42);
            theme.attachScene(scene);
            sample.setScene(scene);
            sample.show();
            try {
                var total = new com.sprig.domain.UsageTotals(2, 1, 1000L, 200L, 750L, 1000, 150);
                var last = new com.sprig.domain.CallUsage(2, "test", 1000, 950, 10, 750, 100, 0, 2, 3, 4, 1);
                bar.capacity(1000);
                bar.update(new com.sprig.domain.UsageSnapshot(total, total, total, last));
                assertTrue(((javafx.scene.control.Label) bar.getChildren().getFirst()).getText().contains("75%"));
                assertTrue(bar.getChildren().getLast().getStyleClass().contains("usage-danger"));
                bar.capacity(2000);
                assertFalse(bar.getChildren().getLast().getStyleClass().contains("usage-danger"));
                assertEquals(1000, last.capacity());
                checkUsageCards(bar);
                theme.setTheme(AppTheme.DARK);
                bar.resize(270, 42);
                bar.layout();
                assertEquals("1.2K", ((javafx.scene.control.Label) bar.getChildren().getFirst()).getText());
                checkUsageCards(bar);
            } finally {
                sample.hide();
            }
            return null;
        });
    }

    private static void checkUsageCards(UsageBar bar) {
        for (var item : bar.getChildren()) {
            item.getOnMouseEntered().handle(null);
            var card = Window.getWindows().stream().map(window -> window.getScene().lookup(".usage-card"))
                    .filter(java.util.Objects::nonNull).findFirst().orElseThrow();
            assertTrue(card.getBoundsInLocal().getWidth() > 0);
            assertNotNull(card.lookup(".usage-heading"));
            item.getOnMouseExited().handle(null);
        }
    }

    private static void checkThemeSwitch() throws Exception {
        chooseTheme(AppTheme.DARK, 110, ButtonType.OK);
        waitFor(() -> ctx.settingsService().appearance().theme() == AppTheme.DARK);
        for (int zoom : new int[]{80, 90, 125, 150}) {
            chooseTheme(AppTheme.LIGHT, zoom, ButtonType.CANCEL);
            waitFor(() -> w.themeManager.currentTheme() == AppTheme.DARK);
            fx(() -> {
                assertZoom(110);
                assertEquals(14, ctx.settingsService().getSettings().maxToolRounds());
                return null;
            });
        }
        fx(() -> {
            assertTheme(AppTheme.DARK);
            assertZoom(110);
            assertEquals(AppTheme.DARK, ctx.settingsService().appearance().theme());
            return null;
        });
        chooseTheme(AppTheme.LIGHT, 100, ButtonType.OK);
        waitFor(() -> ctx.settingsService().appearance().theme() == AppTheme.LIGHT);
        chooseTheme(AppTheme.DARK, 110, ButtonType.OK);
        waitFor(() -> ctx.settingsService().appearance().theme() == AppTheme.DARK);
    }

    private static void chooseTheme(AppTheme theme, int zoom, ButtonType exit) throws Exception {
        fx(() -> {
            Button settings = w.lookupAll(".top-bar .button").stream()
                    .filter(node -> "模型及主题设置".equals(node.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow();
            FutureTask<Void> preview = new FutureTask<>(() -> {
                DialogPane dialog = Window.getWindows().stream().filter(Window::isShowing)
                        .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                        .map(DialogPane.class::cast).findFirst().orElseThrow();
                try {
                    TextField rounds = (TextField) dialog.lookup("#txtToolRounds");
                    assertEquals(Integer.toString(ctx.settingsService().getSettings().maxToolRounds()), rounds.getText());
                    rounds.setText(exit == ButtonType.OK ? "14" : "9");
                    selectTheme(dialog, theme);
                    selectZoom(dialog, zoom);
                    assertZoom(zoom);
                    assertTheme(theme);
                    assertTrue(dialog.getStylesheets().stream().anyMatch(css -> css.endsWith(
                            theme == AppTheme.DARK ? "app-dark.css" : "app-light.css")));
                } finally {
                    ((Button) dialog.lookupButton(exit)).fire();
                }
                return null;
            });
            Platform.runLater(preview);
            settings.fire();
            preview.get(2, TimeUnit.SECONDS);
            return null;
        });
    }

    @SuppressWarnings("unchecked")
    private static void selectTheme(DialogPane dialog, AppTheme theme) {
        ComboBox<AppTheme> selector = dialog.lookupAll(".combo-box").stream().map(ComboBox.class::cast)
                .filter(combo -> combo.getItems().contains(theme))
                .map(combo -> (ComboBox<AppTheme>) combo).findFirst().orElseThrow();
        assertEquals("浅色", selector.getConverter().toString(AppTheme.LIGHT));
        assertEquals("深色", selector.getConverter().toString(AppTheme.DARK));
        selector.getSelectionModel().select(theme);
    }

    @SuppressWarnings("unchecked")
    private static void selectZoom(DialogPane dialog, int percent) {
        ComboBox<Integer> selector = dialog.lookupAll(".combo-box").stream().map(ComboBox.class::cast)
                .filter(combo -> combo.getItems().contains(percent))
                .map(combo -> (ComboBox<Integer>) combo).findFirst().orElseThrow();
        selector.getSelectionModel().select(Integer.valueOf(percent));
    }

    private static void assertZoom(int percent) {
        w.applyCss();
        w.getScene().getRoot().layout();
        assertEquals(1, w.getLocalToSceneTransform().getMxx(), .001);
        assertEquals(14.3 * percent / 100, ((javafx.scene.control.ListCell<?>) w.lookup(".workspace-selector .list-cell")).getFont().getSize(), .02);
        w.lookupAll(".web-view").forEach(view -> {
            assertEquals(1, view.getLocalToSceneTransform().getMxx(), .001);
            assertEquals(percent / 100.0, ((javafx.scene.web.WebView) view).getZoom(), .001);
        });
    }

    private static void checkWindowControls() throws Exception {
        fx(() -> {
            assertEquals(javafx.stage.StageStyle.UNDECORATED, stage.getStyle());
            if (Win32WindowBridge.isWindows()) {
                assertTrue(Win32WindowBridge.isAttached(stage));
            }
            assertTrue(w.lookup(".top-bar").getBoundsInParent().getHeight() > 0);
            assertTrue(stage.getScene().getStylesheets().stream().anyMatch(css -> css.endsWith("workbench.css")));
            windowButton("最大化").fire();
            return null;
        });
        waitFor(() -> stage.isMaximized());
        fx(() -> { windowButton("还原窗口").fire(); return null; });
        waitFor(() -> !stage.isMaximized());
        fx(() -> {
            stage.setOnCloseRequest(javafx.event.Event::consume);
            windowButton("关闭窗口").fire();
            assertTrue(stage.isShowing());
            stage.setOnCloseRequest(null);
            return null;
        });
    }

    private static Button windowButton(String label) {
        return w.lookupAll(".window-controls .button").stream().map(Button.class::cast)
                .filter(button -> label.equals(button.getAccessibleText())).findFirst().orElseThrow();
    }

    private static void assertTheme(AppTheme theme) {
        String color = theme == AppTheme.DARK ? "rgb(38, 38, 38)" : "rgb(229, 226, 218)";
        var views = w.lookupAll(".web-view").stream().filter(WebView.class::isInstance)
                .map(WebView.class::cast).filter(view -> view.getEngine().getDocument() != null).toList();
        assertTrue(views.size() >= 3);
        boolean documentBoldFound = false;
        for (WebView view : views) {
            var engine = view.getEngine();
            assertEquals(color, engine.executeScript("getComputedStyle(document.body).backgroundColor"));
            if (Boolean.TRUE.equals(engine.executeScript("!!document.querySelector('p strong')"))) {
                assertEquals("700", engine.executeScript("getComputedStyle(document.querySelector('p strong')).fontWeight"));
                assertNotEquals(engine.executeScript("getComputedStyle(document.body).color"),
                        engine.executeScript("getComputedStyle(document.querySelector('p strong')).color"));
                documentBoldFound = true;
            }
        }
        assertTrue(documentBoldFound);
    }

    private static void checkAccentSwitch() throws Exception {
        openSettings(dialog -> {
            ColorPicker light = picker(dialog, "浅色强调色");
            ColorPicker dark = picker(dialog, "深色强调色");
            dark.setValue(Color.web("#E0A458"));
            assertEquals("#E0A458", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
            assertWebAccent("#E0A458");
            assertNativePrimary("#E0A458");
            resetButton(dialog, "深色强调色恢复默认").fire();
            assertEquals("#85C7C0", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
            assertWebAccent("#85C7C0");
            dark.setValue(Color.web("#E0A458"));
            light.setValue(Color.web("#2F5D8C"));
            selectTheme(dialog, AppTheme.LIGHT);
            assertEquals("#2F5D8C", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
            assertWebAccent("#2F5D8C");
            assertNativePrimary("#2F5D8C");
            resetButton(dialog, "浅色强调色恢复默认").fire();
            assertEquals("#7A383F", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
            light.setValue(Color.web("#2F5D8C"));
            if (Boolean.getBoolean("sprig.test.snapshot")) {
                try {
                    SceneSnapshot.save(dialog.getScene().getWindow(), "settings-accent");
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
            ((Button) dialog.lookupButton(ButtonType.CANCEL)).fire();
        });
        waitFor(() -> w.themeManager.currentTheme() == AppTheme.DARK);
        fx(() -> {
            assertEquals(null, ctx.settingsService().appearance().accentLight());
            assertEquals(null, ctx.settingsService().appearance().accentDark());
            assertEquals("#85C7C0", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
            assertTheme(AppTheme.DARK);
            assertWebAccent("#85C7C0");
            assertNativePrimary("#85C7C0");
            return null;
        });

        openSettings(dialog -> {
            picker(dialog, "浅色强调色").setValue(Color.web("#2F5D8C"));
            picker(dialog, "深色强调色").setValue(Color.web("#E0A458"));
            ((Button) dialog.lookupButton(ButtonType.OK)).fire();
        });
        waitFor(() -> "#E0A458".equals(ctx.settingsService().appearance().accentDark()));
        fx(() -> {
            assertEquals("#2F5D8C", ctx.settingsService().appearance().accentLight());
            assertEquals("#E0A458", ctx.settingsService().appearance().accentDark());
            assertEquals(AppTheme.DARK, w.themeManager.currentTheme());
            assertEquals("#E0A458", w.themeManager.currentPalette().nativeValue("-sprig-accent"));
            assertWebAccent("#E0A458");
            assertNativePrimary("#E0A458");
            return null;
        });
        if (Boolean.getBoolean("sprig.test.snapshot")) {
            fx(() -> { SceneSnapshot.save(stage, "workbench-dark-custom"); return null; });
        }
    }

    private static void openSettings(java.util.function.Consumer<DialogPane> action) throws Exception {
        fx(() -> {
            Button settings = w.lookupAll(".top-bar .button").stream()
                    .filter(node -> "模型及主题设置".equals(node.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow();
            FutureTask<Void> preview = new FutureTask<>(() -> {
                DialogPane dialog = Window.getWindows().stream().filter(Window::isShowing)
                        .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                        .map(DialogPane.class::cast).findFirst().orElseThrow();
                action.accept(dialog);
                return null;
            });
            Platform.runLater(preview);
            settings.fire();
            preview.get(4, TimeUnit.SECONDS);
            return null;
        });
    }

    private static ColorPicker picker(DialogPane dialog, String accessibleText) {
        return dialog.lookupAll(".color-picker").stream().filter(javafx.scene.Node.class::isInstance)
                .map(ColorPicker.class::cast).filter(picker -> accessibleText.equals(picker.getAccessibleText()))
                .findFirst().orElseThrow();
    }

    private static Button resetButton(DialogPane dialog, String accessibleText) {
        return dialog.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> accessibleText.equals(button.getAccessibleText())).findFirst().orElseThrow();
    }

    private static void assertWebAccent(String expectedHex) {
        int checked = 0;
        for (WebView view : w.lookupAll(".web-view").stream().filter(WebView.class::isInstance)
                .map(WebView.class::cast).filter(view -> view.getEngine().getDocument() != null).toList()) {
            Object value = view.getEngine().executeScript(
                    "getComputedStyle(document.documentElement).getPropertyValue('--link').trim()");
            assertTrue(expectedHex.equalsIgnoreCase(value.toString()), () -> "reading accent " + value);
            checked++;
        }
        assertTrue(checked > 0, "no loaded reading view checked");
    }

    private static void assertNativePrimary(String expectedHex) {
        w.applyCss();
        w.layout();
        var primary = (javafx.scene.layout.Region) w.lookup(".button.primary-button.icon");
        assertNotNull(primary);
        Color actual = (Color) primary.getBackground().getFills().getFirst().getFill();
        assertTrue(Math.abs(actual.getRed() - Color.web(expectedHex).getRed()) < .002
                && Math.abs(actual.getGreen() - Color.web(expectedHex).getGreen()) < .002
                && Math.abs(actual.getBlue() - Color.web(expectedHex).getBlue()) < .002, actual::toString);
    }

    private static void checkPreview(ContentKey a, ContentKey b, ContentKey file) throws Exception {
        fx(() -> {
            w.bench.open(b, false, false);
            input().setText("未发送草稿");
            w.bench.open(file, false, false);
            assertNull(w.bench.layout.owner(b));
            assertNotNull(w.bench.layout.owner(a));
            w.bench.open(b, false, false);
            assertEquals("未发送草稿", input().getText());
            w.bench.open(b, true, false);
            assertNull(w.bench.layout.active.preview);
            return null;
        });
    }

    private static void checkSending(ContentKey a, ContentKey b) throws Exception {
        fx(() -> {
            w.bench.close(a);
            w.bench.open(a, false, false);
            input().setText("测试并行");
            input().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, true, false, false));
            assertNull(w.bench.layout.active.preview);
            w.bench.close(a);
            assertEquals(b, w.bench.layout.active.selected);
            return null;
        });
        waitFor(() -> ctx.chatService().loadMessages(a.id()).stream().anyMatch(m ->
                m.role() == com.sprig.domain.MessageRole.ASSISTANT && m.status() == RequestStatus.COMPLETED));
        fx(() -> {
            w.bench.open(a, true, false);
            assertTrue(input().getText().isEmpty());
            return null;
        });
    }

    private static void checkInlineActions(Path data, ContentKey a) throws Exception {
        var repo = new com.sprig.persistence.SqliteMessageRepository(
                new com.sprig.persistence.DatabaseManager(data.resolve("sprig.db")));
        var assistant = ctx.chatService().loadMessages(a.id()).getLast();
        String id = assistant.id();
        int first = repo.startTool(id, assistant.content(), "read_workspace_file");
        repo.finishTool(first, new com.sprig.domain.ToolCallSummary("read_workspace_file", "{}", "结果", true));
        int second = repo.startTool(id, assistant.content(), "search_workspace");
        repo.finishTool(second, new com.sprig.domain.ToolCallSummary("search_workspace", "{}", "失败", false));
        repo.addSuggestion(id, assistant.content().length(), new com.sprig.domain.BranchSuggestion("probe-suggestion",
                a.workspace(), a.id(), "历史提议", "", "测试"));
        fx(() -> { ((ChatView) w.bench.current()).updateTopic(); return null; });
        waitFor(() -> Boolean.TRUE.equals(script("!!document.querySelector('[data-action=reject]')")));
        fx(() -> {
            assertEquals(1, ((Number) script("document.querySelectorAll('details.tools').length")).intValue());
            assertEquals(true, script("document.querySelector('details.tools').open"));
            script("document.querySelector('article.user [data-action=quote]').click()");
            return null;
        });
        waitFor(() -> w.bench.current().view().lookup(".chip") != null);
        fx(() -> {
            script("document.querySelector('[data-action=reject]').click()");
            return null;
        });
        waitFor(() -> "REJECTED".equals(repo.events(a.id()).getLast().decision()));
        waitFor(() -> Boolean.TRUE.equals(script("document.querySelector('.proposal')?.textContent.includes('已拒绝')")));
    }

    private static Object script(String js) {
        WebView view = (WebView) w.bench.current().view().lookup(".web-view");
        return view.getEngine().getDocument() == null ? null : view.getEngine().executeScript(js);
    }

    private static void checkDrag(Path data, String parent) throws Exception {
        Path upload = Files.writeString(data.resolve("drop.json"), "{}");
        var external = new javafx.scene.control.Label("测试拖放");
        fx(() -> {
            external.setOnDragDetected(event -> {
                var content = new javafx.scene.input.ClipboardContent();
                content.putFiles(java.util.List.of(upload.toFile()));
                external.startDragAndDrop(javafx.scene.input.TransferMode.COPY).setContent(content);
                event.consume();
            });
            w.filesPanel.setTop(external);
            stage.toFront();
            stage.requestFocus();
            return null;
        });
        waitFor(() -> stage.isFocused() && external.getWidth() > 0);
        drag(external, fx(() -> w.filesPanel.lookup(".global-files")));
        waitFor(() -> w.catalog.find("files/drop.json") != null);
        drag(external, fx(WorkbenchScenario::input));
        waitFor(() -> w.catalog.find("files/drop (2).json") != null && chips() == 1);
        var cell = fx(() -> w.filesPanel.lookupAll(".list-cell").stream()
                .filter(v -> v instanceof javafx.scene.control.ListCell<?> c && "test.md".equals(c.getText()))
                .findFirst().orElseThrow());
        drag(cell, fx(WorkbenchScenario::input));
        waitFor(() -> chips() == 2);
        drag(cell, fx(WorkbenchScenario::input));
        fx(() -> {
            assertEquals(2, chips());
            assertTrue(input().getText().isEmpty());
            w.filesPanel.setTop(null);
            w.bench.current().view().lookupAll(".button").stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "节点摘要".equals(b.getAccessibleText()))
                    .findFirst().orElseThrow().fire();
            return null;
        });
        waitFor(() -> summaryRow() != null);
        drag(fx(WorkbenchScenario::summaryRow), fx(WorkbenchScenario::input));
        waitFor(() -> chips() == 3);
        assertTrue(ctx.chatService().fileSources(parent).isEmpty());
    }

    private static javafx.scene.Node summaryRow() {
        return Window.getWindows().stream().map(window -> window.getScene().lookup(".summary-file"))
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    private static int chips() { return w.bench.current().view().lookupAll(".chip").size(); }

    private static void drag(Node from, Node to) throws Exception {
        var pointer = fx(javafx.scene.robot.Robot::new);
        waitFor(() -> {
            if (!stage.isFocused() && !(from.getScene().getWindow() instanceof javafx.stage.Popup)) return false;
            var bounds = from.localToScreen(from.getBoundsInLocal());
            if (bounds == null || bounds.isEmpty()) return false;
            if (from.isHover() && bounds.contains(pointer.getMousePosition())) return true;
            pointer.mouseMove(bounds.getCenterX(), bounds.getCenterY());
            return false;
        });
        var start = fx(() -> from.localToScreen(from.getBoundsInLocal()));
        var end = fx(() -> to.localToScreen(to.getBoundsInLocal()));
        var over = PseudoClass.getPseudoClass("file-over");
        var accepted = new AtomicBoolean();
        var targets = fx(() -> {
            assertTrue(from.isHover(), "拖放起点已离开测试控件");
            var nodes = new java.util.ArrayList<Node>();
            for (var node = to; node != null; node = node.getParent()) nodes.add(node);
            return nodes;
        });
        SetChangeListener<PseudoClass> listener = change ->
                accepted.set(targets.stream().anyMatch(node -> node.getPseudoClassStates().contains(over)));
        fx(() -> {
            targets.forEach(node -> node.getPseudoClassStates().addListener(listener));
            return null;
        });
        try {
            dragPointer(start, end, accepted);
        } finally {
            fx(() -> {
                targets.forEach(node -> node.getPseudoClassStates().removeListener(listener));
                return null;
            });
        }
        Thread.sleep(200);
    }

    private static void dragPointer(Bounds start, Bounds end, AtomicBoolean accepted) throws Exception {
        // Windows 原生拖放可能阻塞 JavaFX 任务队列，按下后的移动和释放必须独立于该队列。
        var robot = new Robot();
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        try {
            for (int i = 1; i <= 16; i++) {
                double ratio = i / 16.0;
                Thread.sleep(35);
                robot.mouseMove((int) Math.round(start.getCenterX() + (end.getCenterX() - start.getCenterX()) * ratio),
                        (int) Math.round(start.getCenterY() + (end.getCenterY() - start.getCenterY()) * ratio));
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
            do {
                Thread.sleep(35);
            } while (!accepted.get() && System.nanoTime() < deadline);
            assertTrue(accepted.get(), "拖放目标未接受文件");
        } finally {
            robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        }
    }

    private static void checkFiles(String ws, String dir) throws Exception {
        fx(() -> {
            var list = (javafx.scene.control.ListView<?>) w.filesPanel.lookup(".global-files");
            assertEquals(1, list.getItems().size());
            w.bench.current().view().lookupAll(".button").stream().filter(Button.class::isInstance)
                    .map(Button.class::cast).filter(b -> "节点摘要".equals(b.getAccessibleText()))
                    .findFirst().orElseThrow().fire();
            return null;
        });
        waitFor(() -> Window.getWindows().stream().anyMatch(window ->
                window.getScene().getRoot().lookupAll(".summary-heading").size() == 3));
        fx(() -> {
            var card = Window.getWindows().stream().map(window -> window.getScene().lookup(".file-summary"))
                    .filter(java.util.Objects::nonNull).findFirst().orElseThrow();
            assertNull(card.getEffect());
            assertNotNull(card.lookup(".summary-background").getEffect());
            if (Boolean.getBoolean("sprig.test.snapshot")) SceneSnapshot.save(card.getScene().getWindow(), "summary-check");
            Window.getWindows().stream().filter(window -> window instanceof javafx.stage.Popup)
                    .toList().forEach(Window::hide);
            w.moveFile("files/test.md", dir + "/renamed.md");
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.catalog.find(dir + "/renamed.md") != null);
        fx(() -> {
            assertTrue(((javafx.scene.control.ListView<?>) w.filesPanel.lookup(".global-files")).getItems().isEmpty());
            w.moveFile(dir + "/renamed.md", "files/test.md");
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.catalog.find("files/test.md") != null);
    }

    private static void checkSplit(ContentKey a, ContentKey b, ContentKey file) throws Exception {
        fx(() -> {
            w.bench.open(file, true, true);
            w.bench.layout.move(b, w.bench.layout.owner(file), 0, WorkbenchLayout.Edge.BOTTOM);
            w.bench.rebuild();
            assertEquals(3, w.bench.layout.groups().size());
            w.bench.open(a, true, false);
            assertSame(w.bench.layout.groups().getFirst(), w.bench.layout.active);
            w.bench.focus(b);
            assertEquals("未发送草稿", input().getText());
            return null;
        });
    }

    private static void key(KeyCode code) {
        w.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, false, true, false, false));
    }

    private static TextArea input() {
        return (TextArea) w.bench.current().view().lookup(".composer .text-area");
    }

    private static void start(Path data) throws Exception {
        ctx = SprigContext.createPreview(data);
        fx(() -> {
            var themes = new ThemeManager(ctx.settingsService().appearance());
            w = new MainWindow(ctx.workspaceService(), ctx.topicTreeService(), ctx.fileService(),
                    ctx.referenceService(), ctx.chatService(), ctx.settingsService(), themes, ctx.modeLabel(),
                    new WorkbenchState(ctx.workbench()),
                    ctx.documentService(), ctx.externalOpenService(), ctx.sourceReferenceService());
            stage = new Stage();
            stage.initStyle(javafx.stage.StageStyle.UNDECORATED);
            Scene scene = new Scene(w.scaledView(), 1080, 690);
            w.installWindowBar(stage, scene);
            themes.attachScene(scene);
            stage.setScene(scene);
            stage.show();
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.getCenter() instanceof HomeView);
    }

    private static void stop() throws Exception {
        fx(() -> { w.stop(); stage.hide(); stage = null; return null; });
        ctx.close();
    }

    static void waitFor(Callable<Boolean> condition) throws Exception {
        long limit = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!fx(condition)) {
            if (FAILURE.get() != null) throw new AssertionError(FAILURE.get());
            if (System.nanoTime() > limit) fail("等待界面状态超时");
            Thread.sleep(50);
        }
    }

    static <T> T fx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(20, TimeUnit.SECONDS);
    }
}
