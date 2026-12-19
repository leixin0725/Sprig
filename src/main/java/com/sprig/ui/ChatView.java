package com.sprig.ui;

import com.sprig.application.ChatStreamListener;
import com.sprig.domain.*;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 标签只订阅所属节点；请求和未发送内容的生命周期均独立于标签。 */
final class ChatView extends BorderPane implements Workbench.Page {
    private final MainWindow w;
    private final ContentKey key;
    private final WorkbenchState.Draft draft;
    private final ReadingView reader;
    private final ChatTimeline timeline;
    private final Composer composer;
    private final Label status = new Label();
    private final Button inspect;
    private final Runnable unsubscribe;
    private final Runnable unsubscribeUsage;
    private final UsageBar usageBar;
    private final Runnable modelChanged = () -> Platform.runLater(this::refreshCapacity);
    private long usageRevision;
    private final PauseTransition frame = new PauseTransition(Duration.millis(55));
    private final AtomicBoolean queued = new AtomicBoolean();
    private List<ChatMessage> messages = List.of();
    private List<ChatEvent> events = List.of();
    private final NodeFilesPopover summary;
    private boolean disposed, refreshing, dirty, forceBottom;
    private final Set<String> deciding = new HashSet<>();

    ChatView(MainWindow w, ContentKey key, WorkbenchState.Draft draft) {
        this.w = w;
        this.key = key;
        this.draft = draft;
        setMinSize(0, 0);
        reader = new ReadingView(w.renderer, w.files, key.workspace(), null, w.themeManager, this::action);
        usageBar = new UsageBar(w.themeManager);
        timeline = new ChatTimeline(reader::markdown);
        composer = new Composer(w, key, draft, this::send);
        summary = new NodeFilesPopover(w, key);
        visibleProperty().addListener((o, old, visible) -> { if (!visible) summary.hide(); });
        inspect = Icons.button("info", "请求与用量检查", this::openInspectionDialog);
        setCenter(reader);
        setBottom(new VBox(composer, usageBar));
        unsubscribeUsage = w.chat.subscribeUsage(key.workspace(), () -> Platform.runLater(this::refreshUsage));
        w.settingsService.addListener(modelChanged);
        refreshCapacity();
        refreshUsage();
        frame.setOnFinished(e -> refresh());
        unsubscribe = w.chat.subscribe(key.id(), this::schedule);
        updateTopic();
    }

    @Override public Node view() { return this; }
    @Override public void find(String text) { reader.find(text); }
    @Override public void focus() { composer.focus(); }

    @Override public void dispose() {
        summary.hide();
        disposed = true;
        frame.stop();
        unsubscribe.run();
        unsubscribeUsage.run();
        w.settingsService.removeListener(modelChanged);
        reader.dispose();
        composer.dispose();
    }

    private void refreshCapacity() {
        if (!disposed) usageBar.capacity(w.settingsService.effective(key.workspace()).contextWindowTokens());
    }

    private void refreshUsage() {
        if (disposed) return;
        long revision = ++usageRevision;
        w.tasks.run(() -> w.chat.usage(key.workspace(), key.id()), data -> {
            if (!disposed && revision == usageRevision && data != null) usageBar.update(data);
        });
    }

    void hideInactiveSummary() {
        var owner = w.bench.layout.owner(key);
        if (owner == null || !key.equals(owner.selected)) summary.hide();
    }

    void refreshSummary() { summary.refresh(); }

    void updateTopic() {
        TopicNode topic = w.nodes.get(key.id());
        if (topic == null || disposed) return;
        HBox path = new HBox(3);
        path.setAlignment(Pos.CENTER_LEFT);
        for (TopicNode node = topic; node != null; node = w.nodes.get(node.parentId())) {
            String id = node.id();
            Hyperlink link = new Hyperlink(node.title());
            link.setMinWidth(30);
            link.setOnAction(e -> w.bench.open(w.topic(id), true, false));
            if (!path.getChildren().isEmpty()) path.getChildren().addFirst(Icons.glyph("chevron-right"));
            path.getChildren().addFirst(link);
        }
        HBox.setHgrow(path, Priority.ALWAYS);
        path.setMaxWidth(Double.MAX_VALUE);
        path.setMinWidth(0);
        Button branch = Icons.button("git-branch-plus", "创建子话题", () -> w.createChild(topic));
        branch.setDisable(topic.archived());
        HBox header = new HBox(3, path, status, branch, inspect, summary.button);
        header.setAlignment(Pos.CENTER_LEFT);
        header.getStyleClass().add("chat-header");
        setTop(header);
        composer.state(topic.archived(), w.chat.isNodeBusy(key.id()));
        refresh();
    }

    private void schedule() {
        if (queued.compareAndSet(false, true)) Platform.runLater(() -> {
            queued.set(false);
            if (!disposed && frame.getStatus() != javafx.animation.Animation.Status.RUNNING) frame.playFromStart();
        });
    }

    private record Content(List<ChatMessage> messages, List<ChatEvent> events, String html, boolean busy) {}

    private void refresh() {
        if (disposed) return;
        if (refreshing) { dirty = true; return; }
        refreshing = true;
        boolean archived = w.nodes.get(key.id()).archived();
        w.tasks.run(() -> {
            var history = w.chat.loadMessages(key.id());
            var calls = w.chat.events(key.id());
            boolean busy = w.chat.isNodeBusy(key.id());
            String html = timeline.html(history, calls, w.chat.liveText(key.id()), archived);
            return new Content(history, calls, html, busy);
        }, this::display, error -> {
            refreshing = false;
            if (!disposed) w.tasks.error(error);
        });
    }

    private void display(Content content) {
        if (disposed) return;
        refreshing = false;
        messages = content.messages();
        events = content.events();
        reader.showHtml(content.html(), forceBottom);
        forceBottom = false;
        inspect.setDisable(w.chat.getLastInspection(key.id()) == null);
        String error = w.chat.persistenceError(key.id());
        status.setText(error != null ? "保存失败" : content.busy() ? "生成中…" : "");
        status.setTooltip(error == null ? null : new Tooltip(error));
        composer.state(w.nodes.get(key.id()).archived(), content.busy());
        if (dirty) { dirty = false; schedule(); }
    }

    void send(String text) {
        send(text, w.settingsService.effective(key.workspace()), () -> {});
    }

    void send(String text, AppSettings settings, Runnable finished) {
        if (disposed || text.isBlank() || w.chat.isNodeBusy(key.id())) {
            finished.run();
            return;
        }
        composer.prepare(text);
        var refs = List.copyOf(draft.refs);
        composer.pending(true);
        w.bench.pin(key);
        w.tasks.run(() -> w.chat.sendMessage(key.workspace(), key.id(), text, refs, ChatStreamListener.NONE, settings), id -> {
            finished.run();
            if (!disposed) w.track(key);
            draft.refs.removeAll(refs);
            if (!disposed) summary.refresh();
            if (draft.text.equals(text)) draft.text = "";
            if (key.workspace().equals(w.workspace())) w.changed();
            if (disposed) {
                for (var page : w.bench.pages()) {
                    if (page instanceof ChatView view && view.key.equals(key) && view.draft == draft) {
                        view.composer.sent();
                    }
                }
                return;
            }
            composer.pending(false);
            composer.sent();
            forceBottom = true;
            refresh();
        }, error -> {
            finished.run();
            if (!disposed) composer.pending(false);
            w.tasks.error(error);
        });
    }

    void reference(TopicNode node) {
        if (!node.id().equals(key.id())) composer.add(ReferenceTargetType.NODE, node.id(), node.title(), false);
    }

    private void action(String action, String id) {
        if (disposed) return;
        ChatMessage msg = messages.stream().filter(m -> m.id().equals(id)).findFirst().orElse(null);
        if (action.equals("copy") && msg != null) {
            ClipboardContent clipboard = new ClipboardContent();
            clipboard.putString(msg.content());
            Clipboard.getSystemClipboard().setContent(clipboard);
            return;
        }
        if (w.nodes.get(key.id()).archived()) return;
        if (msg == null) { decide(action, id); return; }
        if (action.equals("retry") && msg.status().isRetryable() && msg.requestId() != null) {
            if (!w.chat.isNodeBusy(key.id())) {
                w.bench.pin(key);
                AppSettings settings = w.settingsService.effective(key.workspace());
                w.tasks.run(() -> w.chat.retryRequest(key.workspace(), key.id(), msg.requestId(),
                        ChatStreamListener.NONE, settings), ignored -> {
                    if (!disposed) { w.track(key); refresh(); }
                });
            }
            return;
        }
        if (msg.status() != RequestStatus.COMPLETED) return;
        switch (action) {
            case "quote" -> composer.add(ReferenceTargetType.MESSAGE, id,
                    msg.content().lines().findFirst().orElse("消息引用"), false);
            case "branch" -> w.branchDialog("从此消息建枝", "消息分支", (title, side) ->
                    w.branch(key.workspace(), key, side, () -> new MainWindow.Created(
                            w.topics.branchFromMessage(key.workspace(), key.id(), id, title), null)));
            case "edit" -> {
                if (msg.role() == MessageRole.USER) reader.edit(id, msg.content(), text -> edit(id, text));
            }
            case "regenerate" -> regenerate(id);
        }
    }

    private void edit(String id, String text) {
        if (text.isBlank() || disposed) return;
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("编辑并创建分支");
        TextField title = new TextField("改写分支");
        TextField intent = new TextField();
        intent.setPromptText("分叉意图（可选）");
        CheckBox side = new CheckBox("在右侧分屏打开");
        dialog.getDialogPane().setContent(new VBox(8, title, intent, side));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        w.themeManager.styleDialog(dialog);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) return;
        String name = title.getText(), reason = intent.getText();
        w.branch(key.workspace(), key, side.isSelected(), () -> new MainWindow.Created(
                w.topics.forkFromUserMessage(key.workspace(), key.id(), id, name, reason), text));
    }

    private void regenerate(String id) {
        w.branch(key.workspace(), key, false, () -> {
            var result = w.topics.regenerate(key.workspace(), key.id(), id, "重新生成");
            return new MainWindow.Created(result.node(), result.prompt());
        });
    }

    private void decide(String action, String id) {
        var target = events.stream().filter(e -> e.suggestion() != null && id.equals(e.suggestion().id())
                && "PENDING".equals(e.decision())).findFirst().orElse(null);
        if (target == null || !deciding.add(id)) return;
        var pending = events.stream().filter(e -> e.messageId().equals(target.messageId()) && e.suggestion() != null
                && "PENDING".equals(e.decision())).map(ChatEvent::suggestion).toList();
        var group = w.bench.layout.owner(key);
        boolean batch = action.equals("batch");
        if (!Set.of("accept", "accept-side", "reject", "batch").contains(action)) return;
        if (!action.equals("reject")) w.bench.pin(key);
        w.tasks.run(() -> {
            if (action.equals("reject")) w.chat.rejectSuggestion(id);
            else if (batch) pending.forEach(w.topics::acceptSuggestion);
            else return w.topics.acceptSuggestion(target.suggestion());
            return (TopicNode) null;
        }, node -> {
            deciding.remove(id);
            w.refreshNodes(key.workspace(), () -> {
                if (node == null) return;
                if (w.bench.layout.groups().contains(group)) w.bench.layout.active = group;
                w.bench.open(w.topic(node.id()), true, action.equals("accept-side"));
            });
        }, error -> {
            deciding.remove(id);
            w.refreshNodes(key.workspace(), () -> {});
            w.tasks.error(error);
        });
    }

    private void openInspectionDialog() {
        if (disposed) {
            return;
        }
        RequestInspection ins = w.chat.getLastInspection(key.id());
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
        w.themeManager.styleDialog(dialog);
        TextArea area = new TextArea(sb.toString());
        area.setEditable(false);
        area.setWrapText(true);
        area.setPrefRowCount(18);
        area.setPrefColumnCount(62);
        dialog.getDialogPane().setContent(area);
        dialog.showAndWait();
    }

}
