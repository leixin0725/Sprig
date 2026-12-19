package com.sprig.document.legacy.slide;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;

/**
 * 旧版 PPT（OLE 复合文档）边界：校验 OLE 魔数、识别加密容器、调用 {@link ContainerSecurity#detectOleMacros}
 * 只读判定宏/嵌入对象，并把 HSLF 解析异常统一转换为带原因链的中文 {@link SprigException}。不执行任何宏或嵌入代码。
 */
final class LegacyPptFile {

    record Validated(boolean activeContent) {
    }

    private LegacyPptFile() {
    }

    static Validated validate(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("旧版 PPT 文件不存在或不可访问: " + (file == null ? "" : file.getFileName()));
        }
        if (!ContainerSecurity.looksLikeOle(file)) {
            if (ContainerSecurity.looksLikeZip(file)) {
                throw new SprigException("文件内容是 ZIP 容器，不是旧版 PPT（OLE 复合文档）；如为 PPTX 请使用 PPTX 适配器，并确认扩展名与实际格式一致");
            }
            throw new SprigException("不是有效的旧版 PPT：缺少 OLE 复合文档魔数（扩展名与实际格式不符或文件已损坏）");
        }
        inspectEncryption(file);
        boolean macros;
        try {
            macros = ContainerSecurity.detectOleMacros(file);
        } catch (SprigException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new SprigException("旧版 PPT 宏/活动内容检查失败: " + friendly(ex), ex);
        }
        return new Validated(macros);
    }

    static HSLFSlideShow open(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return new HSLFSlideShow(in);
        } catch (EncryptedDocumentException ex) {
            throw new SprigException("旧版 PPT 已加密，无法读取；请先在 PowerPoint 中取消密码保护后重试", ex);
        } catch (IOException | RuntimeException ex) {
            String message = friendly(ex);
            if (message.toLowerCase(Locale.ROOT).contains("encrypt")) {
                throw new SprigException("旧版 PPT 已加密，无法读取；请先在 PowerPoint 中取消密码保护后重试", ex);
            }
            throw new SprigException("旧版 PPT 损坏或不是有效的 PowerPoint 演示文稿: " + message, ex);
        }
    }

    private static void inspectEncryption(Path file) {
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            if (looksEncrypted(fs.getRoot())) {
                throw new SprigException("旧版 PPT 已加密，暂不支持读取；请先在 PowerPoint 中取消密码保护后重试");
            }
        } catch (SprigException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("旧版 PPT 容器损坏或无法识别: " + friendly(ex), ex);
        }
    }

    private static boolean looksEncrypted(DirectoryEntry root) {
        boolean encryptionInfo = false;
        boolean officeDocument = false;
        Iterator<Entry> entries = root.getEntries();
        while (entries.hasNext()) {
            String name = entries.next().getName().toUpperCase(Locale.ROOT);
            if (name.startsWith("ENCRYPTED")) {
                return true;
            }
            if (name.equals("ENCRYPTIONINFO")) {
                encryptionInfo = true;
            }
            if (name.equals("POWERPOINT DOCUMENT") || name.equals("WORKBOOK") || name.equals("WORDDOCUMENT")) {
                officeDocument = true;
            }
        }
        // 典型加密 OOXML 只有 EncryptionInfo + EncryptedPackage；没有可读的 PowerPoint Document 流时直接按加密拒绝。
        return encryptionInfo && !officeDocument;
    }

    static String friendly(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
