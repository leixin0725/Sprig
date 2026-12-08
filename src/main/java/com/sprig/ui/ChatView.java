package com.sprig.ui;

import com.sprig.application.ChatService;
import com.sprig.application.ChatStreamListener;
import com.sprig.application.SprigException;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.TopicNode;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 可复用的单节点对话面板（阶段 02 父子双栏直接复用两个实例）。
 */
public final class ChatView extends BorderPane implements ChatStreamListener {

    private final ChatService chatService;
    private final MarkdownRenderService renderService;
    private final Map<String, String> draftByNode = new HashMap<>();

    private final Label lblTitle = new Label("未选择话题");
    private final Label lblStatus = new Label("就绪");
    private final Button btnCopyRaw = new Button("复制原文");
    private final Button btnRetry = new Button("重试");
    private final WebView webView = new WebView();
    private final TextArea txtPrompt = new TextArea();
    private final Button btnSend = new Button("发送 (Ctrl+Enter)");
    private final Button btnCancel = new Button("取消");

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
        lblTitle.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;");
        lblStatus.setStyle("-fx-opacity: 0.8;");
        btnRetry.setDisable(true);
        btnCancel.setDisable(true);

        HBox header = new HBox(10, lblTitle, lblStatus);
        header.setAlignment(Pos.CENTER_LEFT);
        HBox headerActions = new HBox(8, btnCopyRaw, btnRetry);
        headerActions.setAlignment(Pos.CENTER_RIGHT);
        HBox.setHgrow(header, Priority.ALWAYS);
        HBox topBar = new HBox(10, header, headerActions);
        topBar.setPadding(new Insets(8, 12, 8, 12));
        topBar.setAlignment(Pos.CENTER_LEFT);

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
        btnSend.setMaxWidth(Double.MAX_VALUE);
        btnCancel.setMaxWidth(Double.MAX_VALUE);

        HBox bottomBar = new HBox(10, txtPrompt, inputButtons);
        HBox.setHgrow(txtPrompt, Priority.ALWAYS);
        bottomBar.setPadding(new Insets(8, 12, 10, 12));

        setTop(topBar);
        setCenter(webView);
        setBottom(bottomBar);
    }

    private void bindEvents() {
        btnSend.setOnAction(e -> submitPrompt());
        btnCancel.setOnAction(e -> cancelCurrent());
        btnRetry.setOnAction(e -> retryLast());
        btnCopyRaw.setOnAction(e -> copyRawConversation());
        txtPrompt.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.ENTER && event.isControlDown()) {
                event.consume();
                submitPrompt();
            }
        });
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
        reloadMessagesFromDb();
        txtPrompt.requestFocus();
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
            activeRequestId = chatService.sendMessage(workspaceId, currentNode.id(), text, this);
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
    public void onTerminal(
            String wsId,
            String nodeId,
            String requestId,
            RequestStatus status,
            String finalText,
            String errorMessage) {
        Platform.runLater(() -> {
            if (currentNode == null || !currentNode.id().equals(nodeId)) {
                return;
            }
            liveStreamBuffer.setLength(0);
            activeRequestId = null;
            reloadMessagesFromDb();
            lblStatus.setText(formatStatusText(status, errorMessage));
        });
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
        btnSend.setDisable(busy || currentNode == null);
        btnCancel.setDisable(!busy);
        boolean retryable = !busy && lastAssistant != null && lastAssistant.status().isRetryable();
        btnRetry.setDisable(!retryable);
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
