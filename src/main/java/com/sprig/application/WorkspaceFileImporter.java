package com.sprig.application;

import com.sprig.domain.document.DocumentFormat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * 工作区文件导入：文本保持 UTF-8 校验与覆盖保护；常用文件流式复制到受控临时文件，经后缀、魔数、容器与宏检查后再原子提交。
 */
final class WorkspaceFileImporter {

    private final WorkspaceFileService files;

    WorkspaceFileImporter(WorkspaceFileService files) {
        this.files = Objects.requireNonNull(files);
    }

    WorkspaceFileService.WorkspaceFileEntry importFile(String workspaceId, String targetRelativeDir, Path source) {
        Objects.requireNonNull(source, "externalSource must not be null");
        String fileName = source.getFileName() == null ? "" : source.getFileName().toString();
        if (DocumentFormat.isMacroEnabledExtension(fileName)) {
            throw new SprigException("不支持宏启用扩展（docm/xlsm/pptm 等）: " + fileName);
        }
        if (WorkspaceFileService.isSupportedTextFile(fileName)) {
            return importText(workspaceId, targetRelativeDir, source, fileName);
        }
        DocumentFormat format = DocumentFormat.fromFileName(fileName)
                .orElseThrow(() -> new SprigException("不支持该文件格式: " + fileName));
        return importDocument(workspaceId, targetRelativeDir, source, fileName, format);
    }

    private WorkspaceFileService.WorkspaceFileEntry importText(
            String workspaceId, String targetRelativeDir, Path source, String fileName) {
        String content = WorkspaceFileService.readImportSource(source);
        Path wsRoot = files.workspaceRoot(workspaceId);
        Path dir = importDirectory(wsRoot, targetRelativeDir);
        String relDir = wsRoot.relativize(dir).toString().replace('\\', '/');
        for (int n = 1; ; n++) {
            String candidate = n == 1 ? fileName : numbered(fileName, n);
            try {
                return files.writeResolved(wsRoot, workspaceId, relDir + "/" + candidate, content, null, true);
            } catch (SprigException ex) {
                if (!(ex.getCause() instanceof FileAlreadyExistsException)) {
                    throw ex;
                }
            }
        }
    }

    private WorkspaceFileService.WorkspaceFileEntry importDocument(
            String workspaceId, String targetRelativeDir, Path source, String fileName, DocumentFormat format) {
        DocumentService docs = files.documentService();
        if (docs == null) {
            throw new SprigException("文档服务尚未装配，无法导入常用文件");
        }
        validateBasic(source, fileName);
        docs.validateExternalImport(source, fileName);
        Path wsRoot = files.workspaceRoot(workspaceId);
        Path dir = importDirectory(wsRoot, targetRelativeDir);
        Path staging = null;
        try {
            Files.createDirectories(dir);
            staging = Files.createTempDirectory(wsRoot, ".sprig-import-");
            Path temp = staging.resolve("upload" + extensionOf(format, fileName));
            copyLimited(source, temp);
            docs.validateImported(temp, fileName);
            for (int n = 1; ; n++) {
                String candidate = n == 1 ? fileName : numbered(fileName, n);
                Path target = dir.resolve(candidate).normalize();
                if (!target.startsWith(dir)) {
                    throw new SprigException("导入目标越界: " + candidate);
                }
                try {
                    Files.move(temp, target);
                    return files.entryFor(wsRoot, target);
                } catch (FileAlreadyExistsException ex) {
                    if (n > 9999) {
                        throw new SprigException("同名文件过多，无法导入: " + fileName);
                    }
                }
            }
        } catch (IOException ex) {
            throw new SprigException("导入文件失败: " + ex.getMessage(), ex);
        } finally {
            deleteTree(staging);
        }
    }

    /** 新建工作区前的预检：不创建目录，不保留副本；文本仍做完整 UTF-8 校验。 */
    void validate(Path source) {
        Objects.requireNonNull(source, "externalSource must not be null");
        String fileName = source.getFileName() == null ? "" : source.getFileName().toString();
        if (DocumentFormat.isMacroEnabledExtension(fileName)) {
            throw new SprigException("不支持宏启用扩展（docm/xlsm/pptm 等）: " + fileName);
        }
        if (WorkspaceFileService.isSupportedTextFile(fileName)) {
            WorkspaceFileService.readImportSource(source);
            return;
        }
        if (DocumentFormat.fromFileName(fileName).isEmpty()) {
            throw new SprigException("不支持该文件格式: " + fileName);
        }
        DocumentService docs = files.documentService();
        if (docs == null) {
            throw new SprigException("文档服务尚未装配，无法导入常用文件");
        }
        validateBasic(source, fileName);
        docs.validateExternalImport(source, fileName);
    }

    private static void validateBasic(Path source, String fileName) {
        if (!Files.isRegularFile(source)) {
            throw new SprigException("导入源文件不存在: " + fileName);
        }
        try {
            if (Files.size(source) > WorkspaceFileService.MAX_IMPORT_BYTES) {
                throw new SprigException("文件超过 " + (WorkspaceFileService.MAX_IMPORT_BYTES / 1024 / 1024)
                        + " MiB 导入上限: " + fileName);
            }
            rejectExecutable(source, fileName);
        } catch (IOException ex) {
            throw new SprigException("读取导入源失败: " + fileName, ex);
        }
    }

    private static void rejectExecutable(Path source, String fileName) throws IOException {
        byte[] head;
        try (InputStream in = Files.newInputStream(source)) {
            head = in.readNBytes(8);
        }
        if (looksExecutable(head)) {
            throw new SprigException("检测到可执行文件特征，拒绝以文档扩展名导入: " + fileName);
        }
    }

    private static boolean looksExecutable(byte[] head) {
        if (head.length >= 2 && head[0] == 'M' && head[1] == 'Z') return true;
        if (head.length >= 4 && head[0] == 0x7f && head[1] == 'E' && head[2] == 'L' && head[3] == 'F') return true;
        if (head.length >= 2 && head[0] == '#' && head[1] == '!') return true;
        if (head.length >= 4) {
            int magic = ((head[0] & 0xff) << 24) | ((head[1] & 0xff) << 16) | ((head[2] & 0xff) << 8) | (head[3] & 0xff);
            if (magic == 0xCAFEBABE || magic == 0xFEEDFACE || magic == 0xFEEDFACF
                    || magic == 0xCEFAEDFE || magic == 0xCFFAEDFE) {
                return true;
            }
        }
        return false;
    }

    private static void copyLimited(Path source, Path target) throws IOException {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(source);
             OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) continue;
                total += read;
                if (total > WorkspaceFileService.MAX_IMPORT_BYTES) {
                    throw new SprigException("文件超过 " + (WorkspaceFileService.MAX_IMPORT_BYTES / 1024 / 1024)
                            + " MiB 导入上限");
                }
                out.write(buffer, 0, read);
            }
        }
    }

    private Path importDirectory(Path wsRoot, String targetRelativeDir) {
        String raw = targetRelativeDir == null || targetRelativeDir.isBlank() ? "files" : targetRelativeDir.trim();
        raw = raw.replace('\\', '/');
        while (raw.endsWith("/")) raw = raw.substring(0, raw.length() - 1);
        Path dir = WorkspacePathGuard.resolveInside(wsRoot, raw);
        String rel = wsRoot.relativize(dir).toString().replace('\\', '/');
        if (!(rel.equals("files") || rel.startsWith("files/") || rel.startsWith("nodes/"))) {
            throw new SprigException("只能在 files/ 或 nodes/<nodeId>/ 下导入文件: " + targetRelativeDir);
        }
        return dir;
    }

    private static String numbered(String fileName, int index) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) {
            return fileName + " (" + index + ")";
        }
        return fileName.substring(0, dot) + " (" + index + ")" + fileName.substring(dot);
    }

    private static String extensionOf(DocumentFormat format, String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (String ext : format.extensions()) {
            if (lower.endsWith(ext)) {
                return lower.substring(lower.length() - ext.length());
            }
        }
        return ".bin";
    }

    private static void deleteTree(Path staging) {
        if (staging == null || !Files.exists(staging)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(staging)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // 临时目录清理失败不覆盖主流程结果。
                }
            });
        } catch (IOException ignored) {
            // 临时目录清理失败不覆盖主流程结果。
        }
    }
}
