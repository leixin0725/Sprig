package com.sprig.bootstrap;

import com.sprig.ui.SprigApp;
import javafx.application.Application;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 离线预览启动入口：使用临时目录与假模型，不依赖网络、密钥或既有本机数据。
 */
public final class PreviewLauncher {

    private PreviewLauncher() {
    }

    public static void main(String[] args) throws IOException {
        boolean smokeExit = Arrays.asList(args).contains("--smoke-exit");
        Path previewDir = Files.createTempDirectory("sprig-preview-");
        SprigContext context = SprigContext.createPreview(previewDir);
        SprigApp.configure(context, smokeExit);
        Application.launch(SprigApp.class, args);
    }
}
