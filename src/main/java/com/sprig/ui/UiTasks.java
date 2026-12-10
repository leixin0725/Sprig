package com.sprig.ui;

import javafx.application.Platform;
import javafx.scene.control.Alert;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 串行读写避免旧工作区的迟到快照覆盖新状态，模型流仍由 ChatService 并发执行。 */
final class UiTasks implements AutoCloseable {
    private final ExecutorService io = Executors.newSingleThreadExecutor(Thread.ofPlatform()
            .daemon().name("sprig-workbench-io").factory());
    private final ThemeManager themes;
    private boolean closed;

    UiTasks(ThemeManager themes) { this.themes = themes; }

    <T> void run(Supplier<T> work, Consumer<T> done) {
        run(work, done, this::error);
    }

    <T> void run(Supplier<T> work, Consumer<T> done, Consumer<Throwable> failed) {
        if (closed) return;
        CompletableFuture.supplyAsync(work, io).whenComplete((value, failure) -> Platform.runLater(() -> {
            if (closed) return;
            if (failure == null) done.accept(value);
            else failed.accept(failure.getCause() == null ? failure : failure.getCause());
        }));
    }

    void error(Throwable failure) {
        Alert alert = new Alert(Alert.AlertType.ERROR, failure.getMessage());
        alert.setHeaderText("操作未完成");
        themes.styleDialog(alert);
        alert.showAndWait();
    }

    @Override public void close() {
        closed = true;
        io.close();
    }
}
