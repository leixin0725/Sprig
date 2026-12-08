package com.sprig.bootstrap;

import com.sprig.ui.SprigApp;
import javafx.application.Application;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * 正式应用启动入口（不继承 Application，支持类路径与 jpackage 启动）。
 */
public final class SprigLauncher {

    private SprigLauncher() {
    }

    public static void main(String[] args) {
        boolean smokeExit = Arrays.asList(args).contains("--smoke-exit");
        Path dataDir = smokeExit
                ? Paths.get(System.getProperty("java.io.tmpdir"), "sprig-smoke-prod")
                : Paths.get(System.getProperty("user.home"), ".sprig");
        SprigContext context = SprigContext.createProduction(dataDir);
        SprigApp.configure(context, smokeExit);
        Application.launch(SprigApp.class, args);
    }
}
