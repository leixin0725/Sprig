package com.sprig.ui;

import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceFileService.WorkspaceFileEntry;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 文件树以工作区相对路径定位文档，导航选择与刷新列表互不触发。 */
public final class WorkspaceFilesPanel extends BorderPane {
    private final WorkspaceFileService files;
    private final ThemeManager themes;
    private final BiConsumer<String, Boolean> open;
    private final Consumer<String> edit;
    private final Consumer<String> deleted;
    private final Consumer<String> side;
    private Predicate<String> canDelete = path -> true;
    private final TreeView<String> tree = new TreeView<>();
    private final Map<String, TreeItem<String>> items = new HashMap<>();
    private final Map<String, String> nodeTitles = new HashMap<>();
    private final Map<String, WorkspaceFileEntry> byPath = new HashMap<>();
    private final Button editButton = Icons.button("pencil", "编辑", this::editSelected);
    private final Button deleteButton = Icons.button("trash-2", "删除文件", () -> selected(this::delete));
    private List<WorkspaceFileEntry> entries = List.of();
    private String workspace;
    private String selectedPath;
    private int revision;

    WorkspaceFilesPanel(WorkspaceFileService files, ThemeManager theme, BiConsumer<String, Boolean> open,
                        Consumer<String> edit, Consumer<String> deleted, Consumer<String> side) {
        this.files = files;
        this.themes = theme;
        this.open = open;
        this.edit = edit;
        this.deleted = deleted;
        this.side = side;
        initLayout();
    }

    private void initLayout() {
        setMinSize(0, 0);
        HBox header = new HBox(2, Icons.button("file-up", "导入文本文件", this::importFile),
                Icons.button("clipboard-paste", "粘贴建档", this::paste), editButton, deleteButton,
                Icons.button("refresh-cw", "刷新文件列表", this::refresh));
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("panel-header");
        deleteButton.getStyleClass().add("danger");
        tree.setShowRoot(false);
        tree.setFixedCellSize(24);
        tree.setCellFactory(view -> new FileCell());
        tree.getSelectionModel().selectedItemProperty().addListener((o, old, item) -> updateButtons(item));
        tree.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) selected(path -> open.accept(path, true));
        });
        updateButtons(null);
        setTop(header);
        setCenter(tree);
    }

    void setCanDelete(Predicate<String> guard) { canDelete = guard; }

    List<WorkspaceFileEntry> entries() { return entries; }

    void setNodeTitles(Iterable<com.sprig.domain.TopicNode> nodes) {
        nodeTitles.clear();
        nodes.forEach(n -> nodeTitles.put(n.dirRelativePath(), n.title()));
        tree.refresh();
    }

    void showWorkspace(String ws) {
        workspace = ws;
        selectedPath = null;
        items.clear();
        display(List.of());
        setDisable(ws == null);
        refresh();
    }

    void refresh() {
        String ws = workspace;
        int generation = ++revision;
        if (ws == null) return;
        CompletableFuture.supplyAsync(() -> files.listFiles(ws, null, false)).whenCompleteAsync((list, error) -> {
            if (generation != revision) return;
            if (error == null) display(list);
            else showError(error);
        }, Platform::runLater);
    }

    private void display(List<WorkspaceFileEntry> list) {
        entries = List.copyOf(list);
        Map<String, TreeItem<String>> old = new HashMap<>(items);
        items.clear();
        byPath.clear();
        TreeItem<String> root = new TreeItem<>("");
        root.setExpanded(true);
        items.put("", root);
        for (WorkspaceFileEntry entry : list) {
            byPath.put(entry.relativePath(), entry);
            TreeItem<String> parent = root;
            for (String name : entry.relativePath().split("/")) {
                String path = parent == root ? name : parent.getValue() + "/" + name;
                TreeItem<String> child = items.get(path);
                if (child == null) {
                    child = new TreeItem<>(path);
                    child.setExpanded(!old.containsKey(path) || old.get(path).isExpanded());
                    parent.getChildren().add(child);
                    items.put(path, child);
                }
                parent = child;
            }
        }
        tree.setRoot(root);
        select(selectedPath);
    }

    void select(String path) {
        selectedPath = path;
        TreeItem<String> item = items.get(path);
        if (item == null) {
            tree.getSelectionModel().clearSelection();
            return;
        }
        if (tree.getSelectionModel().getSelectedItem() == item) return;
        for (var parent = item.getParent(); parent != null; parent = parent.getParent()) {
            parent.setExpanded(true);
        }
        tree.getSelectionModel().select(item);
        tree.scrollTo(tree.getRow(item));
    }

    private void updateButtons(TreeItem<String> item) {
        if (item != null) selectedPath = item.getValue();
        WorkspaceFileEntry file = item == null ? null : byPath.get(item.getValue());
        editButton.setDisable(file == null);
        deleteButton.setDisable(file == null || file.cognitionFile());
    }

    private void editSelected() { selected(edit); }

    private void selected(Consumer<String> action) {
        TreeItem<String> item = tree.getSelectionModel().getSelectedItem();
        if (item != null && byPath.containsKey(item.getValue())) action.accept(item.getValue());
    }

    private final class FileCell extends TreeCell<String> {
        FileCell() {
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && byPath.containsKey(getItem())) {
                    open.accept(getItem(), event.getClickCount() > 1);
                }
            });
        }

        @Override
        protected void updateItem(String path, boolean empty) {
            super.updateItem(path, empty);
            setContextMenu(null);
            setTooltip(null);
            setGraphic(null);
            setText(null);
            if (empty || path == null) return;
            WorkspaceFileEntry file = byPath.get(path);
            setText(nodeTitles.getOrDefault(path, path.substring(path.lastIndexOf('/') + 1)));
            setTooltip(new Tooltip(path));
            setGraphic(Icons.glyph(file == null ? "folder" : file.cognitionFile() ? "brain" : "file-text"));
            if (file != null) setContextMenu(fileMenu(file));
        }
    }

    private ContextMenu fileMenu(WorkspaceFileEntry file) {
        String path = file.relativePath();
        MenuItem remove = Workbench.item("删除文件", () -> delete(path));
        remove.setDisable(file.cognitionFile());
        remove.getStyleClass().add("danger");
        return new ContextMenu(Workbench.item("打开", () -> open.accept(path, true)),
                Workbench.item("在侧边打开", () -> side.accept(path)),
                Workbench.item("编辑", () -> edit.accept(path)), remove);
    }

    private void importFile() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("导入文本资料");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("UTF-8 文本文件", "*.txt", "*.md"));
        File file = chooser.showOpenDialog(getScene().getWindow());
        if (file == null || !canWrite("files/" + file.getName())) return;
        String ws = workspace;
        mutate(ws, () -> files.importFile(ws, "files", file.toPath()), entry -> select(entry.relativePath()));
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
        VBox box = new VBox(8, new Label("文件名（.md 或 .txt）"), name, new Label("正文"), body);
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
        boolean exists = byPath.keySet().stream().anyMatch(path::equalsIgnoreCase);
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
            files.deleteTextFile(ws, path);
            return path;
        }, deleted);
    }

    private <T> void mutate(String ws, Supplier<T> operation, Consumer<T> success) {
        setDisable(true);
        CompletableFuture.supplyAsync(operation).whenCompleteAsync((result, error) -> {
            if (!ws.equals(workspace)) return;
            setDisable(false);
            if (error != null) {
                showError(error);
                return;
            }
            success.accept(result);
            refresh();
        }, Platform::runLater);
    }

    private void showError(Throwable error) {
        Alert alert = new Alert(Alert.AlertType.ERROR, error.getCause().getMessage());
        alert.setHeaderText("工作区文件操作失败");
        themes.styleDialog(alert);
        alert.showAndWait();
    }
}
