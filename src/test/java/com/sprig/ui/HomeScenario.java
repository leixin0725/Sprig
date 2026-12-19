package com.sprig.ui;

import com.sprig.bootstrap.SprigContext;
import javafx.application.Platform;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextArea;
import javafx.stage.Window;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.RadioMenuItem;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;

import static com.sprig.ui.WorkbenchScenario.fx;
import static com.sprig.ui.WorkbenchScenario.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/** 与整窗场景共用离线应用，验证首发、主页导航与分屏菜单联动。 */
final class HomeScenario {
    static void checkHome(MainWindow w, SprigContext ctx, Path data) throws Exception {
        Path file = Files.writeString(data.resolve("资料.md"), "离线预览");
        fx(() -> {
            HomeView home = (HomeView) w.getCenter();
            assertNull(w.workspace());
            assertNull(w.bench.current());
            var editor = (MessageInput) home.lookup(".composer");
            editor.input.setText("草稿");
            editor.input.clear();
            home.attach(file);
            ((Button) home.lookup(".chip .button")).fire();
            assertTrue(home.lookupAll(".chip").isEmpty());
            return null;
        });
        assertTrue(ctx.workspaceService().listWorkspaces().isEmpty());
        assertTrue(Files.exists(file));
        checkLastDeletion(w, ctx);
        fx(() -> {
            HomeView home = (HomeView) w.getCenter();
            home.attach(file);
            home.attach(file);
            assertEquals(1, home.lookupAll(".chip").size());
            var editor = (MessageInput) home.lookup(".composer");
            editor.input.setText("首发");
            for (int i = 0; i < 2; i++) {
                editor.input.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, true, false, false));
            }
            editor.submit.fire();
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.bench.current() != null && w.catalog.find("files/资料.md") != null);
        String root = fx(() -> w.bench.layout.active.selected.id());
        fx(() -> {
            w.applyCss();
            w.layout();
            var home = w.lookup(".home-slot .button");
            var bounds = home.localToScene(home.getLayoutBounds());
            var buttons = w.lookupAll(".activity-bar .button");
            assertFalse(buttons.isEmpty());
            for (var button : buttons) {
                var other = button.localToScene(button.getLayoutBounds());
                assertEquals(bounds.getCenterX(), other.getCenterX(), 1);
                assertEquals(bounds.getWidth(), other.getWidth(), 1);
                assertEquals(bounds.getHeight(), other.getHeight(), 1);
            }
            return null;
        });
        assertEquals(1, ctx.workspaceService().listWorkspaces().size());
        assertEquals(1, fx(() -> w.nodes.size()));
        for (int index = 1; index <= 4; index++) ctx.workspaceService().createWorkspace("空项目 " + index);
        ctx.workspaceService().createWorkspace("回归工作区");
        fx(() -> {
            w.lookupAll(".top-bar .button").stream().filter(n -> "主页".equals(n.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow().fire();
            assertNull(w.workspace());
            assertTrue(((MessageInput) w.lookup(".composer")).input.getText().isEmpty());
            return null;
        });
        waitFor(() -> w.lookupAll(".home-row").size() == 5);
        fx(() -> {
            w.applyCss();
            w.getScene().getRoot().layout();
            assertTrue(w.lookup(".home-row").getBoundsInParent().getWidth() > 400);
            if (Boolean.getBoolean("sprig.test.snapshot")) SceneSnapshot.save(w.getScene().getWindow(), "home");
            return null;
        });
        toggle(w, "全部工作区", 6);
        toggle(w, "收起", 5);
        openRecent(w, "回归工作区");
        waitFor(() -> !ctx.chatService().isNodeBusy(root));
        assertEquals(2, ctx.chatService().loadMessages(root).size());
        assertEquals(1, ctx.chatService().fileSources(root).size());
    }

    private static void checkLastDeletion(MainWindow w, SprigContext ctx) throws Exception {
        var only = ctx.workspaceService().createWorkspace("待删除的临时工作区");
        fx(() -> {
            ((HomeView) w.getCenter()).refresh(false);
            return null;
        });
        openRecent(w, only.name());
        assertEquals(only.id(), fx(w::workspace));
        fx(() -> {
            Platform.runLater(() -> ((Button) currentDialog().lookupButton(ButtonType.OK)).fire());
            w.lookupAll(".top-bar .button").stream().filter(n -> "删除工作区".equals(n.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow().fire();
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.getCenter() instanceof HomeView);
        assertTrue(ctx.workspaceService().listWorkspaces().isEmpty());
    }

    static void openRecent(MainWindow w, String name) throws Exception {
        waitFor(() -> w.lookupAll(".home-row").stream().anyMatch(n -> name.equals(n.getAccessibleText())));
        fx(() -> {
            Button row = w.lookupAll(".home-row").stream().filter(n -> name.equals(n.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow();
            row.requestFocus();
            row.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.bench.current() != null);
    }

    private static void toggle(MainWindow w, String label, int count) throws Exception {
        fx(() -> {
            Hyperlink expand = (Hyperlink) w.lookup(".home .hyperlink");
            assertEquals(label, expand.getText());
            expand.fire();
            return null;
        });
        waitFor(() -> w.lookupAll(".home-row").size() == count);
    }

    private static void addProfile(MainWindow w, ButtonType exit) throws Exception {
        fx(() -> {
            var action = new FutureTask<Void>(() -> {
                var dialog = currentDialog();
                try {
                    dialog.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                            .filter(button -> "新增".equals(button.getText())).findFirst().orElseThrow().fire();
                } finally {
                    ((Button) dialog.lookupButton(exit)).fire();
                }
                return null;
            });
            Platform.runLater(action);
            w.settings.open();
            action.get();
            return null;
        });
    }

    private static DialogPane currentDialog() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
    }

    static void cancelLeave(MainWindow w, ContentKey file, ContentKey previous) throws Exception {
        fx(() -> { w.editFile(file.id()); return null; });
        waitFor(() -> w.bench.current().view().lookup(".document-text") instanceof TextArea area && area.isEditable());
        fx(() -> {
            var area = (TextArea) w.bench.current().view().lookup(".document-text");
            String before = area.getText();
            area.appendText("未保存的修改");
            Platform.runLater(() -> ((Button) currentDialog().lookupButton(ButtonType.CANCEL)).fire());
            w.lookupAll(".top-bar .button").stream().filter(n -> "主页".equals(n.getAccessibleText()))
                    .map(Button.class::cast).findFirst().orElseThrow().fire();
            assertEquals(file.workspace(), w.workspace());
            assertEquals(before + "未保存的修改", area.getText());
            area.setText(before);
            w.bench.close(file);
            w.bench.open(previous, true, false);
            return null;
        });
    }

    static void checkMenus(MainWindow w, SprigContext ctx) throws Exception {
        var service = ctx.settingsService();
        var original = service.catalog();
        var first = original.effective(null);
        addProfile(w, ButtonType.CANCEL);
        assertEquals(original, service.catalog());
        addProfile(w, ButtonType.OK);
        waitFor(() -> !w.isDisabled() && service.catalog().profiles().size() == 2);
        var second = service.catalog().profiles().getLast();
        assertNotEquals(first.id(), second.id());
        String ws = fx(w::workspace);
        fx(() -> {
            var menus = w.lookupAll(".composer .menu-button");
            assertEquals(2, menus.size());
            var menu = (ModelMenu) menus.iterator().next();
            menu.getItems().stream().filter(item -> second.name().equals(item.getText())).findFirst().orElseThrow().fire();
            return null;
        });
        waitFor(() -> !w.isDisabled() && w.lookupAll(".composer .menu-button").stream()
                .allMatch(node -> ((ModelMenu) node).getText().equals(second.name())));
        assertEquals(second.id(), service.catalog().selection(ws));
        assertEquals(first.id(), service.catalog().defaultId());
        fx(() -> {
            var menu = (ModelMenu) w.lookup(".composer .menu-button");
            assertTrue(((RadioMenuItem) menu.getItems().get(3)).isSelected());
            menu.getItems().get(1).fire();
            return null;
        });
        waitFor(() -> !w.isDisabled() && service.catalog().selection(ws) == null);
    }
}
