package com.sprig.ui;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Stage;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 阶段 00 JavaFX 交互探针窗口：验证后台流式更新、原文复制、结束后 Markdown/表格渲染、双主题与 WebView 限制。
 */
public final class ProbeApp extends Application {

    private static final String SAMPLE_MARKDOWN = """
            # Sprig 阶段 00 渲染验证

            支持**粗体**、*斜体*、`行内代码` 与[外部链接](https://example.com)。

            > 引用块保留原文空白与结构。

            | 项目 | 状态 | 说明 |
            | --- | --- | --- |
            | JDK 21 | 已通过 | Temurin 21.0.13.1 |
            | SQLite | 已通过 | 外键与中文 instr |

            <script>alert('xss')</script>
            """;

    private static volatile boolean smokeExit = false;

    private final MarkdownRenderService renderService = new MarkdownRenderService();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sprig-ui-probe");
        t.setDaemon(true);
        return t;
    });

    private MarkdownRenderService.Theme currentTheme = MarkdownRenderService.Theme.LIGHT;
    private String currentMarkdown = SAMPLE_MARKDOWN;

    public static void setSmokeExit(boolean value) {
        smokeExit = value;
    }

    @Override
    public void start(Stage stage) {
        TextArea rawArea = new TextArea(SAMPLE_MARKDOWN);
        rawArea.setEditable(false);
        rawArea.setWrapText(true);

        ReadingFonts.load();
        WebView webView = new WebView();
        WebEngine engine = webView.getEngine();
        // 禁用脚本与外部导航，仅用于本地渲染
        engine.setJavaScriptEnabled(false);
        engine.locationProperty().addListener((obs, oldLoc, newLoc) -> {
            if (newLoc != null && !newLoc.isBlank() && !"about:blank".equals(newLoc)) {
                Platform.runLater(() -> engine.loadContent(renderService.renderFullDocument(currentMarkdown, currentTheme)));
            }
        });

        Label statusLabel = new Label("就绪");
        Button streamBtn = new Button("模拟流式");
        Button copyBtn = new Button("复制原文");
        ToggleButton themeBtn = new ToggleButton("切换深色");

        streamBtn.setOnAction(e -> runSimulatedStream(rawArea, engine, statusLabel, streamBtn));
        copyBtn.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(rawArea.getText());
            Clipboard.getSystemClipboard().setContent(content);
            statusLabel.setText("已复制原文");
        });
        themeBtn.setOnAction(e -> {
            currentTheme = themeBtn.isSelected()
                    ? MarkdownRenderService.Theme.DARK
                    : MarkdownRenderService.Theme.LIGHT;
            themeBtn.setText(themeBtn.isSelected() ? "切换浅色" : "切换深色");
            engine.loadContent(renderService.renderFullDocument(currentMarkdown, currentTheme));
        });

        HBox toolbar = new HBox(10, streamBtn, copyBtn, themeBtn, statusLabel);
        toolbar.setPadding(new Insets(10));

        SplitPane splitPane = new SplitPane(rawArea, webView);
        splitPane.setDividerPositions(0.45);

        BorderPane root = new BorderPane();
        root.setTop(toolbar);
        root.setCenter(splitPane);

        engine.loadContent(renderService.renderFullDocument(currentMarkdown, currentTheme));

        Scene scene = new Scene(root, 960, 620);
        stage.setTitle("Sprig 阶段 00 · 阅读与交互探针");
        stage.setScene(scene);
        stage.show();

        if (smokeExit) {
            Platform.runLater(stage::close);
        }
    }

    private void runSimulatedStream(TextArea rawArea, WebEngine engine, Label statusLabel, Button streamBtn) {
        streamBtn.setDisable(true);
        rawArea.clear();
        statusLabel.setText("流式输出中...");
        List<String> chunks = List.of(
                "# 流式更新验证\n\n",
                "第一段内容正在**逐块**到达。\n\n",
                "| 指标 | 结果 |\n| --- | --- |\n| 线程安全 | Platform.runLater |\n");

        executor.submit(() -> {
            StringBuilder buffer = new StringBuilder();
            for (String chunk : chunks) {
                try {
                    Thread.sleep(60);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
                buffer.append(chunk);
                String snapshot = buffer.toString();
                Platform.runLater(() -> rawArea.setText(snapshot));
            }
            String finalText = buffer.toString();
            Platform.runLater(() -> {
                currentMarkdown = finalText;
                engine.loadContent(renderService.renderFullDocument(currentMarkdown, currentTheme));
                statusLabel.setText("流式完成，已渲染");
                streamBtn.setDisable(false);
            });
        });
    }

    @Override
    public void stop() {
        executor.shutdownNow();
    }
}
