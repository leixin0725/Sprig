package com.sprig.bootstrap;

/**
 * 阶段 00 技术验证启动入口（不继承 JavaFX Application，支持类路径直接运行）。
 */
public final class ProbeLauncher {

    private ProbeLauncher() {
    }

    public static void main(String[] args) {
        System.out.println("Sprig ProbeLauncher ready (Java " + Runtime.version() + ")");
    }
}
