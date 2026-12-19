package com.sprig.ui;

import com.sprig.domain.TopicNode;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.VBox;

import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** 工作区与话题的轻量命名/建枝对话框，以及建枝后的定位、打开与首发编排。 */
final class WorkspaceDialogs {
    private final MainWindow w;

    WorkspaceDialogs(MainWindow w) {
        this.w = w;
    }

    Optional<String> prompt(String title, String value) {
        TextInputDialog dialog = new TextInputDialog(value);
        dialog.setTitle(title);
        dialog.setHeaderText(title);
        w.themeManager.styleDialog(dialog);
        return dialog.showAndWait().filter(v -> !v.isBlank());
    }

    void createChild(TopicNode parent) {
        branchDialog("创建子话题", "子话题", (title, side) -> branch(parent.workspaceId(), null, side,
                () -> new MainWindow.Created(w.topics.createChildNode(parent.workspaceId(), parent.id(), title), null)));
    }

    void branchDialog(String header, String value, BiConsumer<String, Boolean> done) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(header);
        TextField name = new TextField(value);
        CheckBox side = new CheckBox("在右侧分屏打开");
        dialog.getDialogPane().setContent(new VBox(8, name, side));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        w.themeManager.styleDialog(dialog);
        if (dialog.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK) done.accept(name.getText(), side.isSelected());
    }

    void branch(String ws, ContentKey source, boolean side, Supplier<MainWindow.Created> operation) {
        if (source != null) w.bench.pin(source);
        var target = source == null ? w.bench.layout.active : w.bench.layout.owner(source);
        w.tasks.run(operation, result -> w.refreshNodes(ws, () -> {
            if (w.bench.layout.groups().contains(target)) w.bench.layout.active = target;
            w.bench.open(w.topic(result.node().id()), true, side);
            if (result.prompt() != null && w.bench.current() instanceof ChatView view) view.send(result.prompt());
        }));
    }
}
