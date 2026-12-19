package com.sprig.application;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 用户显式点击来源时，用本机默认应用打开已校验的工作区原件。
 * 仅使用 Desktop.open，不拼接 shell、不更改关联、不提供任意协议；Agent 工具不调用本服务。
 */
public final class ExternalOpenService {

    public record OpenResult(boolean success, boolean unsupported, String message, Path folder) {
        public static OpenResult ok(Path file) {
            return new OpenResult(true, false, "已交给默认应用打开: " + file.getFileName(), file.getParent());
        }

        public static OpenResult fail(boolean unsupported, String message, Path folder) {
            return new OpenResult(false, unsupported, message, folder);
        }
    }

    private final WorkspaceFileService files;

    public ExternalOpenService(WorkspaceFileService files) {
        this.files = files;
    }

    public OpenResult openInDefaultApp(String workspaceId, String relativePath) {
        Path file;
        try {
            file = files.resolveManagedPath(workspaceId, relativePath);
        } catch (RuntimeException ex) {
            return OpenResult.fail(false, ex.getMessage(), null);
        }
        if (!Files.isRegularFile(file)) {
            return OpenResult.fail(false, "文件不存在或已移动，无法打开: " + relativePath, file.getParent());
        }
        return open(file);
    }

    /** 返回已校验原件的绝对路径，供“复制路径”使用。 */
    public Path absolutePath(String workspaceId, String relativePath) {
        return files.resolveManagedPath(workspaceId, relativePath).toAbsolutePath();
    }

    public OpenResult openFolder(String workspaceId, String relativePath) {
        Path file;
        try {
            file = files.resolveManagedPath(workspaceId, relativePath);
        } catch (RuntimeException ex) {
            return OpenResult.fail(false, ex.getMessage(), null);
        }
        Path folder = Files.isDirectory(file) ? file : file.getParent();
        if (folder == null || !Files.isDirectory(folder)) {
            return OpenResult.fail(false, "所在目录不存在: " + relativePath, null);
        }
        return open(folder);
    }

    private static OpenResult open(Path target) {
        Desktop desktop;
        try {
            if (!Desktop.isDesktopSupported()) {
                return OpenResult.fail(true, "当前系统不支持默认应用打开，请复制路径后手动打开", target.toAbsolutePath().getParent());
            }
            desktop = Desktop.getDesktop();
            if (!desktop.isSupported(Desktop.Action.OPEN)) {
                return OpenResult.fail(true, "当前桌面环境不支持默认应用打开，请复制路径后手动打开", target.toAbsolutePath().getParent());
            }
        } catch (RuntimeException ex) {
            return OpenResult.fail(true, "当前桌面环境不支持默认应用打开，请复制路径后手动打开", target.toAbsolutePath().getParent());
        }
        try {
            desktop.open(target.toFile());
            return OpenResult.ok(target);
        } catch (IOException | RuntimeException ex) {
            String hint = ex.getMessage() == null ? "" : "（" + ex.getMessage() + "）";
            return OpenResult.fail(false, "无法用默认应用打开，可能没有可用关联程序" + hint
                    + "。可复制路径或打开所在目录。", target.toAbsolutePath().getParent());
        }
    }
}
