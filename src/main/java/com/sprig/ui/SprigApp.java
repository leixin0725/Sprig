package com.sprig.ui;

import com.sprig.bootstrap.SprigContext;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.stage.Stage;

import java.util.Objects;

/**
 * Sprig 桌面应用 JavaFX 主入口，由 SprigLauncher 或 PreviewLauncher 注入上下文。
 */
public final class SprigApp extends Application {

    private static volatile SprigContext configuredContext;
    private static volatile boolean smokeExit;
    private MainWindow root;

    public static void configure(SprigContext context, boolean exitAfterStart) {
        configuredContext = Objects.requireNonNull(context, "context must not be null");
        smokeExit = exitAfterStart;
    }

    @Override
    public void start(Stage stage) {
        SprigContext ctx = configuredContext;
        if (ctx == null) {
            throw new IllegalStateException("SprigContext must be configured before launching SprigApp");
        }
        ThemeManager themeManager = new ThemeManager(ctx.settingsService().getSettings().theme());
        WorkbenchState state = new WorkbenchState(ctx.workbench());
        root = new MainWindow(
                ctx.workspaceService(),
                ctx.topicTreeService(),
                ctx.fileService(),
                ctx.referenceService(),
                ctx.chatService(),
                ctx.settingsService(),
                themeManager,
                ctx.modeLabel(), state);
        stage.initStyle(javafx.stage.StageStyle.UNDECORATED);
        Scene scene = new Scene(root.scaledView());
        root.installWindowBar(stage, scene);
        var bounds = javafx.stage.Screen.getPrimary().getVisualBounds();
        stage.setWidth(Math.min(bounds.getWidth(), state.width()));
        stage.setHeight(Math.min(bounds.getHeight(), state.height()));
        themeManager.attachScene(scene);
        stage.setTitle("Sprig v0.1");
        stage.setMinWidth(780);
        stage.setMinHeight(520);
        stage.setScene(scene);
        stage.setOnCloseRequest(e -> {
            if (!root.bench.canLeave()) e.consume();
        });
        stage.show();

        if (smokeExit) {
            // 预览也要等工作区异步加载完毕，才能发现初始化错误。
            root.disabledProperty().addListener((o, old, disabled) -> {
                if (!disabled) Platform.runLater(stage::close);
            });
        }
    }

    @Override
    public void stop() {
        if (root != null) root.stop();
        if (configuredContext != null) {
            configuredContext.close();
        }
    }
}
