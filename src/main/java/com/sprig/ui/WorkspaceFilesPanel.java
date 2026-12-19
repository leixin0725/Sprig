package com.sprig.ui;

import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 全局文件按名称平铺，所有操作仍使用完整的工作区相对路径。 */
public final class WorkspaceFilesPanel extends BorderPane {
    private final MainWindow w;
    private final WorkspaceFileService files;
    private final ThemeManager themes;
    private final ListView<WorkspaceFileEntry> list = new ListView<>();
    private final Map<String, Integer> counts = new HashMap<>();
    private Predicate<String> canDelete = path -> true;
    private String workspace;
    private String selectedPath;

    WorkspaceFilesPanel(MainWindow window) {
        w = window;
        files = w.files;
        themes = w.themeManager;
        setMinSize(0, 0);
        list.getStyleClass().add("global-files");
        list.setFixedCellSize(28);
        list.setCellFactory(view -> new FileCell());
        list.setOnKeyPressed(event -> {
            var selected = list.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && selected != null) w.openPath(selected.relativePath(), true);
        });
        Hyperlink empty = new Hyperlink("拖入文件或点击上传");
        empty.setOnAction(e -> upload());
        list.setPlaceholder(empty);
        setCenter(list);
        FileTransfer.install(w, this, null, this::selectEntry);
    }

    Button addButton() {
        var button = Icons.button("plus", "添加工作区文件");
        var menu = new ContextMenu(Workbench.item("上传文件", this::upload), Workbench.item("粘贴建档", this::paste));
        button.setOnAction(e -> menu.show(button, javafx.geometry.Side.BOTTOM, 0, 0));
        return button;
    }

    private void upload() { FileTransfer.choose(w, this::selectEntry); }
    private void selectEntry(WorkspaceFileEntry entry) { select(entry.relativePath()); }
    void setCanDelete(Predicate<String> guard) { canDelete = guard; }

    void showWorkspace(String ws) {
        workspace = ws;
        selectedPath = null;
        setDisable(false);
    }

    void display(List<WorkspaceFileEntry> entries) {
        counts.clear();
        entries.forEach(entry -> counts.merge(entry.name(), 1, Integer::sum));
        list.getItems().setAll(entries);
        list.refresh();
        select(selectedPath);
    }

    void select(String path) {
        selectedPath = path;
        list.getSelectionModel().clearSelection();
        if (path == null || !path.startsWith("files/")) return;
        var entry = w.catalog.find(path);
        if (entry != null) {
            list.getSelectionModel().select(entry);
            list.scrollTo(entry);
        }
    }

    private final class FileCell extends ListCell<WorkspaceFileEntry> {
        FileCell() {
            prefWidthProperty().bind(list.widthProperty().subtract(20));
            setOnMouseClicked(event -> {
                if (event.getButton() != MouseButton.PRIMARY || getItem() == null || !event.isStillSincePress()) return;
                String path = getItem().relativePath();
                if (FilePresentation.text(path)) w.openPath(path, event.getClickCount() > 1);
                else if (event.getClickCount() == 1) w.openPath(path, true);
            });
            FileTransfer.source(w, this, this::getItem);
        }

        @Override
        protected void updateItem(WorkspaceFileEntry file, boolean empty) {
            super.updateItem(file, empty);
            setContextMenu(null);
            setTooltip(null);
            setGraphic(null);
            setText(null);
            if (empty || file == null) return;
            setText(counts.getOrDefault(file.name(), 0) > 1 ? file.relativePath().substring(6) : file.name());
            setTooltip(new Tooltip(FilePresentation.tooltip(file)));
            setGraphic(Icons.glyph(file.cognitionFile() ? "brain" : FilePresentation.icon(file.relativePath())));
            setContextMenu(fileMenu(file, false));
        }
    }

    ContextMenu fileMenu(WorkspaceFileEntry file, boolean source) {
        String path = file.relativePath();
        var menu = new ContextMenu();
        if (source) {
            menu.getItems().addAll(
                    Workbench.item("打开（默认应用）", () -> w.openExternal(path)),
                    Workbench.item("复制路径", () -> MainWindow.copyText(path)),
                    Workbench.item("复制位置", () -> MainWindow.copyText(w.absoluteFilePath(path))));
            return menu;
        }
        if (file.editableText()) {
            menu.getItems().addAll(
                    Workbench.item("打开", () -> w.openPath(path, true)),
                    Workbench.item("在侧边打开", () -> w.bench.open(w.file(path), true, true)),
                    Workbench.item("编辑", () -> w.editFile(path)),
                    Workbench.item("打开（默认应用）", () -> w.openExternal(path)),
                    Workbench.item("复制路径", () -> MainWindow.copyText(path)),
                    Workbench.item("复制位置", () -> MainWindow.copyText(w.absoluteFilePath(path))));
        } else {
            menu.getItems().addAll(
                    Workbench.item("打开（默认应用）", () -> w.openExternal(path)),
                    Workbench.item("复制路径", () -> MainWindow.copyText(path)),
                    Workbench.item("复制位置", () -> MainWindow.copyText(w.absoluteFilePath(path))));
        }
        if (!file.cognitionFile()) {
            MenuItem remove = Workbench.item("删除文件", () -> delete(path));
            remove.getStyleClass().add("danger");
            menu.getItems().addAll(Workbench.item("重命名", () -> rename(file)),
                    Workbench.item("移动到…", () -> move(file)), remove);
        }
        return menu;
    }

    private void rename(WorkspaceFileEntry file) {
        w.dialogs.prompt("重命名文件", file.name()).ifPresent(name -> {
            if (name.isBlank() || name.contains("/") || name.contains("\\") || name.contains(":")) {
                w.tasks.error(new IllegalArgumentException("请输入不含路径的文件名"));
                return;
            }
            String from = file.relativePath();
            w.moveFile(from, from.substring(0, from.lastIndexOf('/') + 1) + name.trim());
        });
    }

    private void move(WorkspaceFileEntry file) {
        Map<String, String> targets = new java.util.LinkedHashMap<>();
        targets.put("工作区文件", "files");
        w.nodes.values().stream().filter(n -> !n.archived()).forEach(n ->
                targets.put(n.title() + " · " + n.id(), n.dirRelativePath()));
        targets.values().removeIf(dir -> file.relativePath().equals(dir + "/" + file.name()));
        if (targets.isEmpty()) return;
        var dialog = new ChoiceDialog<>(targets.keySet().iterator().next(), targets.keySet());
        dialog.setTitle("移动文件");
        dialog.setHeaderText("将 " + file.name() + " 移动到");
        themes.styleDialog(dialog);
        dialog.showAndWait().ifPresent(label -> w.moveFile(file.relativePath(), targets.get(label) + "/" + file.name()));
    }

    private void paste() {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("粘贴建档");
        dialog.setHeaderText("在工作区 files/ 目录下创建 UTF-8 文件");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        TextField name = new TextField("notes.md");
        TextArea body = new TextArea();
        body.setWrapText(true);
        body.setPrefRowCount(10);
        VBox box = new VBox(8, new Label("文件名（含扩展名）"), name, new Label("正文"), body);
        box.setPadding(new Insets(10));
        box.setPrefWidth(480);
        dialog.getDialogPane().setContent(box);
        themes.styleDialog(dialog);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        String ws = workspace;
        String path = name.getText().trim().replace('\\', '/');
        String target = path.startsWith("files/") ? path : "files/" + path;
        if (target.contains("/../") || target.contains("/./") || target.contains("//")) {
            Alert alert = new Alert(Alert.AlertType.ERROR, "请填写 files/ 下的文件名或相对路径");
            themes.styleDialog(alert);
            alert.showAndWait();
            return;
        }
        String content = body.getText();
        if (canWrite(target)) {
            mutate(ws, () -> files.writeTextFile(ws, target, content, null), entry -> select(entry.relativePath()));
        }
    }

    boolean canWrite(String path) {
        boolean exists = w.catalog.entries().stream().map(WorkspaceFileEntry::relativePath).anyMatch(path::equalsIgnoreCase);
        return !exists || confirm("覆盖已有文件？", path);
    }

    private boolean confirm(String title, String path) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, path, ButtonType.OK, ButtonType.CANCEL);
        alert.setHeaderText(title);
        themes.styleDialog(alert);
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    private void delete(String path) {
        if (!confirm("永久删除此文件？", path) || !canDelete.test(path)) return;
        String ws = workspace;
        mutate(ws, () -> {
            files.deleteManagedFile(ws, path);
            return path;
        }, removed -> w.bench.close(w.file(removed)));
    }

    private <T> void mutate(String ws, Supplier<T> operation, Consumer<T> success) {
        setDisable(true);
        w.tasks.run(operation, result -> {
            if (!ws.equals(workspace)) return;
            setDisable(false);
            success.accept(result);
            w.catalog.refresh();
        }, error -> {
            if (!ws.equals(workspace)) return;
            setDisable(false);
            w.tasks.error(error);
        });
    }
}
