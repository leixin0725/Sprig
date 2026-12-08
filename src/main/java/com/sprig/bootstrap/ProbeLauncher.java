package com.sprig.bootstrap;

import com.sprig.ui.ProbeApp;
import javafx.application.Application;

/**
 * 阶段 00 技术验证启动入口（不继承 JavaFX Application，支持类路径直接运行）。
 */
public final class ProbeLauncher {

    private ProbeLauncher() {
    }

    public static void main(String[] args) {
        for (String arg : args) {
            if ("--smoke-exit".equals(arg)) {
                ProbeApp.setSmokeExit(true);
            }
        }
        Application.launch(ProbeApp.class, args);
    }
}
