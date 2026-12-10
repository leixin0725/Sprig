package com.sprig.ui;

import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceFileService;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;

import java.io.File;
import java.util.List;
import java.util.Objects;

/**
 * 左侧工作区文件管理面板：浏览、导入、粘贴建档、编辑（含 cognition.md）与删除普通文件。
 */
public final class WorkspaceFilesPanel extends BorderPane {

    private final WorkspaceFileService fileService;
    private final ListView<WorkspaceFileService.WorkspaceFileEntry> listView = new ListView<>();
    private final Button btnImport = new Button("导入");
    private final Button btnPasteNew = new Button("+ 粘贴建档");
    private final Button btnEdit = new Button("编辑");
    private final Button btnDelete = new Button("删除");

    private String currentWorkspaceId;
    private ThemeManager themeManager;

    public WorkspaceFilesPanel(WorkspaceFileService fileService) {
        this.fileService = Objects.requireNonNull(fileService, "fileService must not be null");
        initLayout();
        bindEvents();
    }

    public void setThemeManager(ThemeManager themeManager) {
        this.themeManager = themeManager;
    }

    private void initLayout() {
        Label title = new Label("工作区文件");
        title.getStyleClass().add("section-title");

        HBox actions = new HBox(4, btnImport, btnPasteNew, btnEdit, btnDelete);
        actions.setAlignment(Pos.CENTER_RIGHT);

        HBox header = new HBox(6, title, actions);
        HBox.setHgrow(title, Priority.ALWAYS);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(6, 8, 6, 8));
        header.getStyleClass().add("panel-header");

        listView.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(WorkspaceFileService.WorkspaceFileEntry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    String prefix = item.cognitionFile() ? "[认知] " : "";
                    setText(prefix + item.relativePath());
                }
            }
        });

        setTop(header);
        setCenter(listView);
        updateButtons(null);
    }

    private void bindEvents() {
        listView.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> updateButtons(newVal));
        listView.setOnMouseClicked(e -> {
            if (e.getClickCount() == 2) {
                WorkspaceFileService.WorkspaceFileEntry selected = listView.getSelectionModel().getSelectedItem();
                if (selected != null) {
                    openEditor(selected);
                }
            }
        });
        btnImport.setOnAction(e -> importExternalFile());
        btnPasteNew.setOnAction(e -> openPasteCreateDialog());
        btnEdit.setOnAction(e -> {
            WorkspaceFileService.WorkspaceFileEntry selected = listView.getSelectionModel().getSelectedItem();
            if (selected != null) {
                openEditor(selected);
            }
        });
        btnDelete.setOnAction(e -> deleteSelectedFile());
    }

    public void showWorkspace(String workspaceId) {
        this.currentWorkspaceId = workspaceId;
        refresh();
    }

    public void refresh() {
        if (currentWorkspaceId == null) {
            listView.getItems().clear();
            updateButtons(null);
            return;
        }
        List<WorkspaceFileService.WorkspaceFileEntry> entries = fileService.listFiles(currentWorkspaceId, null, false);
        listView.getItems().setAll(entries);
        updateButtons(listView.getSelectionModel().getSelectedItem());
    }

    public WorkspaceFileService.WorkspaceFileEntry getSelectedFile() {
        return listView.getSelectionModel().getSelectedItem();
    }

    private void importExternalFile() {
        if (currentWorkspaceId == null) {
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("导入文本资料 (.txt / .md)");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("UTF-8 文本文件", "*.txt", "*.md"));
        File file = chooser.showOpenDialog(getScene() != null ? getScene().getWindow() : null);
        if (file == null) {
            return;
        }
        try {
            fileService.importFile(currentWorkspaceId, "files", file.toPath());
            refresh();
        } catch (SprigException ex) {
            showError("导入失败", ex.getMessage());
        }
    }

    private void openPasteCreateDialog() {
        if (currentWorkspaceId == null) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("粘贴文本形成资料");
        dialog.setHeaderText("将在工作区 files/ 目录下创建 UTF-8 文件");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (themeManager != null) {
            themeManager.styleDialog(dialog);
        }

        TextField txtName = new TextField("notes.md");
        TextArea txtContent = new TextArea();
        txtContent.setWrapText(true);
        txtContent.setPrefRowCount(10);

        VBox box = new VBox(8, new Label("文件名 (.md / .txt):"), txtName, new Label("正文内容:"), txtContent);
        box.setPadding(new Insets(10));
        box.setPrefWidth(480);
        dialog.getDialogPane().setContent(box);

        dialog.showAndWait().ifPresent(btn -> {
            if (btn == ButtonType.OK) {
                try {
                    String name = txtName.getText().trim();
                    String rel = name.startsWith("files/") ? name : "files/" + name;
                    fileService.writeTextFile(currentWorkspaceId, rel, txtContent.getText(), null);
                    refresh();
                } catch (SprigException ex) {
                    showError("创建文件失败", ex.getMessage());
                }
            }
        });
    }

    private void openEditor(WorkspaceFileService.WorkspaceFileEntry entry) {
        if (currentWorkspaceId == null) {
            return;
        }
        String content;
        try {
            content = fileService.readTextFile(currentWorkspaceId, entry.relativePath());
        } catch (SprigException ex) {
            showError("读取失败", ex.getMessage());
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("编辑文件: " + entry.relativePath());
        dialog.setHeaderText(entry.cognitionFile() ? "节点认知文件（支持自由格式 Markdown，不可单独删除）" : entry.relativePath());
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (themeManager != null) {
            themeManager.styleDialog(dialog);
        }

        TextArea editor = new TextArea(content);
        editor.setWrapText(true);
        editor.setPrefRowCount(16);
        editor.setPrefColumnCount(56);
        dialog.getDialogPane().setContent(editor);

        dialog.showAndWait().ifPresent(btn -> {
            if (btn == ButtonType.OK) {
                try {
                    fileService.writeTextFile(currentWorkspaceId, entry.relativePath(), editor.getText(), entry.lastModified());
                    refresh();
                } catch (SprigException ex) {
                    showError("保存失败", ex.getMessage());
                }
            }
        });
    }

    private void deleteSelectedFile() {
        WorkspaceFileService.WorkspaceFileEntry selected = listView.getSelectionModel().getSelectedItem();
        if (currentWorkspaceId == null || selected == null) {
            return;
        }
        try {
            fileService.deleteTextFile(currentWorkspaceId, selected.relativePath());
            refresh();
        } catch (SprigException ex) {
            showError("删除受限", ex.getMessage());
        }
    }

    private void updateButtons(WorkspaceFileService.WorkspaceFileEntry selected) {
        boolean hasWs = currentWorkspaceId != null;
        btnImport.setDisable(!hasWs);
        btnPasteNew.setDisable(!hasWs);
        btnEdit.setDisable(selected == null);
        btnDelete.setDisable(selected == null || selected.cognitionFile());
    }

    private void showError(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        if (themeManager != null) {
            themeManager.styleDialog(alert);
        }
        alert.showAndWait();
    }
}
