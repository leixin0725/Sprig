package com.sprig.document.ooxml.word;

import com.sprig.application.SprigException;
import com.sprig.document.support.ContainerSecurity;
import org.apache.poi.ooxml.POIXMLTypeLoader;
import org.apache.poi.poifs.filesystem.Entry;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.xmlbeans.XmlOptions;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTDocument1;

import javax.xml.namespace.QName;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * DOCX 容器边界：魔法与安全扫描、加密 OLE 识别、只读打开、仅替换 word/document.xml 的 ZIP 重打包与摘要核对。
 *
 * <p>修改已有文档时不走整包重写：只把 XMLBeans 序列化后的 document.xml 换入，图片、关系、样式等其余条目逐字节保留，
 * 这样“图片/关系未变”可直接用条目摘要证明，也避免 POI 重写未修改部件带来的未知差异。</p>
 */
final class WordContainer {

    static final String DOCUMENT_ENTRY = "word/document.xml";
    private static final String XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\r\n";

    private WordContainer() {
    }

    record ZipDigest(int entryCount, List<String> names, Map<String, String> sha256, Map<String, String> sizes) {
        int countUnder(String prefix) {
            return (int) names.stream().filter(name -> name.startsWith(prefix)).count();
        }

        int countContaining(String token) {
            return (int) names.stream().filter(name -> name.contains(token)).count();
        }
    }

    static ContainerSecurity.ZipReport requireDocx(Path file) {
        requireReadableFile(file);
        if (!ContainerSecurity.looksLikeZip(file)) {
            throw notZip(file);
        }
        ContainerSecurity.ZipReport report;
        try {
            report = ContainerSecurity.scanZip(file);
        } catch (SprigException ex) {
            throw new SprigException("DOCX 容器校验失败（文件可能已损坏，或不是有效的 ZIP/OOXML 容器）: "
                    + ex.getMessage(), ex);
        }
        if (!zipContains(file, DOCUMENT_ENTRY)) {
            throw new SprigException("非有效 DOCX：ZIP 容器缺少 " + DOCUMENT_ENTRY
                    + "（扩展名与实际格式不符，或文件不是 Word 文档）");
        }
        return report;
    }

    static void requireReadableFile(Path file) {
        if (file == null) {
            throw new SprigException("文件路径不能为空");
        }
        if (!Files.isRegularFile(file)) {
            throw new SprigException("文件不存在或不可访问: " + file.getFileName());
        }
    }

    private static SprigException notZip(Path file) {
        if (ContainerSecurity.looksLikeOle(file)) {
            if (oleHasEncryptedPackage(file)) {
                return new SprigException("文档已加密或非有效 DOCX：检测到 OLE/EncryptedPackage 容器（受密码保护的加密 OOXML），"
                        + "无法解析；请在 Word 中取消密码保护后另存为未加密的 .docx 再读取: " + file.getFileName());
            }
            return new SprigException("非有效 DOCX：文件实际为 OLE 复合文档容器（可能是旧版 DOC 或其他受保护文档），"
                    + "不是 ZIP/OOXML 格式；旧版 DOC 请使用旧版 Word 适配器，或另存为未加密的 .docx 后再读取: " + file.getFileName());
        }
        return new SprigException("非有效 DOCX：文件不是 ZIP/OOXML 容器（扩展名与实际格式不符，或文件已损坏）: " + file.getFileName());
    }

    /** 加密的 OOXML 是 OLE 复合容器，根目录含 EncryptedPackage/EncryptionInfo；只读探测，不尝试解密。 */
    private static boolean oleHasEncryptedPackage(Path file) {
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            Iterator<Entry> entries = fs.getRoot().getEntries();
            while (entries.hasNext()) {
                Entry entry = entries.next();
                String name = entry.getName().toLowerCase(java.util.Locale.ROOT);
                if (name.contains("encryptedpackage") || name.contains("encryptioninfo")) {
                    return true;
                }
            }
        } catch (IOException | RuntimeException ex) {
            return false;
        }
        return false;
    }

    static XWPFDocument open(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return new XWPFDocument(in);
        } catch (IOException | RuntimeException ex) {
            String detail = ex.getMessage() == null || ex.getMessage().isBlank()
                    ? ex.getClass().getSimpleName() : ex.getMessage();
            throw new SprigException("DOCX 解析失败（文件可能已损坏或包含 Word 无法解析的结构）: " + detail, ex);
        }
    }

    /**
     * 序列化主文档部件。XMLBeans 对根元素直接 xmlText() 会输出 xml-fragment，必须按 POI 的写法指定合成 document 元素。
     */
    static byte[] serializeDocument(XWPFDocument doc) {
        XmlOptions options = new XmlOptions(POIXMLTypeLoader.DEFAULT_XML_OPTIONS);
        options.setSaveSyntheticDocumentElement(new QName(CTDocument1.type.getName().getNamespaceURI(), "document"));
        String xml = doc.getDocument().xmlText(options);
        return (XML_DECLARATION + xml).getBytes(StandardCharsets.UTF_8);
    }

    /** 复制源 ZIP 的全部条目，只把 word/document.xml 替换为 newDocumentXml；条目顺序、名称与时间戳保持不变。 */
    static void replaceDocumentEntry(Path source, Path target, byte[] newDocumentXml) {
        try (ZipFile zip = new ZipFile(source.toFile(), StandardCharsets.UTF_8);
             OutputStream rawOut = Files.newOutputStream(target);
             ZipOutputStream out = new ZipOutputStream(rawOut, StandardCharsets.UTF_8)) {
            List<? extends ZipEntry> entries = Collections.list(zip.entries());
            for (ZipEntry entry : entries) {
                ZipEntry copy = new ZipEntry(entry.getName());
                if (entry.getTime() >= 0) {
                    copy.setTime(entry.getTime());
                }
                out.putNextEntry(copy);
                if (!entry.isDirectory()) {
                    if (DOCUMENT_ENTRY.equals(entry.getName())) {
                        out.write(newDocumentXml);
                    } else {
                        try (InputStream in = zip.getInputStream(entry)) {
                            in.transferTo(out);
                        }
                    }
                }
                out.closeEntry();
            }
            out.finish();
        } catch (IOException ex) {
            throw new SprigException("写入 DOCX 临时文件失败: " + ex.getMessage(), ex);
        }
    }

    static ZipDigest digest(Path file) {
        MessageDigest sha = newSha256();
        Map<String, String> hashes = new LinkedHashMap<>();
        Map<String, String> sizes = new LinkedHashMap<>();
        List<String> names = new ArrayList<>();
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                String name = entry.getName();
                names.add(name);
                if (entry.isDirectory()) {
                    hashes.put(name, "<dir>");
                    sizes.put(name, "0");
                    continue;
                }
                sha.reset();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        sha.update(buffer, 0, read);
                        size += read;
                    }
                }
                hashes.put(name, HexFormat.of().formatHex(sha.digest()));
                sizes.put(name, Long.toString(size));
            }
        } catch (IOException ex) {
            throw new SprigException("读取 ZIP 容器条目失败: " + ex.getMessage(), ex);
        }
        return new ZipDigest(names.size(), List.copyOf(names), Collections.unmodifiableMap(hashes),
                Collections.unmodifiableMap(sizes));
    }

    /**
     * 核对除允许变更条目外的全部 ZIP 条目（名称、数量、内容 SHA-256）与原文件一致，返回可直接写入 invariants 的中文记录。
     */
    static String verifyOnlyEntryChanged(ZipDigest before, ZipDigest after, String allowedChanged) {
        if (!before.names().equals(after.names())) {
            TreeSet<String> added = new TreeSet<>(after.names());
            added.removeAll(before.names());
            TreeSet<String> removed = new TreeSet<>(before.names());
            removed.removeAll(after.names());
            throw new SprigException("写入校验失败：ZIP 条目集合发生变化（新增 " + added + "，缺失 " + removed + "），已中止");
        }
        List<String> unexpected = new ArrayList<>();
        for (String name : before.names()) {
            if (name.equals(allowedChanged)) {
                continue;
            }
            if (!Objects.equals(before.sha256().get(name), after.sha256().get(name))) {
                unexpected.add(name);
            }
        }
        if (!unexpected.isEmpty()) {
            throw new SprigException("写入校验失败：除 " + allowedChanged + " 外仍有条目内容变化 " + unexpected + "，已中止");
        }
        int media = after.countUnder("word/media/");
        int rels = after.countContaining("_rels/");
        return "ZIP 条目数 " + after.entryCount() + " 未变；除 " + allowedChanged
                + " 外的全部条目（含 word/media " + media + " 个、_rels " + rels + " 个）条数与 SHA-256 摘要均未变";
    }

    static boolean zipContains(Path file, String entryName) {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            return zip.getEntry(entryName) != null;
        } catch (IOException ex) {
            return false;
        }
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256 实现", ex);
        }
    }
}
