package com.sprig.ui;

import com.sprig.domain.CallUsage;
import com.sprig.domain.UsageSnapshot;
import com.sprig.domain.UsageTotals;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Arc;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.stage.Popup;
import javafx.stage.PopupWindow;

import java.util.Locale;
import java.util.Objects;

/** 每个聊天面板共享同一份节点、工作区与最近调用快照。 */
final class UsageBar extends HBox {
    private static final String[] SOURCES = {"系统提示词", "工具定义", "对话消息", "节点认知与引用"};
    private final Popup popup = new Popup();
    private final ThemeManager themes;
    private final Arc progress = new Arc(0, 0, 6, 6, 90, 0);
    private final Label node = indicator(Icons.glyph("git-branch"));
    private final Label workspace = indicator(Icons.glyph("database"));
    private final Label context = indicator(ring());
    private UsageSnapshot data;
    private int currentCapacity;

    void capacity(int tokens) {
        currentCapacity = tokens;
        summarize();
        if (popup.isShowing() && popup.getOwnerNode() == context) showDetails(context);
    }

    UsageBar(ThemeManager themes) {
        this.themes = Objects.requireNonNull(themes);
        getStyleClass().add("usage-bar");
        getChildren().addAll(node, workspace, context);
        context.setMinWidth(Region.USE_PREF_SIZE);
        popup.setAnchorLocation(PopupWindow.AnchorLocation.CONTENT_BOTTOM_LEFT);
        popup.setAutoHide(true);
        sceneProperty().addListener((o, old, scene) -> popup.hide());
        widthProperty().addListener(o -> summarize());
        summarize();
    }

    private Label indicator(Node graphic) {
        Label label = new Label("", graphic);
        label.getStyleClass().add("usage-summary");
        label.setMinWidth(0);
        label.setOnMouseEntered(e -> showDetails(label));
        label.setOnMouseExited(e -> popup.hide());
        return label;
    }

    private StackPane ring() {
        Circle track = new Circle(6);
        track.getStyleClass().add("usage-track");
        progress.getStyleClass().add("usage-arc");
        // 圆弧的布局边界随角度变化，须固定在完整圆环的圆心。
        return new StackPane(new javafx.scene.Group(track, progress));
    }

    void update(UsageSnapshot snapshot) {
        if (Objects.equals(snapshot, data)) return;
        data = snapshot;
        summarize();
        if (popup.isShowing() && popup.getOwnerNode() instanceof Label owner) showDetails(owner);
    }

    private void summarize() {
        node.setText(summary("节点", data == null ? null : data.node()));
        workspace.setText(summary("工作区", data == null ? null : data.workspace()));
        CallUsage last = data == null ? null : data.last();
        double ratio = last == null || currentCapacity <= 0 ? 0 : (double) last.input() / currentCapacity;
        context.setText(last == null ? "—" : currentCapacity > 0 ? percent(ratio) : compact(last.input()) + " tok");
        progress.setLength(-360 * Math.min(1, ratio));
        context.getStyleClass().removeAll("usage-warning", "usage-danger");
        if (ratio >= .8) context.getStyleClass().add(ratio >= .95 ? "usage-danger" : "usage-warning");
    }

    private String summary(String name, UsageTotals totals) {
        String value = totals == null || total(totals) == null ? "—" : compact(total(totals));
        if (getWidth() < 310) return value;
        if (getWidth() < 530) return name + " " + value;
        return name + " " + value + " tok · 命中 " + (totals == null ? "—" : hitRate(totals));
    }

    private void showDetails(Label owner) {
        popup.hide();
        if (data == null) return;
        var bounds = owner.localToScreen(owner.getBoundsInLocal());
        if (bounds == null) return;
        VBox card = new VBox(7);
        card.getStyleClass().add("usage-card");
        if (owner == context) showContext(card, data.last());
        else showTotals(card, owner == node);
        popup.getScene().getStylesheets().setAll(getScene().getStylesheets());
        themes.stylePopupRoot(popup.getScene().getRoot());
        popup.getContent().setAll(card);
        popup.show(owner, bounds.getMinX(), bounds.getMinY() - 4);
    }

    private void showTotals(VBox card, boolean local) {
        UsageTotals totals = local ? data.node() : data.workspace();
        Long cached = totals.cached();
        card.getChildren().addAll(
                heading((local ? "节点" : "工作区") + " Token 用量", tokens(total(totals))),
                row("缓存命中率", hitRate(totals)),
                row("未缓存输入", tokens(cached == null ? null : totals.cacheEligibleInput() - cached)),
                row("缓存读取", tokens(cached)),
                row("输出", tokens(totals.output())),
                row("模型调用", totals.calls() + " 次"),
                row("工具调用", totals.tools() + " 次"));
        if (cached == null && totals.input() != null) {
            card.getChildren().add(row("输入", tokens(totals.input())));
        } else if (totals.input() != null && totals.cacheEligibleInput() < totals.input()) {
            card.getChildren().add(row("缓存统计覆盖输入", tokens(totals.cacheEligibleInput())));
        }
        UsageTotals turn = data.turn();
        if (!local || turn == null || turn.calls() == 0) return;
        card.getChildren().addAll(
                heading("最近一轮", turn.calls() + " 次调用 · " + turn.latencyMs() + " ms"),
                row("输入 / 输出", number(turn.input()) + " / " + number(turn.output()) + " tok"));
        if (data.last() != null) card.getChildren().add(row("最近实测模型", data.last().model()));
    }

    private void showContext(VBox card, CallUsage last) {
        if (last == null) {
            card.getChildren().add(heading("当前上下文窗口", currentCapacity > 0 ? compact(currentCapacity) : "容量未知"));
            return;
        }
        String capacity = currentCapacity > 0 ? compact(currentCapacity) : "容量未知";
        String title = currentCapacity > 0 ? "最近输入占当前窗口 " + context.getText() : "最近输入";
        card.getChildren().add(heading(title, number(last.input()) + " / " + capacity));
        int[] weights = {last.systemChars(), last.toolChars(), last.messageChars(), last.referenceChars()};
        long chars = java.util.Arrays.stream(weights).asLongStream().sum();
        if (chars > 0) showSources(card, last, weights, chars);
        card.getChildren().add(row("最近实测模型", last.model()));
    }

    private void showSources(VBox card, CallUsage last, int[] weights, long chars) {
        HBox bar = new HBox();
        bar.getStyleClass().add("usage-scale");
        double fraction = currentCapacity > 0 ? Math.min(1, (double) last.input() / currentCapacity) : 1;
        if (currentCapacity > 0) card.getChildren().add(bar);
        for (int i = 0; i < weights.length; i++) {
            double share = (double) weights[i] / chars;
            Rectangle segment = new Rectangle(0, 5);
            segment.widthProperty().bind(bar.widthProperty().multiply(fraction * share));
            Rectangle key = new Rectangle(9, 9);
            key.getStyleClass().add("usage-source-" + i);
            segment.getStyleClass().add("usage-source-" + i);
            bar.getChildren().add(segment);
            HBox line = row(SOURCES[i], "~" + compact(Math.round(last.input() * share)));
            line.getChildren().addFirst(key);
            card.getChildren().add(line);
        }
    }

    private static HBox heading(String name, String value) {
        HBox line = row(name, value);
        line.getStyleClass().add("usage-heading");
        return line;
    }

    private static HBox row(String name, String value) {
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label content = new Label(value);
        content.setMinWidth(0);
        HBox line = new HBox(7, new Label(name), spacer, content);
        line.setAlignment(Pos.CENTER_LEFT);
        return line;
    }

    private static Long total(UsageTotals totals) {
        return totals.input() == null || totals.output() == null ? null : totals.input() + totals.output();
    }

    private static String hitRate(UsageTotals totals) {
        return totals.cached() == null || totals.cacheEligibleInput() <= 0 ? "—"
                : percent((double) totals.cached() / totals.cacheEligibleInput());
    }

    private static String percent(double rate) {
        return rate > 0 && rate < .005 ? "<1%" : Math.round(rate * 100) + "%";
    }

    private static String tokens(Long count) {
        return count == null ? "—" : number(count) + " tok";
    }

    private static String number(Number count) {
        return count == null ? "—" : String.format(Locale.ROOT, "%,d", count);
    }

    private static String compact(long count) {
        if (count < 1000) return Long.toString(count);
        double scale = count >= 1_000_000_000 ? 1e9 : count >= 1_000_000 ? 1e6 : 1e3;
        String suffix = scale == 1e9 ? "B" : scale == 1e6 ? "M" : "K";
        return String.format(Locale.ROOT, "%.1f", count / scale).replace(".0", "") + suffix;
    }
}
