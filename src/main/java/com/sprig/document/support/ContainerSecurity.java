package com.sprig.document.support;

import com.sprig.application.SprigException;
import org.apache.poi.poifs.filesystem.DirectoryEntry;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * OOXML/ODF/OLE 容器边界检查：限制展开体积、条目数、压缩比和路径穿越，拒绝 XML 外部实体声明，
 * 并识别宏、ActiveX、嵌入对象等活动内容。所有检查只读，不执行容器内任何代码。
 */
public final class ContainerSecurity {

    public static final long MAX_ENTRIES = 5_000;
    public static final long MAX_UNCOMPRESSED_BYTES = 256L * 1024 * 1024;
    public static final long MAX_ENTRY_BYTES = 128L * 1024 * 1024;
    public static final long MAX_COMPRESSION_RATIO = 150;
    private static final Set<String> ACTIVITY_TOKENS = Set.of(
            "vbaproject", "vbadata", "activex", "macros", "_vba_project",
            "basic/", "scripts/", "script/");
    private static final Set<String> SAFE_EMBEDDED_EXTENSIONS = Set.of(".xlsx", ".docx", ".pptx");

    public record ZipReport(int entries, long uncompressedBytes, boolean xmlDoctype, Set<String> activityHits) {
        public boolean activeContent() {
            return !activityHits.isEmpty();
        }

        public boolean macroContent() {
            return activityHits.stream().anyMatch(hit -> hit.contains("vba") || hit.contains("macro"));
        }
    }

    private ContainerSecurity() {
    }

    public static ZipReport scanZip(Path file) {
        int count = 0;
        long total = 0;
        boolean doctype = false;
        Set<String> hits = new TreeSet<>();
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                count++;
                if (count > MAX_ENTRIES) {
                    throw new SprigException("文档容器条目超过上限 " + MAX_ENTRIES + "，已拒绝");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("..") || name.contains(":")) {
                    throw new SprigException("文档容器包含越界条目: " + name);
                }
                String lower = name.toLowerCase(Locale.ROOT);
                for (String token : ACTIVITY_TOKENS) {
                    if (lower.contains(token)) {
                        hits.add(token);
                    }
                }
                if (lower.contains("embeddings/") || lower.contains("oleobject")) {
                    String activity = inspectEmbedded(zip, entry, lower);
                    if (activity != null) {
                        hits.add(activity);
                    }
                }
                if (entry.isDirectory()) {
                    continue;
                }
                long size = entry.getSize();
                if (size < 0) {
                    // 未知大小条目通过受限读取统计，防止伪造大小绕过总量限制。
                    size = 0;
                }
                if (size > MAX_ENTRY_BYTES) {
                    throw new SprigException("文档容器内单个条目过大，已拒绝: " + name);
                }
                total += size;
                if (total > MAX_UNCOMPRESSED_BYTES) {
                    throw new SprigException("文档容器展开后超过 " + (MAX_UNCOMPRESSED_BYTES / 1024 / 1024)
                            + " MiB 上限，已拒绝");
                }
                long compressed = entry.getCompressedSize();
                if (compressed > 8192 && size / Math.max(1, compressed) > MAX_COMPRESSION_RATIO) {
                    throw new SprigException("文档容器压缩比异常，可能为压缩炸弹: " + name);
                }
                if (lower.endsWith(".xml") || lower.endsWith(".rels") || lower.endsWith(".rdf")) {
                    if (hasDoctypeOrEntity(zip, entry)) {
                        doctype = true;
                    }
                }
            }
            if (doctype) {
                throw new SprigException("文档 XML 包含 DOCTYPE 或外部实体声明，已拒绝解析");
            }
            return new ZipReport(count, total, false, hits);
        } catch (IOException ex) {
            throw new SprigException("无法读取文档容器: " + ex.getMessage(), ex);
        }
    }

    private static boolean hasDoctypeOrEntity(ZipFile zip, ZipEntry entry) throws IOException {
        byte[] buffer = new byte[8 * 1024];
        long total = 0;
        String tail = "";
        try (InputStream in = zip.getInputStream(entry)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read == 0) continue;
                total += read;
                if (total > MAX_ENTRY_BYTES) {
                    throw new SprigException("文档容器内 XML 条目过大，已拒绝: " + entry.getName());
                }
                String chunk = tail + new String(buffer, 0, read, StandardCharsets.ISO_8859_1)
                        .toUpperCase(Locale.ROOT);
                if (chunk.contains("<!DOCTYPE") || chunk.contains("<!ENTITY")) {
                    return true;
                }
                tail = chunk.substring(Math.max(0, chunk.length() - 16));
            }
        }
        return false;
    }

    /**
     * 嵌入对象分两类：图表常用的 OOXML 数据工作簿（xlsx/docx/pptx）允许通过，但仍递归检查其中是否夹带宏/ActiveX；
     * OLE 二进制嵌入、可执行体、宏启用工作簿与无法识别的嵌入载荷按活动内容处理。
     */
    private static String inspectEmbedded(ZipFile zip, ZipEntry entry, String lowerName) throws IOException {
        String extension = "";
        int dot = lowerName.lastIndexOf('.');
        if (dot >= 0) {
            extension = lowerName.substring(dot);
        }
        if (!SAFE_EMBEDDED_EXTENSIONS.contains(extension)) {
            return "embedded-object";
        }
        byte[] bytes;
        try (InputStream in = zip.getInputStream(entry)) {
            bytes = in.readNBytes((int) Math.min(MAX_ENTRY_BYTES, 64L * 1024 * 1024) + 1);
        }
        if (bytes.length > 64 * 1024 * 1024 || (bytes.length >= 2 && bytes[0] == 'M' && bytes[1] == 'Z')) {
            return "embedded-object";
        }
        if (bytes.length < 4 || bytes[0] != 'P' || bytes[1] != 'K') {
            return "embedded-object";
        }
        int nestedEntries = 0;
        long nestedTotal = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            ZipEntry nested;
            while ((nested = zis.getNextEntry()) != null) {
                if (++nestedEntries > 2_000) {
                    return "embedded-object";
                }
                String nestedName = nested.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
                for (String token : Set.of("vbaproject", "vbadata", "activex", "macros", "_vba_project",
                        "basic/", "scripts/")) {
                    if (nestedName.contains(token)) {
                        return "embedded-" + token;
                    }
                }
                byte[] buffer = new byte[8 * 1024];
                String tail = "";
                int read;
                while ((read = zis.read(buffer)) >= 0) {
                    if (read == 0) continue;
                    nestedTotal += read;
                    if (nestedTotal > 64L * 1024 * 1024) {
                        return "embedded-object";
                    }
                    if (nestedName.endsWith(".xml") || nestedName.endsWith(".rels")) {
                        String chunk = tail + new String(buffer, 0, read, StandardCharsets.ISO_8859_1)
                                .toUpperCase(Locale.ROOT);
                        if (chunk.contains("<!DOCTYPE") || chunk.contains("<!ENTITY")) {
                            return "embedded-xml-entity";
                        }
                        tail = chunk.substring(Math.max(0, chunk.length() - 16));
                    }
                }
            }
        }
        return null;
    }

    /** 扫描 OLE 目录树，识别宏存储（_VBA_PROJECT_CUR / VBA / Macros）；只读打开，不执行嵌入对象。 */
    public static boolean detectOleMacros(Path file) {
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            return scanOle(fs.getRoot(), 0);
        } catch (IOException ex) {
            throw new SprigException("无法读取旧版 Office 复合文档: " + ex.getMessage(), ex);
        }
    }

    private static boolean scanOle(DirectoryEntry dir, int depth) throws IOException {
        if (depth > 12) {
            return true;
        }
        Iterator<Entry> entries = dir.getEntries();
        while (entries.hasNext()) {
            Entry entry = entries.next();
            String name = entry.getName().toUpperCase(Locale.ROOT);
            if (name.contains("VBA") || name.contains("MACRO") || name.contains("ACTIVEX")
                    || name.contains("EMBEDDING") || name.contains("OBJECTPOOL")) {
                return true;
            }
            if (entry instanceof DirectoryEntry child && scanOle(child, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    public static boolean looksLikeZip(Path file) {
        return hasMagic(file, new byte[]{'P', 'K', 3, 4});
    }

    public static boolean looksLikeOle(Path file) {
        return hasMagic(file, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
                (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1});
    }

    public static boolean looksLikePdf(Path file) {
        return hasMagic(file, new byte[]{'%', 'P', 'D', 'F', '-'});
    }

    public static boolean hasMagic(Path file, byte[] magic) {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(magic.length);
            if (head.length < magic.length) return false;
            for (int i = 0; i < magic.length; i++) {
                if (head[i] != magic[i]) return false;
            }
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    public static void requirePdf(Path file) {
        if (!looksLikePdf(file)) {
            throw new SprigException("文件内容不是有效的 PDF（扩展名与实际格式不符）");
        }
    }

    public static void requireZip(Path file) {
        if (!looksLikeZip(file)) {
            throw new SprigException("文件内容不是有效的 ZIP/OOXML/ODF 容器（扩展名与实际格式不符）");
        }
    }

    public static void requireOle(Path file) {
        if (!looksLikeOle(file)) {
            throw new SprigException("文件内容不是有效的旧版 Office 复合文档（扩展名与实际格式不符）");
        }
    }
}
