package com.sprig.ui;

import com.sprig.application.ChatService;
import com.sprig.application.ReferenceService;
import com.sprig.application.SettingsService;
import com.sprig.application.SprigException;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.application.WorkspaceService;
import com.sprig.domain.AppSettings;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.TopicNode;
import com.sprig.domain.Workspace;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.util.StringConverter;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 主窗口容器：左侧话题树与工作区管理，右侧根据当前节点动态切换单栏或父子双栏。
 */
public final class MainWindow extends BorderPane {

    private final WorkspaceService workspaceService;
    private final TopicTreeService topicTreeService;
    private final SettingsService settingsService;
    private final ThemeManager themeManager;
    private final String modeLabel;
    private final TopicTreePanel topicTreePanel = new TopicTreePanel();
    private final WorkspaceFilesPanel filesPanel;
    private final SplitPane leftSidebar = new SplitPane();
    private final ChatView parentChatView;
    private final ChatView childChatView;
    private final SplitPane chatSplitPane = new SplitPane();
    private final SplitPane mainSplitPane = new SplitPane();

    private final ComboBox<Workspace> workspaceSelector = new ComboBox<>();
    private final Button btnNewWorkspace = new Button("+ 新建工作区");
    private final Button btnSettings = new Button("⚙ 设置");
    private final Label lblModeBadge = new Label();

    private Workspace currentWorkspace;
    private Map<String, TopicNode> nodeById = Map.of();

    public MainWindow(
            WorkspaceService workspaceService,
            TopicTreeService topicTreeService,
            WorkspaceFileService fileService,
            ReferenceService referenceService,
            ChatService chatService,
            SettingsService settingsService,
            ThemeManager themeManager,
            String modeLabel) {
        this.workspaceService = Objects.requireNonNull(workspaceService, "workspaceService must not be null");
        this.topicTreeService = Objects.requireNonNull(topicTreeService, "topicTreeService must not be null");
        this.settingsService = Objects.requireNonNull(settingsService, "settingsService must not be null");
        this.themeManager = Objects.requireNonNull(themeManager, "themeManager must not be null");
        this.modeLabel = modeLabel == null ? "" : modeLabel;
        this.filesPanel = new WorkspaceFilesPanel(Objects.requireNonNull(fileService, "fileService must not be null"));
        this.filesPanel.setThemeManager(this.themeManager);
        Objects.requireNonNull(referenceService, "referenceService must not be null");
        Objects.requireNonNull(chatService, "chatService must not be null");
        MarkdownRenderService renderService = new MarkdownRenderService();
        this.parentChatView = new ChatView(chatService, renderService);
        this.childChatView = new ChatView(chatService, renderService);
        this.parentChatView.configureContextServices(referenceService, fileService, topicTreeService);
        this.childChatView.configureContextServices(referenceService, fileService, topicTreeService);
        this.parentChatView.setThemeManager(this.themeManager);
        this.childChatView.setThemeManager(this.themeManager);
        this.themeManager.addMarkdownThemeListener(this.parentChatView::setTheme);
        this.themeManager.addMarkdownThemeListener(this.childChatView::setTheme);
        updateModeBadge(this.settingsService.getSettings());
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

        lblModeBadge.getStyleClass().add("mode-badge");
        HBox right = new HBox(10, lblModeBadge, btnSettings);
        right.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(left, Priority.ALWAYS);

        HBox topBar = new HBox(12, left, right);
        topBar.setPadding(new Insets(8, 12, 8, 12));
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.getStyleClass().add("top-bar");

        leftSidebar.setOrientation(Orientation.VERTICAL);
        leftSidebar.getItems().setAll(topicTreePanel, filesPanel);
        leftSidebar.setDividerPositions(0.52);

        chatSplitPane.getItems().setAll(childChatView);
        mainSplitPane.getItems().setAll(leftSidebar, chatSplitPane);
        mainSplitPane.setDividerPositions(0.24);

        setTop(topBar);
        setCenter(mainSplitPane);
    }

    private void bindEvents() {
        workspaceSelector.valueProperty().addListener((obs, oldWs, newWs) -> {
            if (newWs != null && (oldWs == null || !oldWs.id().equals(newWs.id()))) {
                openWorkspace(newWs, null);
            }
        });
        btnNewWorkspace.setOnAction(e -> promptNewWorkspace());
        btnSettings.setOnAction(e -> openSettingsDialog());

        topicTreePanel.setOnNodeSelected(this::displayNodeAndParent);
        topicTreePanel.setOnCreateChild(this::promptCreateChildNode);
        topicTreePanel.setOnToggleArchive(this::toggleArchiveNode);
        topicTreePanel.setOnDeleteNode(this::confirmDeleteNode);

        ChatView.ForkHandler forkHandler = this::handleForkRequest;
        parentChatView.setForkHandler(forkHandler);
        childChatView.setForkHandler(forkHandler);

        ChatView.BranchSuggestionHandler suggestionHandler = this::handleAcceptSuggestion;
        parentChatView.setSuggestionHandler(suggestionHandler);
        childChatView.setSuggestionHandler(suggestionHandler);

        parentChatView.setOnTurnFinishedCallback(filesPanel::refresh);
        childChatView.setOnTurnFinishedCallback(filesPanel::refresh);
    }

    private void loadInitialWorkspace() {
        Workspace current = workspaceService.openOrCreateDefaultWorkspace();
        refreshWorkspaceList(current.id());
        openWorkspace(current, null);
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

    private void openWorkspace(Workspace workspace, String selectNodeId) {
        try {
            this.currentWorkspace = workspace;
            TopicNode root = workspaceService.getOrEnsureRootNode(workspace);
            String targetId = selectNodeId != null ? selectNodeId : root.id();
            filesPanel.showWorkspace(workspace.id());
            refreshTree(targetId);
        } catch (SprigException ex) {
            showError("打开工作区失败", ex.getMessage());
        }
    }

    private void handleAcceptSuggestion(BranchSuggestion suggestion) {
        if (currentWorkspace == null || suggestion == null) {
            return;
        }
        try {
            TopicNode created = topicTreeService.createChildNode(
                    currentWorkspace.id(), suggestion.parentNodeId(), suggestion.title());
            filesPanel.refresh();
            refreshTree(created.id());
        } catch (SprigException ex) {
            showError("采纳分支建议失败", ex.getMessage());
        }
    }

    private void refreshTree(String selectNodeId) {
        if (currentWorkspace == null) {
            return;
        }
        List<TopicNode> nodes = topicTreeService.listAllNodes(currentWorkspace.id());
        this.nodeById = nodes.stream().collect(Collectors.toMap(TopicNode::id, n -> n));
        topicTreePanel.setNodes(nodes, selectNodeId);
        TopicNode selected = topicTreePanel.getSelectedNode();
        displayNodeAndParent(selected);
    }

    private void displayNodeAndParent(TopicNode selected) {
        if (currentWorkspace == null || selected == null) {
            chatSplitPane.getItems().setAll(childChatView);
            childChatView.showNode(null, null);
            parentChatView.showNode(null, null);
            return;
        }
        TopicNode parent = selected.parentId() != null ? nodeById.get(selected.parentId()) : null;
        if (parent != null) {
            parentChatView.showNode(currentWorkspace.id(), parent);
            childChatView.showNode(currentWorkspace.id(), selected);
            if (chatSplitPane.getItems().size() != 2) {
                chatSplitPane.getItems().setAll(parentChatView, childChatView);
                chatSplitPane.setDividerPositions(0.45);
            }
        } else {
            parentChatView.showNode(null, null);
            childChatView.showNode(currentWorkspace.id(), selected);
            if (chatSplitPane.getItems().size() != 1) {
                chatSplitPane.getItems().setAll(childChatView);
            }
        }
    }

    private void promptNewWorkspace() {
        TextInputDialog dialog = new TextInputDialog();
        dialog.setTitle("新建工作区");
        dialog.setHeaderText("请输入新工作区名称");
        dialog.setContentText("名称:");
        themeManager.styleDialog(dialog);
        dialog.showAndWait().ifPresent(name -> {
            try {
                Workspace created = workspaceService.createWorkspace(name);
                refreshWorkspaceList(created.id());
                openWorkspace(created, null);
            } catch (SprigException ex) {
                showError("新建工作区失败", ex.getMessage());
            }
        });
    }

    private void promptCreateChildNode(TopicNode parent) {
        if (currentWorkspace == null) {
            return;
        }
        TextInputDialog dialog = new TextInputDialog("子话题");
        dialog.setTitle("创建分支话题");
        dialog.setHeaderText("在「" + parent.title() + "」下创建子话题");
        dialog.setContentText("分支标题:");
        themeManager.styleDialog(dialog);
        dialog.showAndWait().ifPresent(title -> {
            try {
                TopicNode created = topicTreeService.createChildNode(currentWorkspace.id(), parent.id(), title);
                refreshTree(created.id());
            } catch (SprigException ex) {
                showError("创建分支失败", ex.getMessage());
            }
        });
    }

    private void handleForkRequest(
            String sourceNodeId,
            String sourceUserMessageId,
            String newTitle,
            String newPrompt,
            String intent) {
        if (currentWorkspace == null) {
            return;
        }
        try {
            TopicNode forked = topicTreeService.forkFromUserMessage(
                    currentWorkspace.id(), sourceNodeId, sourceUserMessageId, newTitle, intent);
            refreshTree(forked.id());
            if (newPrompt != null && !newPrompt.isBlank()) {
                childChatView.sendExternalPrompt(newPrompt);
            }
        } catch (SprigException ex) {
            showError("改写建枝失败", ex.getMessage());
        }
    }

    private void toggleArchiveNode(TopicNode node) {
        if (currentWorkspace == null) {
            return;
        }
        try {
            if (node.archived()) {
                topicTreeService.unarchiveNode(currentWorkspace.id(), node.id());
            } else {
                topicTreeService.archiveSubtree(currentWorkspace.id(), node.id());
            }
            refreshTree(node.id());
        } catch (SprigException ex) {
            showError("更新归档状态失败", ex.getMessage());
        }
    }

    private void confirmDeleteNode(TopicNode node) {
        if (currentWorkspace == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle("确认删除节点");
        confirm.setHeaderText("确定删除「" + node.title() + "」及其所有子分支？");
        confirm.setContentText("此操作将同时清理关联的物理目录、认知文件和对话历史，不可恢复。");
        themeManager.styleDialog(confirm);
        confirm.showAndWait().ifPresent(btn -> {
            if (btn == ButtonType.OK) {
                try {
                    String fallbackId = node.parentId();
                    topicTreeService.deleteSubtree(currentWorkspace.id(), node.id());
                    refreshTree(fallbackId);
                } catch (SprigException ex) {
                    showError("删除节点失败", ex.getMessage());
                }
            }
        });
    }

    private void openSettingsDialog() {
        SettingsDialog dialog = new SettingsDialog(settingsService.getSettings(), themeManager);
        dialog.showAndWait().ifPresent(updated -> {
            try {
                settingsService.updateSettings(updated);
                themeManager.setTheme(updated.theme());
                updateModeBadge(updated);
            } catch (SprigException ex) {
                showError("保存设置失败", ex.getMessage());
            }
        });
    }

    private void updateModeBadge(AppSettings settings) {
        if (settings == null || modeLabel.contains("预览")) {
            lblModeBadge.setText(modeLabel);
            return;
        }
        lblModeBadge.setText(modeLabel + " · " + settings.provider().displayName()
                + " (" + settings.effectiveModelId() + ")");
    }

    private void showError(String title, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        themeManager.styleDialog(alert);
        alert.showAndWait();
    }
}
