package com.sprig.ui;

import com.sprig.application.ExternalOpenService;
import com.sprig.application.WorkspaceFileService;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;

/** 文件打开路由、默认应用打开、失败操作与所在目录的协调入口；系统边界可替换，便于界面测试。 */
final class ExternalOpenSupport {
    private final MainWindow w;
    ExternalBridge bridge;

    ExternalOpenSupport(MainWindow w, ExternalBridge bridge) {
        this.w = w;
        this.bridge = bridge;
    }

    /** 文本走应用内标签；常用文件与图片始终交给默认应用，绝不创建内部 DocumentView。 */
    void openPath(String path, boolean permanent) {
        if (WorkspaceFileService.isSupportedTextFile(path)) w.openFile(path, permanent);
        else open(path);
    }

    /** 常用文件不支持应用内编辑：只提示改用默认应用或让 Agent 按格式修改。 */
    void editFile(String path) {
        if (!WorkspaceFileService.isSupportedTextFile(path)) {
            Alert alert = new Alert(Alert.AlertType.INFORMATION,
                    "常用文件请用默认应用编辑，或让 Agent 按格式修改。\n\n" + path, ButtonType.OK);
            alert.setTitle("无法在应用内编辑");
            alert.setHeaderText("常用文件请用默认应用编辑，或让 Agent 按格式修改");
            w.themeManager.styleDialog(alert);
            alert.showAndWait();
            return;
        }
        w.openFile(path, true);
        if (w.bench.current() instanceof DocumentView doc) doc.edit();
    }

    static void copyText(String text) {
        if (text == null) return;
        ClipboardContent content = new ClipboardContent();
        content.putString(text);
        Clipboard.getSystemClipboard().setContent(content);
    }

    void open(String path) {
        String ws = w.workspace();
        if (ws == null) return;
        w.tasks.run(() -> bridge.open(ws, path), result -> {
            if (!ws.equals(w.workspace())) return;
            if (result == null || !result.success()) {
                showFailure(path, result == null ? "默认应用未返回结果" : result.message());
            }
        }, error -> {
            if (ws.equals(w.workspace())) showFailure(path, messageOf(error));
        });
    }

    String absoluteFilePath(String path) {
        String ws = w.workspace();
        if (ws == null || path == null) return path;
        try {
            String absolute = bridge.absolutePath(ws, path);
            return absolute == null || absolute.isBlank() ? path : absolute;
        } catch (RuntimeException ex) {
            return path;
        }
    }

    private void showFailure(String path, String message) {
        if (w.workspace() == null) return;
        ButtonType copy = new ButtonType("复制路径", ButtonBar.ButtonData.LEFT);
        ButtonType folder = new ButtonType("打开所在目录", ButtonBar.ButtonData.LEFT);
        ButtonType close = new ButtonType("关闭", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("无法打开文件");
        alert.setHeaderText("无法用默认应用打开");
        alert.setContentText((message == null || message.isBlank() ? "无法打开该文件" : message)
                + "\n\n文件：" + path);
        alert.getButtonTypes().setAll(copy, folder, close);
        if (alert.getDialogPane().lookupButton(close) instanceof Button button) button.setDefaultButton(true);
        w.themeManager.styleDialog(alert);
        var choice = alert.showAndWait();
        if (choice.isEmpty() || choice.get() == close) return;
        if (choice.get() == copy) MainWindow.copyText(absoluteFilePath(path));
        else if (choice.get() == folder) openFolder(path);
    }

    private void openFolder(String path) {
        String ws = w.workspace();
        if (ws == null) return;
        ExternalOpenService.OpenResult result;
        try {
            result = bridge.openFolder(ws, path);
        } catch (RuntimeException ex) {
            result = ExternalOpenService.OpenResult.fail(false, messageOf(ex), null);
        }
        if (result != null && result.success()) return;
        Alert alert = new Alert(Alert.AlertType.ERROR,
                result == null || result.message() == null ? "无法打开所在目录" : result.message(), ButtonType.OK);
        alert.setTitle("无法打开所在目录");
        alert.setHeaderText("打开所在目录失败");
        w.themeManager.styleDialog(alert);
        alert.showAndWait();
    }

    private static String messageOf(Throwable failure) {
        if (failure == null) return "未知错误";
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}
