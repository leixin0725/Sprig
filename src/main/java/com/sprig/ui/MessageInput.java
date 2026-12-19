package com.sprig.ui;

import javafx.application.Platform;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.*;
import javafx.scene.text.Text;

import java.util.function.Consumer;

/** 主页和话题共享编辑、模型选择与提交行为，各自维护草稿和附件。 */
class MessageInput extends VBox {
    private static final PseudoClass EXPANDED = PseudoClass.getPseudoClass("expanded");
    final TextArea input = new TextArea();
    final FlowPane chips = new FlowPane(4, 4);
    final Button submit;
    final HBox bar = new HBox(4);
    private final MainWindow window;
    private final ModelMenu menu;
    private final Runnable listener = () -> Platform.runLater(this::refreshMenu);
    boolean disposed;
    boolean busy;

    MessageInput(MainWindow window, String workspaceId, String prompt, Consumer<String> send, Button... actions) {
        this.window = window;
        getStyleClass().add("composer");
        input.setPromptText(prompt);
        input.setWrapText(true);
        input.setPrefRowCount(1);
        submit = Icons.button("arrow-up", "发送 (Ctrl+Enter)", () -> send.accept(input.getText()));
        submit.getStyleClass().add("primary-button");
        menu = new ModelMenu(window, workspaceId);
        Region space = new Region();
        HBox.setHgrow(space, Priority.ALWAYS);
        bar.getChildren().addAll(actions);
        bar.getChildren().addAll(menu, space, submit);
        bar.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(chips, input, bar);
        input.textProperty().addListener(o -> resizeInput());
        input.fontProperty().addListener(o -> resizeInput());
        input.widthProperty().addListener(o -> resizeInput());
        input.addEventFilter(KeyEvent.KEY_PRESSED, this::keyPressed);
        window.settingsService.addListener(listener);
    }

    private void refreshMenu() {
        if (!disposed) menu.refresh();
    }

    void dispose() {
        disposed = true;
        window.settingsService.removeListener(listener);
    }

    private void keyPressed(KeyEvent event) {
        if (event.getCode() == KeyCode.ENTER && event.isControlDown()) {
            event.consume();
            if (!busy) submit.fire();
        }
    }

    private void resizeInput() {
        Text text = new Text(input.getText() + " ");
        text.setFont(input.getFont());
        double em = input.getFont().getSize();
        text.setWrappingWidth(Math.max(3 * em, input.getWidth() - 2 * em));
        double limit = 11 * em;
        double height = Math.clamp(text.getLayoutBounds().getHeight() + 1.5 * em, 3 * em, limit);
        input.setPrefHeight(Math.ceil(height));
        input.pseudoClassStateChanged(EXPANDED, height >= limit);
    }
}
