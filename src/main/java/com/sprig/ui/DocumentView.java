package com.sprig.ui;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** 文件标签页保留打开时的版本，外部刷新不能覆盖编辑副本。 */
final class DocumentView extends BorderPane implements Workbench.Page {
    private record Snapshot(String text, String html, Instant modified) {}

    private final WorkspaceFileService files;
    private final String workspace;
    private final String path;
    private final ThemeManager themes;
    private final Runnable pin;
    private final Runnable refreshFiles;
    private final ReadingView reading;
    private final TextArea text = new TextArea();
    private final Label status = new Label();
    private final Button editButton = Icons.button("pencil", "编辑", this::edit);
    private final Button saveButton = Icons.button("save", "保存", this::save);
    private final Button cancelButton = Icons.button("undo-2", "取消编辑", this::cancel);
    private final Button reloadButton = Icons.button("refresh-cw", "重新读取", this::refresh);
    private Snapshot snapshot;
    private String editBase;
    private int generation;
    private boolean editing;
    private boolean editRequested;
    private boolean disposed;

    DocumentView(WorkspaceFileService files, String ws, String path, ThemeManager themes,
                 MarkdownRenderService renderer, Runnable pin, Runnable refresh) {
        this.files = files;
        this.workspace = ws;
        this.path = path;
        this.themes = themes;
        this.pin = pin;
        this.refreshFiles = refresh;
        reading = path.toLowerCase(Locale.ROOT).matches(".*\\.(md|markdown)")
                ? new ReadingView(renderer, files, ws, path, themes, null) : null;
        initLayout();
        refresh();
    }

    private void initLayout() {
        setMinSize(0, 0);
        Label location = new Label(path);
        location.setMaxWidth(Double.MAX_VALUE);
        location.setMinWidth(0);
        location.setTooltip(new Tooltip(path));
        HBox.setHgrow(location, Priority.ALWAYS);
        HBox header = new HBox(4, location, status, reloadButton, editButton, saveButton, cancelButton);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("panel-header");
        setTop(header);
        text.setWrapText(true);
        text.getStyleClass().add("document-text");
        text.setEditable(false);
        text.textProperty().addListener((o, before, after) -> updateDirty());
        setCenter(reading == null ? text : reading);
        updateButtons();
    }

    @Override
    public Node view() { return this; }

    String path() { return path; }

    void refresh() {
        if (disposed || editing) return;
        int request = ++generation;
        if (snapshot == null) status.setText("读取中");
        CompletableFuture.supplyAsync(this::load).whenCompleteAsync((loaded, error) -> {
            if (disposed || request != generation || editing) return;
            if (error != null) {
                snapshot = null;
                editRequested = false;
                status.setText("读取失败");
                setCenter(new Label(error.getCause().getMessage()));
                updateButtons();
                return;
            }
            if (loaded.equals(snapshot)) return;
            snapshot = loaded;
            if (editRequested) beginEditing();
            else showDocument();
        }, Platform::runLater);
    }

    private Snapshot load() {
        // 先取版本再读正文，读取期间的外部变动也会在保存时被检测到。
        Instant modified = version().lastModified();
        String raw = files.readTextFile(workspace, path);
        return new Snapshot(raw, reading == null ? null : reading.markdown(raw), modified);
    }

    private WorkspaceFileEntry version() {
        return files.listFiles(workspace, path, false).stream()
                .filter(entry -> entry.relativePath().equals(path)).findFirst()
                .orElseThrow(() -> new SprigException("文件已删除或不可访问：" + path));
    }

    private void showDocument() {
        editing = false;
        editBase = null;
        text.setEditable(false);
        status.setText("");
        if (reading == null) {
            text.setText(snapshot.text());
            text.positionCaret(0);
            setCenter(text);
        } else {
            reading.showHtml(snapshot.html(), false);
            setCenter(reading);
        }
        updateButtons();
    }

    void edit() {
        if (disposed || editing) return;
        pin.run();
        if (snapshot == null) {
            editRequested = true;
            return;
        }
        beginEditing();
    }

    private void beginEditing() {
        editRequested = false;
        generation++;
        text.setText(snapshot.text());
        editBase = text.getText();
        text.setEditable(true);
        editing = true;
        setCenter(text);
        updateDirty();
        updateButtons();
        text.requestFocus();
    }

    private void updateButtons() {
        editButton.setDisable(snapshot == null);
        for (Button button : new Button[]{saveButton, cancelButton, editButton, reloadButton}) {
            boolean visible = editing == (button == saveButton || button == cancelButton);
            button.setVisible(visible);
            button.setManaged(visible);
        }
    }

    private boolean dirty() {
        return editing && !text.getText().equals(editBase);
    }

    private void updateDirty() {
        if (!editing) return;
        boolean changed = dirty();
        status.setText(changed ? "未保存" : "编辑中");
        saveButton.setDisable(!changed);
    }

    private void cancel() {
        if (!dirty() || confirmDiscard()) {
            showDocument();
            refresh();
        }
    }

    private boolean confirmDiscard() {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, path, ButtonType.OK, ButtonType.CANCEL);
        alert.setHeaderText("放弃未保存的修改？");
        themes.styleDialog(alert);
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    @Override
    public boolean canClose() {
        if (!dirty()) return true;
        ButtonType save = new ButtonType("保存", ButtonBar.ButtonData.YES);
        ButtonType discard = new ButtonType("放弃", ButtonBar.ButtonData.NO);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, path, save, discard, ButtonType.CANCEL);
        alert.setHeaderText("保存对文件的修改？");
        themes.styleDialog(alert);
        ButtonType choice = alert.showAndWait().orElse(ButtonType.CANCEL);
        if (choice == discard) {
            showDocument();
            return true;
        }
        return choice == save && save();
    }

    private boolean save() {
        String current = text.getText();
        String content = snapshot.text().contains("\r\n") ? current.replace("\n", "\r\n") : current;
        Instant expected = snapshot.modified();
        // 关闭标签和退出窗口需要同步的保存结果，模态等待时仍保持 FX 线程处理事件。
        Dialog<ButtonType> progress = new Dialog<>();
        progress.setHeaderText("正在保存 " + path);
        progress.getDialogPane().setContent(new ProgressIndicator());
        progress.setOnCloseRequest(event -> {
            if (progress.getResult() == null) event.consume();
        });
        themes.styleDialog(progress);
        CompletableFuture<Snapshot> work = CompletableFuture.supplyAsync(() -> {
            String html = reading == null ? null : reading.markdown(content);
            version();
            Instant modified = files.writeTextFile(workspace, path, content, expected).lastModified();
            return new Snapshot(content, html, modified);
        });
        work.whenCompleteAsync((entry, error) -> progress.setResult(ButtonType.OK), Platform::runLater);
        progress.showAndWait();
        try {
            snapshot = work.join();
        } catch (CompletionException failure) {
            Alert alert = new Alert(Alert.AlertType.ERROR, failure.getCause().getMessage());
            alert.setHeaderText("未能保存，编辑内容已保留");
            themes.styleDialog(alert);
            alert.showAndWait();
            return false;
        }
        showDocument();
        refreshFiles.run();
        return true;
    }

    @Override
    public void find(String query) {
        if (query == null || query.isEmpty()) return;
        if (!editing && reading != null) {
            reading.find(query);
            return;
        }
        String body = text.getText();
        int index = body.indexOf(query, text.getSelection().getEnd());
        if (index < 0) index = body.indexOf(query);
        if (index >= 0) {
            text.requestFocus();
            text.selectRange(index, index + query.length());
        }
    }

    @Override
    public void dispose() {
        disposed = true;
        if (reading != null) reading.dispose();
    }
}
