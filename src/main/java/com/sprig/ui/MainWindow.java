package com.sprig.ui;

import com.sprig.application.ChatService;
import com.sprig.application.SprigException;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.StringConverter;

import java.util.List;
import java.util.Objects;

/**
 * 主窗口容器：负责工作区新建与切换、主题切换及承载对话视图。
 */
public final class MainWindow extends BorderPane {

    private final WorkspaceService workspaceService;
    private final ChatView chatView;
    private final ComboBox<Workspace> workspaceSelector = new ComboBox<>();
    private final Button btnNewWorkspace = new Button("+ 新建工作区");
    private final ToggleButton btnDarkTheme = new ToggleButton("深色主题");
    private final Label lblModeBadge = new Label();

    public MainWindow(WorkspaceService workspaceService, ChatService chatService, String modeLabel) {
        this.workspaceService = Objects.requireNonNull(workspaceService, "workspaceService must not be null");
        Objects.requireNonNull(chatService, "chatService must not be null");
        this.chatView = new ChatView(chatService, new MarkdownRenderService());
        this.lblModeBadge.setText(modeLabel == null ? "" : modeLabel);
        initLayout();
        bindEvents();
        loadInitialWorkspace();
    }

    private void initLayout() {
        workspaceSelector.setConverter(new StringConverter<>() {
            @Override
            public String toString(Workspace ws) {
                return ws == null ? "" : ws.name();
            }

            @Override
            public Workspace fromString(String s) {
                return null;
            }
        });
        workspaceSelector.setPrefWidth(220);

        HBox left = new HBox(8, new Label("工作区:"), workspaceSelector, btnNewWorkspace);
        left.setAlignment(Pos.CENTER_LEFT);

        HBox right = new HBox(10, lblModeBadge, btnDarkTheme);
        right.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(left, Priority.ALWAYS);

        HBox topBar = new HBox(12, left, right);
        topBar.setPadding(new Insets(8, 12, 8, 12));
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.setStyle("-fx-border-color: rgba(128,128,128,0.25); -fx-border-width: 0 0 1 0;");

        setTop(topBar);
        setCenter(chatView);
    }

    private void bindEvents() {
        workspaceSelector.valueProperty().addListener((obs, oldWs, newWs) -> {
            if (newWs != null && (oldWs == null || !oldWs.id().equals(newWs.id()))) {
                openWorkspace(newWs);
            }
        });
        btnNewWorkspace.setOnAction(e -> promptNewWorkspace());
        btnDarkTheme.setOnAction(e -> {
            boolean dark = btnDarkTheme.isSelected();
            chatView.setTheme(dark ? MarkdownRenderService.Theme.DARK : MarkdownRenderService.Theme.LIGHT);
            btnDarkTheme.setText(dark ? "浅色主题" : "深色主题");
        });
    }

    private void loadInitialWorkspace() {
        Workspace current = workspaceService.openOrCreateDefaultWorkspace();
        refreshWorkspaceList(current.id());
        openWorkspace(current);
    }

    private void refreshWorkspaceList(String selectedWorkspaceId) {
        List<Workspace> all = workspaceService.listWorkspaces();
        workspaceSelector.getItems().setAll(all);
        for (Workspace ws : all) {
            if (ws.id().equals(selectedWorkspaceId)) {
                workspaceSelector.setValue(ws);
                break;
            }
        }
    }

    private void openWorkspace(Workspace workspace) {
        try {
            TopicNode root = workspaceService.getOrEnsureRootNode(workspace);
            chatView.showNode(workspace.id(), root);
        } catch (SprigException ex) {
            showError("打开工作区失败", ex.getMessage());
        }
    }

    private void promptNewWorkspace() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle("新建工作区");
        dialog.setHeaderText("请输入新工作区名称");
        dialog.setContentText("名称:");
        dialog.showAndWait().ifPresent(name -> {
            try {
                Workspace created = workspaceService.createWorkspace(name);
                refreshWorkspaceList(created.id());
                openWorkspace(created);
            } catch (SprigException ex) {
                showError("新建工作区失败", ex.getMessage());
            }
        });
    }

    private static void showError(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        alert.showAndWait();
    }
}
