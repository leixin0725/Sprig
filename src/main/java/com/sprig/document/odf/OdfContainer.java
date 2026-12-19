package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import org.odftoolkit.odfdom.doc.OdfDocument;
import org.odftoolkit.odfdom.pkg.OdfFileDom;
import org.w3c.dom.Element;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * ODF 容器边界：ZIP 魔数、ContainerSecurity.scanZip、mimetype、加密 manifest 与 ODFDOM 加载/保存。
 * 加密与活动内容只在容器/清单层识别，不尝试解密或执行任何嵌入内容。
 */
final class OdfContainer {

    private static final int MAX_MIMETYPE_BYTES = 256;
    private static final int MAX_MANIFEST_BYTES = 8 * 1024 * 1024;
    private static final Map<String, String> KNOWN_MIMES = Map.of(
            OdfKind.ODT.mediaType(), "ODT",
            OdfKind.ODS.mediaType(), "ODS",
            OdfKind.ODP.mediaType(), "ODP",
            "application/vnd.oasis.opendocument.text-template", "OTT",
            "application/vnd.oasis.opendocument.spreadsheet-template", "OTS",
            "application/vnd.oasis.opendocument.presentation-template", "OTP");
    private static final List<String> CORE_ENTRIES = List.of(
            "mimetype", "content.xml", "styles.xml", "settings.xml", "meta.xml", "META-INF/manifest.xml");

    private OdfContainer() {
    }

    /** 已加载的 ODFDOM 文档；close() 释放包内缓存与句柄，必须在读取完毕后调用。 */
    static final class Loaded implements AutoCloseable {
        private final OdfDocument document;
        private final Element contentRoot;
        private final OdfKind kind;
        private final Path file;
        private final ContainerSecurity.ZipReport zipReport;

        private Loaded(OdfDocument document, Element contentRoot, OdfKind kind, Path file,
                       ContainerSecurity.ZipReport zipReport) {
            this.document = document;
            this.contentRoot = contentRoot;
            this.kind = kind;
            this.file = file;
            this.zipReport = zipReport;
        }

        OdfDocument document() {
            return document;
        }

        Element contentRoot() {
            return contentRoot;
        }

        OdfKind kind() {
            return kind;
        }

        Path file() {
            return file;
        }

        ContainerSecurity.ZipReport zipReport() {
            return zipReport;
        }

        OdfFileDom contentDom() {
            return (OdfFileDom) contentRoot.getOwnerDocument();
        }

        boolean activeContent() {
            return zipReport.activeContent();
        }

        @Override
        public void close() {
            try {
                document.close();
            } catch (RuntimeException ex) {
                // 关闭失败不覆盖主流程的读取/修改结果；ODFDOM 包对象随后由 GC 回收。
            }
        }
    }

    static void requireFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("文档文件不存在或不可访问: " + (file == null ? "(null)" : file.getFileName()));
        }
    }

    /** 容器预检：ZIP 魔数、条目/体积/压缩比/DOCTYPE 活动内容、mimetype 与加密 manifest。 */
    static ContainerSecurity.ZipReport preflight(Path file, OdfKind kind) {
        requireFile(file);
        if (!ContainerSecurity.looksLikeZip(file)) {
            throw new SprigException("文件内容不是有效的 " + kind.shortName() + " 文档（缺少 ZIP 容器魔数，扩展名与实际格式不符）");
        }
        ContainerSecurity.ZipReport report = ContainerSecurity.scanZip(file);
        checkMimetype(file, kind);
        checkEncrypted(file, kind);
        return report;
    }

    private static void checkMimetype(Path file, OdfKind kind) {
        byte[] raw = readEntry(file, "mimetype", MAX_MIMETYPE_BYTES);
        if (raw == null) {
            throw new SprigException("文件内容不是有效的 " + kind.shortName() + " 文档（缺少 mimetype 条目，可能为其他 ZIP/OOXML 文件或已损坏）");
        }
        String actual = new String(raw, StandardCharsets.UTF_8).replace("\uFEFF", "").trim();
        if (!kind.mediaType().equals(actual)) {
            String actualLabel = KNOWN_MIMES.getOrDefault(actual, "未知类型 " + actual);
            throw new SprigException("文件内容不是有效的 " + kind.shortName() + " 文档：mimetype 为 " + actualLabel
                    + "，但扩展名要求 " + kind.shortName() + "；请确认文件类型与内容一致");
        }
    }

    private static void checkEncrypted(Path file, OdfKind kind) {
        byte[] manifest = readEntry(file, "META-INF/manifest.xml", MAX_MANIFEST_BYTES);
        if (manifest == null) {
            return;
        }
        String text = new String(manifest, StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        if (text.contains("encryption-data") || text.contains(":encrypted")) {
            throw new SprigException(kind.shortName() + " 文档已加密（检测到 manifest 中的 encryption-data），无法读取；"
                    + "请先在 Office 软件中解除密码保护并另存为未加密文件后重试");
        }
    }

    static Loaded open(Path file, OdfKind kind) {
        ContainerSecurity.ZipReport report = preflight(file, kind);
        OdfDocument document = null;
        try {
            document = OdfDocument.loadDocument(file.toFile());
            Element root;
            try {
                root = document.getContentRoot();
            } catch (Exception ex) {
                throw new SprigException("无法读取 " + kind.shortName() + " 正文（content.xml 可能缺失或损坏）", ex);
            }
            if (root == null || !OdfDom.is(root, OdfDom.NS_OFFICE, kind.contentRootName().substring("office:".length()))) {
                throw new SprigException("文件内容不是有效的 " + kind.shortName() + " 文档：正文根元素不是 " + kind.contentRootName());
            }
            return new Loaded(document, root, kind, file, report);
        } catch (RuntimeException ex) {
            closeQuietly(document);
            if (ex instanceof SprigException sprigException) {
                throw sprigException;
            }
            throw new SprigException("无法解析 " + kind.shortName() + " 文档（文件可能已损坏）: " + message(ex), ex);
        } catch (Exception ex) {
            closeQuietly(document);
            throw new SprigException("无法解析 " + kind.shortName() + " 文档（文件可能已损坏）: " + message(ex), ex);
        }
    }

    private static void closeQuietly(OdfDocument document) {
        if (document != null) {
            try {
                document.close();
            } catch (RuntimeException ignored) {
                // 已在异常路径，释放失败不覆盖原始原因。
            }
        }
    }

    static void save(OdfDocument document, Path target, OdfKind kind) {
        try {
            document.save(target.toFile());
        } catch (Exception ex) {
            throw new SprigException("写入 " + kind.shortName() + " 临时文件失败: " + message(ex), ex);
        }
    }

    /** 读取 ZIP 内单个条目的原始字节；条目缺失返回 null，超过 maxBytes 抛 SprigException。 */
    static byte[] readEntry(Path file, String name, int maxBytes) {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                return null;
            }
            long declared = entry.getSize();
            if (declared > maxBytes) {
                throw new SprigException("文档条目 " + name + " 超过 " + maxBytes + " 字节限制，已拒绝读取");
            }
            try (InputStream in = zip.getInputStream(entry)) {
                byte[] data = in.readNBytes(maxBytes + 1);
                if (data.length > maxBytes) {
                    throw new SprigException("文档条目 " + name + " 超过 " + maxBytes + " 字节限制，已拒绝读取");
                }
                return data;
            }
        } catch (IOException ex) {
            throw new SprigException("无法读取文档容器条目 " + name + ": " + message(ex), ex);
        }
    }

    record MediaDigest(int count, String digest) {
    }

    /**
     * 计算除 core XML（正文/样式/设置/元数据/manifest）之外全部包条目的摘要，用于核对修改前后媒体与嵌入对象不变。
     */
    static MediaDigest mediaDigest(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            TreeMap<String, byte[]> entries = new TreeMap<>();
            Enumeration<? extends ZipEntry> iterator = zip.entries();
            while (iterator.hasMoreElements()) {
                ZipEntry entry = iterator.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                String lower = name.toLowerCase(Locale.ROOT);
                if (CORE_ENTRIES.contains(name) || lower.startsWith("meta-inf/")) {
                    continue;
                }
                try (InputStream in = zip.getInputStream(entry)) {
                    entries.put(name, in.readNBytes(128 * 1024 * 1024 + 1));
                }
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                digest.update(entry.getKey().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                byte[] entryDigest = MessageDigest.getInstance("SHA-256").digest(entry.getValue());
                digest.update(entryDigest);
            }
            return new MediaDigest(entries.size(), HexFormat.of().formatHex(digest.digest()));
        } catch (IOException ex) {
            throw new SprigException("无法读取文档容器以核对媒体条目: " + message(ex), ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    static String sha256(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException ex) {
            throw new SprigException("无法读取文件以计算 SHA-256: " + message(ex), ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    static List<String> listPaths(Path file) {
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            Enumeration<? extends ZipEntry> iterator = zip.entries();
            while (iterator.hasMoreElements()) {
                ZipEntry entry = iterator.nextElement();
                if (!entry.isDirectory()) {
                    names.add(entry.getName());
                }
            }
            return names;
        } catch (IOException ex) {
            throw new SprigException("无法读取文档容器条目列表: " + message(ex), ex);
        }
    }

    static String message(Throwable throwable) {
        String text = throwable.getMessage();
        return text == null || text.isBlank() ? throwable.getClass().getSimpleName() : text;
    }
}
