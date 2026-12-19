package com.sprig.document.pdf;

import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.document.support.ContainerSecurity;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * PDF 适配器的公共文件边界：存在性、%PDF- 魔数、加密与损坏翻译、统一保存和异常收口。
 * 错误信息只携带文件名、页码和可执行提示，不写入文档正文。
 */
final class PdfFiles {

    private PdfFiles() {
    }

    static String name(Path file) {
        if (file == null) {
            return "（未提供文件）";
        }
        Path fileName = file.getFileName();
        return fileName == null ? file.toString() : fileName.toString();
    }

    static void requireFormat(DocumentFormat format) {
        if (format != DocumentFormat.PDF) {
            String actual = format == null ? "（未提供）" : format.label();
            throw new SprigException("PDF 适配器只支持 PDF 格式，收到: " + actual);
        }
    }

    /**
     * 严格校验磁盘文件并打开为只读 PDDocument。加密（含仅所有者密码）、空文件、缺魔数与损坏结构都在这里明确拒绝。
     */
    static PDDocument open(Path file) {
        requireReadable(file);
        PDDocument document = null;
        try {
            document = Loader.loadPDF(file.toFile());
            if (document.isEncrypted()) {
                throw new SprigException("PDF 已加密，无法读取或修改；请先解除密码保护后重试: " + name(file));
            }
            if (document.getNumberOfPages() < 1) {
                throw new SprigException("PDF 不包含任何页面，可能已损坏: " + name(file));
            }
            return document;
        } catch (InvalidPasswordException ex) {
            closeQuietly(document);
            throw new SprigException("PDF 已加密，无法读取或修改；请先解除密码保护后重试: " + name(file), ex);
        } catch (IOException | RuntimeException ex) {
            closeQuietly(document);
            if (ex instanceof SprigException sprig) {
                throw sprig;
            }
            String reason = friendly(ex);
            if (mentionsEncryption(reason)) {
                throw new SprigException("PDF 已加密或使用了不支持的加密方式，无法读取；请先解除密码保护后重试: "
                        + name(file) + "；" + reason, ex);
            }
            throw new SprigException("无法解析 PDF（文件可能已损坏）: " + name(file) + "；" + reason, ex);
        }
    }

    /** 写入临时输出或目标文件；tempOutput 已存在时会被覆盖。 */
    static void save(PDDocument document, Path output) {
        if (output == null) {
            throw new SprigException("PDF 输出路径不能为空");
        }
        if (Files.isDirectory(output)) {
            throw new SprigException("PDF 输出路径是目录，无法写入: " + name(output));
        }
        Path parent = output.toAbsolutePath().normalize().getParent();
        if (parent != null && !Files.isDirectory(parent)) {
            throw new SprigException("PDF 输出目录不存在: " + parent.getFileName());
        }
        try (OutputStream stream = Files.newOutputStream(output, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            document.save(stream);
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("写入 PDF 失败: " + name(output) + "；" + friendly(ex), ex);
        }
    }

    static void closeQuietly(PDDocument document) {
        if (document == null) {
            return;
        }
        try {
            document.close();
        } catch (IOException ignored) {
            // 关闭失败不覆盖已经确定的业务错误；文件句柄会在进程回收时释放。
        }
    }

    static SprigException closeFailure(IOException ex, Path file) {
        return new SprigException("关闭 PDF 文件失败: " + name(file) + "；" + friendly(ex), ex);
    }

    /** 统一把适配器内部未预期的运行时异常收口为 SprigException，同时保留原始 cause。 */
    static <T> T guard(String action, String label, Supplier<T> work) {
        try {
            return work.get();
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SprigException(action + " PDF 失败（" + label + "）：" + friendly(ex), ex);
        }
    }

    static String friendly(Throwable ex) {
        if (ex == null) {
            return "未知错误";
        }
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        String flat = message.replace('\r', ' ').replace('\n', ' ').strip();
        return flat.length() > 200 ? flat.substring(0, 200) + "…" : flat;
    }

    private static void requireReadable(Path file) {
        if (file == null) {
            throw new SprigException("PDF 文件路径不能为空");
        }
        if (!Files.exists(file)) {
            throw new SprigException("PDF 文件不存在: " + name(file));
        }
        if (!Files.isRegularFile(file)) {
            throw new SprigException("PDF 路径不是普通文件: " + name(file));
        }
        if (!Files.isReadable(file)) {
            throw new SprigException("PDF 文件不可读: " + name(file));
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException ex) {
            throw new SprigException("无法读取 PDF 文件大小: " + name(file), ex);
        }
        if (size == 0) {
            throw new SprigException("PDF 文件为空，不是有效的 PDF: " + name(file));
        }
        if (!ContainerSecurity.looksLikePdf(file)) {
            throw new SprigException("文件内容不是有效的 PDF（缺少 %PDF- 魔数，可能已损坏或扩展名不符）: " + name(file));
        }
    }

    private static boolean mentionsEncryption(String reason) {
        String lower = reason.toLowerCase(Locale.ROOT);
        return lower.contains("decrypt") || lower.contains("encrypt") || lower.contains("password");
    }
}
