package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xslf.usermodel.XMLSlideShow;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;
import java.util.zip.ZipFile;

/**
 * PPTX 容器边界：ZIP 魔数、OOXML 结构、加密 OLE 容器与 {@link ContainerSecurity#scanZip} 安全检查，
 * 并统一把 POI 解析异常转换为带原因链的中文 {@link SprigException}。只读打开，不执行文档内任何代码。
 */
final class PptxContainer {

    record Validated(ContainerSecurity.ZipReport zip, boolean activeContent) {
    }

    private PptxContainer() {
    }

    static Validated validate(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("PPTX 文件不存在或不可访问: " + (file == null ? "" : file.getFileName()));
        }
        if (!ContainerSecurity.looksLikeZip(file)) {
            throw notZip(file);
        }
        ContainerSecurity.ZipReport report = ContainerSecurity.scanZip(file);
        if (!hasPresentationEntry(file)) {
            throw new SprigException("不是有效的 PPTX 演示文稿：ZIP 容器缺少 ppt/presentation.xml（扩展名与实际格式不符）");
        }
        return new Validated(report, report.activeContent());
    }

    static XMLSlideShow open(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return new XMLSlideShow(in);
        } catch (EncryptedDocumentException ex) {
            throw new SprigException("PPTX 已加密，无法读取；请先在 PowerPoint 中取消密码保护后重试", ex);
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("PPTX 文件损坏或无法解析: " + friendly(ex), ex);
        }
    }

    /** 校验并打开；调用方负责关闭返回的演示文稿。 */
    static XMLSlideShow openValidated(Path file, Validated validated) {
        return open(file);
    }

    private static SprigException notZip(Path file) {
        if (ContainerSecurity.looksLikeOle(file)) {
            if (looksEncryptedOle(file)) {
                return new SprigException("PPTX 已加密（OLE/EncryptedPackage 容器），暂不支持读取或修改；请先在 PowerPoint 中取消密码保护后重试");
            }
            return new SprigException("不是有效的 PPTX：文件内容是 OLE 复合文档（可能是旧版 PPT、其他 OLE 文档或扩展名与实际格式不符）");
        }
        return new SprigException("不是有效的 PPTX：缺少 ZIP 容器魔数（扩展名与实际格式不符或文件已损坏）");
    }

    private static boolean looksEncryptedOle(Path file) {
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            boolean encryptionInfo = false;
            boolean officeDocument = false;
            DirectoryEntry root = fs.getRoot();
            Iterator<Entry> entries = root.getEntries();
            while (entries.hasNext()) {
                String name = entries.next().getName().toUpperCase(Locale.ROOT);
                if (name.startsWith("ENCRYPTED")) {
                    return true;
                }
                if (name.equals("ENCRYPTIONINFO")) {
                    encryptionInfo = true;
                }
                if (name.equals("POWERPOINT DOCUMENT") || name.equals("WORDDOCUMENT") || name.equals("WORKBOOK")) {
                    officeDocument = true;
                }
            }
            // 部分加密 OOXML 只暴露 EncryptionInfo 与 EncryptedPackage；若没有可读的 Office 主文档流则按加密拒绝。
            return encryptionInfo && !officeDocument;
        } catch (IOException | RuntimeException ex) {
            throw new SprigException("无法识别 OLE 容器（可能已加密或损坏）: " + friendly(ex), ex);
        }
    }

    private static boolean hasPresentationEntry(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile())) {
            return zip.getEntry("ppt/presentation.xml") != null;
        } catch (IOException ex) {
            throw new SprigException("无法读取 PPTX 容器: " + friendly(ex), ex);
        }
    }

    static String friendly(Throwable ex) {
        String message = ex.getMessage();
        return message == null || message.isBlank() ? ex.getClass().getSimpleName() : message;
    }
}
