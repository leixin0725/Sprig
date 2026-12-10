package com.sprig.ui;

import com.sprig.bootstrap.SprigContext;
import com.sprig.domain.AppTheme;
import com.sprig.domain.RequestStatus;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.web.WebView;
import javafx.stage.Stage;
import javafx.stage.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.*;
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
            String ws = fx(w::workspace);
            String parent = fx(() -> w.bench.layout.active.selected.id());
            var child = ctx.topicTreeService().createChildNode(ws, parent, "第二话题");
            ctx.fileService().writeTextFile(ws, "files/test.md", "# 资料\n\n正文", null);
            fx(() -> { w.refreshNodes(ws, () -> {}); return null; });
            waitFor(() -> w.nodes.containsKey(child.id()) && w.filesPanel.entries().size() >= 3);
            ContentKey a = new ContentKey(ws, false, parent);
            ContentKey b = new ContentKey(ws, false, child.id());
            ContentKey file = new ContentKey(ws, true, "files/test.md");
            checkPreview(a, b, file);
            checkSending(a, b);
            checkInlineActions(data, a);
            checkSplit(a, b, file);
            waitFor(() -> w.lookupAll(".web-view").stream().filter(v -> v.isVisible() && v instanceof WebView web
                    && web.getEngine().getDocument() != null).count() >= 3);
            checkThemeSwitch();
            fx(() -> { w.sidebar.toggle(); return null; });
            stop();
            start(data);
            fx(() -> {
                assertEquals(3, w.bench.layout.groups().size());
                assertFalse(w.sidebar.shown());
                assertEquals(AppTheme.DARK, w.themeManager.currentTheme());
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

    private static void checkThemeSwitch() throws Exception {
        chooseTheme(AppTheme.DARK, ButtonType.OK);
        waitFor(() -> ctx.settingsService().getSettings().theme() == AppTheme.DARK);
        chooseTheme(AppTheme.LIGHT, ButtonType.CANCEL);
        waitFor(() -> w.themeManager.currentTheme() == AppTheme.DARK);
        fx(() -> {
            assertTheme(AppTheme.DARK);
            assertEquals(AppTheme.DARK, ctx.settingsService().getSettings().theme());
            return null;
        });
        chooseTheme(AppTheme.LIGHT, ButtonType.OK);
        waitFor(() -> ctx.settingsService().getSettings().theme() == AppTheme.LIGHT);
        chooseTheme(AppTheme.DARK, ButtonType.OK);
        waitFor(() -> ctx.settingsService().getSettings().theme() == AppTheme.DARK);
    }

    private static void chooseTheme(AppTheme theme, ButtonType exit) throws Exception {
        fx(() -> {
            Button settings = w.lookupAll(".top-bar .button").stream()
                    .filter(node -> "模型及主题设置".equals(node.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow();
            FutureTask<Void> preview = new FutureTask<>(() -> {
                DialogPane dialog = Window.getWindows().stream().filter(Window::isShowing)
                        .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                        .map(DialogPane.class::cast).findFirst().orElseThrow();
                try {
                    selectTheme(dialog, theme);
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

    private static void assertTheme(AppTheme theme) {
        String color = theme == AppTheme.DARK ? "rgb(38, 38, 38)" : "rgb(229, 226, 218)";
        var views = w.lookupAll(".web-view").stream().filter(WebView.class::isInstance)
                .map(WebView.class::cast).filter(view -> view.getEngine().getDocument() != null).toList();
        assertTrue(views.size() >= 3);
        for (WebView view : views) {
            assertEquals(color, view.getEngine().executeScript("getComputedStyle(document.body).backgroundColor"));
        }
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
            var themes = new ThemeManager(ctx.settingsService().getSettings().theme());
            w = new MainWindow(ctx.workspaceService(), ctx.topicTreeService(), ctx.fileService(),
                    ctx.referenceService(), ctx.chatService(), ctx.settingsService(), themes, ctx.modeLabel(),
                    new WorkbenchState(ctx.workbench()));
            stage = new Stage();
            Scene scene = new Scene(w, 1080, 690);
            themes.attachScene(scene);
            stage.setScene(scene);
            stage.show();
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.bench.current() != null);
    }

    private static void stop() throws Exception {
        fx(() -> { w.stop(); stage.hide(); stage = null; return null; });
        ctx.close();
    }

    private static void waitFor(Callable<Boolean> condition) throws Exception {
        long limit = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!fx(condition)) {
            if (FAILURE.get() != null) throw new AssertionError(FAILURE.get());
            if (System.nanoTime() > limit) fail("等待界面状态超时");
            Thread.sleep(50);
        }
    }

    private static <T> T fx(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        Platform.runLater(task);
        return task.get(20, TimeUnit.SECONDS);
    }
}
