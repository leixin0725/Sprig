package com.sprig.ui;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.ModelClient;
import com.sprig.application.ReferenceService;
import com.sprig.application.SprigException;
import com.sprig.application.TopicTreeService;
import com.sprig.application.WorkspaceFileService;
import com.sprig.domain.BranchSuggestion;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ContextSourceReport;
import com.sprig.domain.MessageRole;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.RequestInspection;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;
import com.sprig.domain.TopicNode;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.util.StringConverter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 可复用的单节点对话面板（阶段 02 父子双栏直接复用两个实例）。
 */
public final class ChatView extends BorderPane implements ChatStreamListener {

    @FunctionalInterface
    public interface ForkHandler {
        void onForkRequested(String sourceNodeId, String sourceUserMessageId, String newTitle, String newPrompt, String intent);
    }

    @FunctionalInterface
    public interface BranchSuggestionHandler {
        void onAcceptSuggestion(BranchSuggestion suggestion);
    }

    private final ChatService chatService;
    private final MarkdownRenderService renderService;
    private final Map<String, String> draftByNode = new HashMap<>();
    private final List<ContextReference> temporaryRefs = new ArrayList<>();

    private final Label lblTitle = new Label("未选择话题");
    private final Label lblStatus = new Label("就绪");
    private final Button btnRefs = new Button("引用");
    private final Button btnInspect = new Button("请求检查");
    private final Button btnFork = new Button("改写建枝");
    private final Button btnCopyRaw = new Button("复制原文");
    private final Button btnRetry = new Button("重试");
    private final WebView webView = new WebView();
    private final VBox suggestionsBox = new VBox(6);
    private final TextArea txtPrompt = new TextArea();
    private final Button btnSend = new Button("发送 (Ctrl+Enter)");
    private final Button btnCancel = new Button("取消");

    private ReferenceService referenceService;
    private WorkspaceFileService fileService;
    private TopicTreeService topicTreeService;
    private ThemeManager themeManager;
    private ForkHandler forkHandler;
    private BranchSuggestionHandler suggestionHandler;
    private Runnable onTurnFinishedCallback = () -> {
    };
    private String workspaceId;
    private TopicNode currentNode;
    private MarkdownRenderService.Theme theme = MarkdownRenderService.Theme.LIGHT;
    private List<ChatMessage> renderedMessages = List.of();
    private final StringBuilder liveStreamBuffer = new StringBuilder();
    private String activeRequestId;

    public ChatView(ChatService chatService, MarkdownRenderService renderService) {
        this.chatService = Objects.requireNonNull(chatService, "chatService must not be null");
        this.renderService = Objects.requireNonNull(renderService, "renderService must not be null");
        initLayout();
        bindEvents();
    }

    private void initLayout() {
        lblTitle.getStyleClass().add("section-title");
        lblTitle.setStyle("-fx-font-size: 14px;");
        lblStatus.getStyleClass().add("muted-label");
        btnRetry.setDisable(true);
        btnCancel.setDisable(true);

        HBox header = new HBox(10, lblTitle, lblStatus);
        header.setAlignment(Pos.CENTER_LEFT);
        HBox headerActions = new HBox(8, btnRefs, btnInspect, btnFork, btnCopyRaw, btnRetry);
        headerActions.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(header, Priority.ALWAYS);
        HBox topBar = new HBox(10, header, headerActions);
        topBar.setPadding(new Insets(8, 12, 8, 12));
        topBar.setAlignment(Pos.CENTER_LEFT);
        topBar.getStyleClass().add("chat-header");

        WebEngine engine = webView.getEngine();
        engine.setJavaScriptEnabled(false);
        engine.locationProperty().addListener((obs, oldLoc, newLoc) -> {
            if (newLoc != null && !newLoc.isBlank() && !"about:blank".equals(newLoc)) {
                Platform.runLater(this::refreshWebView);
            }
        });

        txtPrompt.setPromptText("输入想法或问题（Enter 换行，Ctrl+Enter 发送）...");
        txtPrompt.setWrapText(true);
        txtPrompt.setPrefRowCount(3);
        txtPrompt.setMaxHeight(140);

        VBox inputButtons = new VBox(6, btnSend, btnCancel);
        inputButtons.setAlignment(Pos.BOTTOM_RIGHT);
        btnSend.getStyleClass().add("primary-button");
        btnSend.setMaxWidth(Double.MAX_VALUE);
        btnCancel.setMaxWidth(Double.MAX_VALUE);

        HBox bottomBar = new HBox(10, txtPrompt, inputButtons);
        HBox.setHgrow(txtPrompt, Priority.ALWAYS);
        bottomBar.setPadding(new Insets(8, 12, 10, 12));

        suggestionsBox.setPadding(new Insets(4, 12, 0, 12));
        suggestionsBox.setVisible(false);
        suggestionsBox.setManaged(false);
        VBox bottomContainer = new VBox(suggestionsBox, bottomBar);
        bottomContainer.getStyleClass().add("chat-input-bar");

        setTop(topBar);
        setCenter(webView);
        setBottom(bottomContainer);
    }

    private void bindEvents() {
        btnSend.setOnAction(e -> submitPrompt());
        btnCancel.setOnAction(e -> cancelCurrent());
        btnRetry.setOnAction(e -> retryLast());
        btnCopyRaw.setOnAction(e -> copyRawConversation());
        btnFork.setOnAction(e -> openForkDialog());
        btnRefs.setOnAction(e -> openReferencesDialog());
        btnInspect.setOnAction(e -> openInspectionDialog());
        txtPrompt.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && event.isControlDown()) {
                event.consume();
                submitPrompt();
            }
        });
    }

    public void configureContextServices(
            ReferenceService referenceService,
            WorkspaceFileService fileService,
            TopicTreeService topicTreeService) {
        this.referenceService = referenceService;
        this.fileService = fileService;
        this.topicTreeService = topicTreeService;
    }

    public void setForkHandler(ForkHandler forkHandler) {
        this.forkHandler = forkHandler;
    }

    public void setSuggestionHandler(BranchSuggestionHandler suggestionHandler) {
        this.suggestionHandler = suggestionHandler;
    }

    public void setOnTurnFinishedCallback(Runnable onTurnFinishedCallback) {
        this.onTurnFinishedCallback = Objects.requireNonNull(onTurnFinishedCallback);
    }

    public TopicNode getCurrentNode() {
        return currentNode;
    }

    public void sendExternalPrompt(String prompt) {
        if (workspaceId == null || currentNode == null || prompt == null || prompt.isBlank()) {
            return;
        }
        txtPrompt.setText(prompt);
        submitPrompt();
    }

    public void showNode(String workspaceId, TopicNode node) {
        if (currentNode != null) {
            draftByNode.put(currentNode.id(), txtPrompt.getText());
        }
        this.workspaceId = workspaceId;
        this.currentNode = node;
        this.activeRequestId = null;
        this.liveStreamBuffer.setLength(0);

        if (node == null) {
            lblTitle.setText("未选择话题");
            txtPrompt.clear();
            renderedMessages = List.of();
            updateActionStates(false, null);
            refreshWebView();
            return;
        }

        lblTitle.setText(node.title());
        txtPrompt.setText(draftByNode.getOrDefault(node.id(), ""));
        clearSuggestions();
        reloadMessagesFromDb();
        txtPrompt.requestFocus();
    }

    public void setThemeManager(ThemeManager themeManager) {
        this.themeManager = themeManager;
    }

    public void setTheme(MarkdownRenderService.Theme theme) {
        this.theme = Objects.requireNonNull(theme, "theme must not be null");
        refreshWebView();
    }

    private void reloadMessagesFromDb() {
        if (currentNode == null) {
            return;
        }
        renderedMessages = chatService.loadMessages(currentNode.id());
        boolean busy = chatService.isNodeBusy(currentNode.id());
        ChatMessage lastAssistant = findLastAssistantMessage(renderedMessages);
        updateActionStates(busy, lastAssistant);
        refreshWebView();
    }

    private void submitPrompt() {
        if (workspaceId == null || currentNode == null) {
            return;
        }
        String text = txtPrompt.getText();
        if (text == null || text.isBlank()) {
            lblStatus.setText("请输入内容");
            return;
        }
        try {
            liveStreamBuffer.setLength(0);
            List<ContextReference> tempSnapshot = List.copyOf(temporaryRefs);
            activeRequestId = chatService.sendMessage(workspaceId, currentNode.id(), text, tempSnapshot, this);
            temporaryRefs.clear();
            txtPrompt.clear();
            draftByNode.remove(currentNode.id());
            reloadMessagesFromDb();
            lblStatus.setText("等待回复...");
        } catch (SprigException ex) {
            lblStatus.setText(ex.getMessage());
        }
    }

    private void cancelCurrent() {
        if (currentNode != null) {
            chatService.cancelRequest(currentNode.id());
        }
    }

    private void retryLast() {
        if (workspaceId == null || currentNode == null) {
            return;
        }
        ChatMessage lastAssistant = findLastAssistantMessage(renderedMessages);
        if (lastAssistant == null || lastAssistant.requestId() == null || !lastAssistant.status().isRetryable()) {
            return;
        }
        try {
            liveStreamBuffer.setLength(0);
            activeRequestId = chatService.retryRequest(workspaceId, currentNode.id(), lastAssistant.requestId(), this);
            reloadMessagesFromDb();
            lblStatus.setText("正在重试...");
        } catch (SprigException ex) {
            lblStatus.setText(ex.getMessage());
        }
    }

    private void copyRawConversation() {
        if (renderedMessages.isEmpty()) {
            lblStatus.setText("当前无内容可复制");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (ChatMessage msg : renderedMessages) {
            sb.append(msg.role() == MessageRole.USER ? "## 用户\n\n" : "## 助手\n\n");
            sb.append(msg.content()).append("\n\n");
        }
        ClipboardContent content = new ClipboardContent();
        content.putString(sb.toString().trim());
        Clipboard.getSystemClipboard().setContent(content);
        lblStatus.setText("已复制原文 Markdown");
    }

    @Override
    public void onDelta(String wsId, String nodeId, String requestId, String delta) {
        Platform.runLater(() -> {
            if (currentNode == null || !currentNode.id().equals(nodeId)) {
                return;
            }
            if (activeRequestId != null && !activeRequestId.equals(requestId)) {
                return;
            }
            activeRequestId = requestId;
            liveStreamBuffer.append(delta);
            lblStatus.setText("流式生成中...");
            refreshWebViewStreaming();
        });
    }

    @Override
    public void onToolCall(String wsId, String nodeId, String requestId, ToolCallSummary summary) {
        Platform.runLater(() -> {
            if (currentNode == null || !currentNode.id().equals(nodeId)) {
                return;
            }
            lblStatus.setText("工具调用: " + summary.toolName() + (summary.success() ? " (完成)" : " (失败)"));
        });
    }

    @Override
    public void onTerminal(
            String wsId,
            String nodeId,
            String requestId,
            RequestStatus status,
            String finalText,
            String errorMessage) {
        onTerminalDetails(wsId, nodeId, requestId, status, finalText, errorMessage, List.of(), List.of(), ModelClient.ModelCallMetrics.EMPTY);
    }

    @Override
    public void onTerminalDetails(
            String wsId,
            String nodeId,
            String requestId,
            RequestStatus status,
            String finalText,
            String errorMessage,
            List<ToolCallSummary> toolCalls,
            List<BranchSuggestion> branchSuggestions,
            ModelClient.ModelCallMetrics metrics) {
        Platform.runLater(() -> {
            onTurnFinishedCallback.run();
            if (currentNode == null || !currentNode.id().equals(nodeId)) {
                return;
            }
            liveStreamBuffer.setLength(0);
            activeRequestId = null;
            reloadMessagesFromDb();
            String statusText = formatStatusText(status, errorMessage);
            if (toolCalls != null && !toolCalls.isEmpty()) {
                statusText += " · 已执行 " + toolCalls.size() + " 次工具";
            }
            lblStatus.setText(statusText);
            showSuggestions(branchSuggestions);
        });
    }

    private void clearSuggestions() {
        suggestionsBox.getChildren().clear();
        suggestionsBox.setVisible(false);
        suggestionsBox.setManaged(false);
    }

    private void showSuggestions(List<BranchSuggestion> suggestions) {
        clearSuggestions();
        if (suggestions == null || suggestions.isEmpty()) {
            return;
        }
        for (BranchSuggestion sug : suggestions) {
            Label lbl = new Label("建议建枝「" + sug.title() + "」: " + sug.reason());
            lbl.setWrapText(true);
            HBox.setHgrow(lbl, Priority.ALWAYS);
            Button btnAccept = new Button("采纳建枝");
            Button btnIgnore = new Button("忽略");
            HBox row = new HBox(8, lbl, btnAccept, btnIgnore);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(6, 10, 6, 10));
            row.getStyleClass().add("suggestion-card");
            btnAccept.setOnAction(e -> {
                suggestionsBox.getChildren().remove(row);
                if (suggestionsBox.getChildren().isEmpty()) {
                    clearSuggestions();
                }
                if (suggestionHandler != null) {
                    suggestionHandler.onAcceptSuggestion(sug);
                }
            });
            btnIgnore.setOnAction(e -> {
                suggestionsBox.getChildren().remove(row);
                if (suggestionsBox.getChildren().isEmpty()) {
                    clearSuggestions();
                }
            });
            suggestionsBox.getChildren().add(row);
        }
        suggestionsBox.setVisible(true);
        suggestionsBox.setManaged(true);
    }

    @Override
    public void onPersistenceFailure(String wsId, String nodeId, String requestId, Throwable error) {
        Platform.runLater(() -> {
            if (currentNode == null || !currentNode.id().equals(nodeId)) {
                return;
            }
            lblStatus.setText("保存失败: " + (error != null ? error.getMessage() : "未知错误"));
            updateActionStates(false, findLastAssistantMessage(renderedMessages));
        });
    }

    private void refreshWebView() {
        String md = buildDisplayMarkdown(renderedMessages, false);
        webView.getEngine().loadContent(renderService.renderFullDocument(md, theme));
    }

    private void refreshWebViewStreaming() {
        String md = buildDisplayMarkdown(renderedMessages, true);
        webView.getEngine().loadContent(renderService.renderFullDocument(md, theme));
    }

    private String buildDisplayMarkdown(List<ChatMessage> messages, boolean streaming) {
        if (messages.isEmpty()) {
            return "_暂无对话记录。可直接输入想法开始讨论。_";
        }
        List<String> blocks = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            ChatMessage msg = messages.get(i);
            if (msg.role() == MessageRole.USER) {
                blocks.add("**你**\n\n" + msg.content());
            } else {
                boolean isLast = (i == messages.size() - 1);
                String body = (streaming && isLast) ? liveStreamBuffer.toString() : msg.content();
                if (body.isBlank() && msg.status().isInFlight()) {
                    body = "_正在生成..._";
                } else if (msg.status() != RequestStatus.COMPLETED && !msg.status().isInFlight()) {
                    String tag = formatStatusText(msg.status(), msg.errorMessage());
                    body = body + "\n\n> [" + tag + "]";
                }
                blocks.add("**Sprig**\n\n" + body);
            }
        }
        return String.join("\n\n---\n\n", blocks);
    }

    private void updateActionStates(boolean busy, ChatMessage lastAssistant) {
        boolean archived = currentNode != null && currentNode.archived();
        btnSend.setDisable(busy || currentNode == null || archived);
        btnCancel.setDisable(!busy);
        boolean retryable = !busy && !archived && lastAssistant != null && lastAssistant.status().isRetryable();
        btnRetry.setDisable(!retryable);
        boolean hasUserMsg = renderedMessages.stream().anyMatch(m -> m.role() == MessageRole.USER);
        btnFork.setDisable(currentNode == null || archived || !hasUserMsg || forkHandler == null);
        btnRefs.setDisable(currentNode == null || archived || referenceService == null);
        btnInspect.setDisable(currentNode == null || chatService.getLastInspection(currentNode.id()) == null);
    }

    private void openReferencesDialog() {
        if (workspaceId == null || currentNode == null || referenceService == null) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("上下文引用管理: " + currentNode.title());
        dialog.setHeaderText("固定引用持续作用于本节点；临时引用仅作用于下一次发送");
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        if (themeManager != null) {
            themeManager.styleDialog(dialog);
        }

        ListView<String> pinnedList = new ListView<>();
        ListView<String> tempList = new ListView<>();
        Runnable refreshLists = () -> {
            var pinned = referenceService.listPinnedReferences(currentNode.id());
            pinnedList.getItems().setAll(pinned.stream()
                    .map(r -> "[" + r.targetType() + "] " + r.displayLabel() + " (" + r.targetRef() + ")")
                    .toList());
            tempList.getItems().setAll(temporaryRefs.stream()
                    .map(r -> "[" + r.targetType() + "] " + r.displayLabel() + " (" + r.targetRef() + ")")
                    .toList());
        };
        refreshLists.run();

        ComboBox<String> filePicker = new ComboBox<>();
        if (fileService != null) {
            filePicker.getItems().setAll(fileService.listFiles(workspaceId, null, false).stream()
                    .map(WorkspaceFileService.WorkspaceFileEntry::relativePath)
                    .toList());
        }
        filePicker.setPromptText("选择工作区文件");
        filePicker.setPrefWidth(260);

        Button btnPinFile = new Button("固定文件");
        Button btnTempFile = new Button("临时引用文件");
        btnPinFile.setOnAction(e -> {
            String path = filePicker.getValue();
            if (path != null) {
                referenceService.pinReference(currentNode.id(), ReferenceTargetType.FILE, path, path);
                refreshLists.run();
            }
        });
        btnTempFile.setOnAction(e -> {
            String path = filePicker.getValue();
            if (path != null) {
                temporaryRefs.add(new ContextReference(
                        "tmp-" + UUID.randomUUID(), currentNode.id(), ReferenceTargetType.FILE,
                        path, path, ReferenceScope.TEMPORARY, Instant.now()));
                refreshLists.run();
            }
        });

        ComboBox<TopicNode> nodePicker = new ComboBox<>();
        if (topicTreeService != null) {
            nodePicker.getItems().setAll(topicTreeService.listActiveNodes(workspaceId).stream()
                    .filter(n -> !n.id().equals(currentNode.id()))
                    .toList());
        }
        nodePicker.setConverter(new StringConverter<>() {
            @Override
            public String toString(TopicNode n) {
                return n == null ? "" : n.title();
            }

            @Override
            public TopicNode fromString(String s) {
                return null;
            }
        });
        nodePicker.setPromptText("选择话题节点");
        nodePicker.setPrefWidth(260);

        Button btnPinNode = new Button("固定节点");
        Button btnTempNode = new Button("临时引用节点");
        btnPinNode.setOnAction(e -> {
            TopicNode target = nodePicker.getValue();
            if (target != null) {
                referenceService.pinReference(currentNode.id(), ReferenceTargetType.NODE, target.id(), target.title());
                refreshLists.run();
            }
        });
        btnTempNode.setOnAction(e -> {
            TopicNode target = nodePicker.getValue();
            if (target != null) {
                temporaryRefs.add(new ContextReference(
                        "tmp-" + UUID.randomUUID(), currentNode.id(), ReferenceTargetType.NODE,
                        target.id(), target.title(), ReferenceScope.TEMPORARY, Instant.now()));
                refreshLists.run();
            }
        });

        Button btnUnpin = new Button("解除选中固定引用");
        btnUnpin.setOnAction(e -> {
            int idx = pinnedList.getSelectionModel().getSelectedIndex();
            var pinned = referenceService.listPinnedReferences(currentNode.id());
            if (idx >= 0 && idx < pinned.size()) {
                referenceService.unpinReference(pinned.get(idx).id());
                refreshLists.run();
            }
        });

        pinnedList.setPrefHeight(110);
        tempList.setPrefHeight(80);
        VBox box = new VBox(8,
                new HBox(8, filePicker, btnPinFile, btnTempFile),
                new HBox(8, nodePicker, btnPinNode, btnTempNode),
                new Label("固定引用（持久化）:"), pinnedList, btnUnpin,
                new Label("临时引用（仅本次发送）:"), tempList);
        box.setPadding(new Insets(10));
        box.setPrefWidth(540);
        dialog.getDialogPane().setContent(box);
        dialog.showAndWait();
    }

    private void openInspectionDialog() {
        if (currentNode == null) {
            return;
        }
        RequestInspection ins = chatService.getLastInspection(currentNode.id());
        if (ins == null) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("请求 ID: ").append(ins.requestId()).append("\n");
        sb.append("上下文字符占用: ").append(ins.totalChars()).append(" / ").append(ins.budgetChars()).append("\n");
        sb.append("模型调用次数: ").append(ins.modelCalls())
                .append(" | Token (入/出): ").append(ins.inputTokens()).append(" / ").append(ins.outputTokens())
                .append(" | 延迟: ").append(ins.latencyMs()).append(" ms\n\n");
        sb.append("== 上下文来源明细 ==\n");
        for (ContextSourceReport src : ins.sources()) {
            sb.append("- [").append(src.loadMode()).append("] ").append(src.label())
                    .append(" (").append(src.charsUsed()).append(" chars) - ").append(src.note()).append("\n");
        }
        sb.append("\n== 工具调用记录 ==\n");
        if (ins.toolCalls().isEmpty()) {
            sb.append("（本轮未调用工具）\n");
        } else {
            for (ToolCallSummary tc : ins.toolCalls()) {
                sb.append("- ").append(tc.toolName()).append(tc.success() ? " [成功] " : " [失败] ")
                        .append("参数: ").append(tc.argumentsPreview()).append("\n");
            }
        }

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("请求与用量检查");
        dialog.setHeaderText("最近一次请求上下文来源与工具调用记录");
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        if (themeManager != null) {
            themeManager.styleDialog(dialog);
        }
        TextArea area = new TextArea(sb.toString());
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefRowCount(18);
        area.setPrefColumnCount(62);
        dialog.getDialogPane().setContent(area);
        dialog.showAndWait();
    }

    private void openForkDialog() {
        if (currentNode == null || forkHandler == null) {
            return;
        }
        List<ChatMessage> userMessages = renderedMessages.stream()
                .filter(m -> m.role() == MessageRole.USER)
                .toList();
        if (userMessages.isEmpty()) {
            return;
        }
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("从历史消息改写建枝");
        dialog.setHeaderText("选择要改写的历史用户提问，原分支记录将完整保留");
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (themeManager != null) {
            themeManager.styleDialog(dialog);
        }

        ComboBox<ChatMessage> msgPicker = new ComboBox<>();
        msgPicker.getItems().setAll(userMessages);
        msgPicker.setConverter(new StringConverter<>() {
            @Override
            public String toString(ChatMessage m) {
                if (m == null) return "";
                String firstLine = m.content().replace('\n', ' ').trim();
                return firstLine.length() > 42 ? firstLine.substring(0, 42) + "..." : firstLine;
            }

            @Override
            public ChatMessage fromString(String s) {
                return null;
            }
        });
        msgPicker.setValue(userMessages.getLast());

        TextField txtTitle = new TextField("改写分支");
        TextField txtIntent = new TextField();
        txtIntent.setPromptText("分叉意图（可选，如：改用更轻量方案）");
        TextArea txtNewPrompt = new TextArea(userMessages.getLast().content());
        txtNewPrompt.setWrapText(true);
        txtNewPrompt.setPrefRowCount(4);

        msgPicker.valueProperty().addListener((obs, oldM, newM) -> {
            if (newM != null) {
                txtNewPrompt.setText(newM.content());
            }
        });

        VBox content = new VBox(8,
                new Label("分叉起点:"), msgPicker,
                new Label("新分支标题:"), txtTitle,
                new Label("分叉意图:"), txtIntent,
                new Label("改写后的提问:"), txtNewPrompt);
        content.setPadding(new Insets(10));
        content.setPrefWidth(460);
        dialog.getDialogPane().setContent(content);

        dialog.showAndWait().ifPresent(btn -> {
            if (btn == ButtonType.OK && msgPicker.getValue() != null) {
                forkHandler.onForkRequested(
                        currentNode.id(),
                        msgPicker.getValue().id(),
                        txtTitle.getText(),
                        txtNewPrompt.getText(),
                        txtIntent.getText());
            }
        });
    }

    private static ChatMessage findLastAssistantMessage(List<ChatMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == MessageRole.ASSISTANT) {
                return messages.get(i);
            }
        }
        return null;
    }

    private static String formatStatusText(RequestStatus status, String errorMessage) {
        if (status == null) {
            return "就绪";
        }
        return switch (status) {
            case PENDING, STREAMING -> "生成中...";
            case COMPLETED -> "就绪";
            case CANCELLED -> "已取消";
            case TRUNCATED -> "已截断（达到长度上限）";
            case INTERRUPTED -> "上次未完成，可重试";
            case FAILED -> errorMessage == null || errorMessage.isBlank() ? "请求失败" : "失败: " + errorMessage;
        };
    }
}
