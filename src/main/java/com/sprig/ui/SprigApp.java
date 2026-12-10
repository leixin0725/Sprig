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
        MainWindow root = new MainWindow(
                ctx.workspaceService(),
                ctx.topicTreeService(),
                ctx.fileService(),
                ctx.referenceService(),
                ctx.chatService(),
                ctx.settingsService(),
                themeManager,
                ctx.modeLabel());
        Scene scene = new Scene(root, 1240, 760);
        themeManager.attachScene(scene);
        stage.setTitle("Sprig v0.1");
        stage.setMinWidth(780);
        stage.setMinHeight(520);
        stage.setScene(scene);
        stage.show();

        if (smokeExit) {
            Platform.runLater(stage::close);
        }
    }

    @Override
    public void stop() {
        if (configuredContext != null) {
            configuredContext.close();
        }
    }
}
