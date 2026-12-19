package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * XLSX 容器入口校验：区分 ZIP 魔数、OLE 加密容器与普通损坏文件，拒绝越界/压缩炸弹/DOCTYPE，
 * 识别宏、ActiveX、嵌入对象等活动内容，并清点外部链接、媒体与关系条目。
 * 读取与概览允许带活动内容的工作簿（仅标记 activeContent），写入一律由适配器拒绝。
 */
final class XlsxContainer {

    private XlsxContainer() {
    }

    record Info(boolean activeContent, boolean macroContent, Set<String> activityHits,
                int externalLinks, int externalLinkParts, int externalRelationships,
                int mediaEntries, int relEntries, int entryCount) {
    }

    static Info require(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("文件不存在或不可访问: " + (file == null ? "" : file.getFileName()));
        }
        if (ContainerSecurity.looksLikeOle(file)) {
            if (containsEncryptedMarker(file)) {
                throw new SprigException("文件已加密：检测到 OOXML 加密容器（EncryptedPackage/EncryptionInfo），不是有效 XLSX；请先解除密码保护后再使用");
            }
            throw new SprigException("文件不是有效 XLSX：检测到 OLE 复合容器（可能已加密，或为旧版 .xls 改扩展名）；请解除加密或另存为未加密的 .xlsx");
        }
        if (!ContainerSecurity.looksLikeZip(file)) {
            throw new SprigException("文件不是有效 XLSX（可能已加密、损坏或扩展名与实际格式不符）：缺少 ZIP 容器魔数");
        }
        ContainerSecurity.ZipReport report = ContainerSecurity.scanZip(file);
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            List<String> names = new ArrayList<>();
            int mediaEntries = 0;
            int relEntries = 0;
            int externalParts = 0;
            int externalRelationships = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                names.add(name);
                if (name.startsWith("xl/media/")) {
                    mediaEntries++;
                }
                if (name.endsWith(".rels")) {
                    relEntries++;
                    try (InputStream in = zip.getInputStream(entry)) {
                        externalRelationships += XlsxArchiveShape.countExternalRelationships(
                                new String(in.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
                if (XlsxArchiveShape.isExternalLinkPart(name)) {
                    externalParts++;
                }
            }
            if (!names.contains("[Content_Types].xml") || !names.contains("xl/workbook.xml")) {
                throw new SprigException("文件不是有效 XLSX：缺少 xl/workbook.xml 或 [Content_Types].xml"
                        + "（可能是其他 OOXML 文档、已加密或文件损坏）");
            }
            return new Info(report.activeContent(), report.macroContent(), report.activityHits(),
                    externalParts + externalRelationships, externalParts, externalRelationships,
                    mediaEntries, relEntries, names.size());
        } catch (IOException ex) {
            throw new SprigException("无法读取 XLSX 压缩容器: " + ex.getMessage(), ex);
        }
    }

    private static boolean containsEncryptedMarker(Path file) {
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            return scanEncryptedMarker(fs.getRoot(), 0);
        } catch (IOException | RuntimeException ex) {
            return false;
        }
    }

    private static boolean scanEncryptedMarker(DirectoryEntry dir, int depth) throws IOException {
        if (depth > 8) {
            return false;
        }
        Iterator<Entry> entries = dir.getEntries();
        while (entries.hasNext()) {
            Entry entry = entries.next();
            String name = entry.getName().toLowerCase(Locale.ROOT);
            if (name.contains("encryptedpackage") || name.contains("encryptioninfo")) {
                return true;
            }
            if (entry instanceof DirectoryEntry child && scanEncryptedMarker(child, depth + 1)) {
                return true;
            }
        }
        return false;
    }
}
