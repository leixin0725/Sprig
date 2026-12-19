package com.sprig.document.ooxml.slide;

import com.sprig.application.SprigException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * PPTX 包级不变量：ZIP 条目集合、媒体、关系与图表部件的内容摘要。
 * 文字修改只应改变对应幻灯片/备注 XML；媒体、关系与图表缓存不得被静默改写或丢失。
 */
final class PptxPackageDigest {

    record Snapshot(Set<String> names, Map<String, String> media, Map<String, String> relations,
                    Map<String, String> charts) {
    }

    private PptxPackageDigest() {
    }

    static Snapshot of(Path file) {
        Set<String> names = new TreeSet<>();
        Map<String, String> media = new TreeMap<>();
        Map<String, String> relations = new TreeMap<>();
        Map<String, String> charts = new TreeMap<>();
        try (ZipFile zip = new ZipFile(file.toFile())) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            var entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                names.add(name);
                try (InputStream in = zip.getInputStream(entry)) {
                    if (name.endsWith(".rels")) {
                        relations.put(name, canonicalRelations(in));
                        continue;
                    }
                    if (name.startsWith("ppt/charts/")) {
                        charts.put(name, canonicalXml(in));
                        continue;
                    }
                    digest.reset();
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) >= 0) {
                        digest.update(buffer, 0, read);
                    }
                    String hex = HexFormat.of().formatHex(digest.digest());
                    if (name.startsWith("ppt/media/")) {
                        media.put(name, hex);
                    }
                }
            }
            return new Snapshot(names, media, relations, charts);
        } catch (IOException ex) {
            throw new SprigException("无法读取 PPTX 包内容: " + PptxContainer.friendly(ex), ex);
        } catch (NoSuchAlgorithmException ex) {
            throw new SprigException("当前运行环境不支持 SHA-256，无法核对 PPTX 不变量", ex);
        }
    }

    /**
     * 图表部件按规范化文本比较：POI 保存时会重写 XML 声明（单双引号、standalone、换行），
     * 但图表实际内容不变；去掉声明并去首尾空白后比较，配合 PptxFingerprint 的图表数据语义核对。
     */
    private static String canonicalXml(InputStream in) throws IOException {
        String text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        String trimmed = text.stripLeading();
        if (trimmed.startsWith("<?xml")) {
            int end = trimmed.indexOf("?>");
            if (end >= 0) {
                trimmed = trimmed.substring(end + 2);
            }
        }
        return trimmed.strip();
    }

    /**
     * 关系部件按语义比较：部分真实文档经 POI 保存后会重写 XML 声明、命名空间前缀或空白，
     * 但 Relationship 的 Id/Type/Target/TargetMode 集合不变。逐字节摘要会把这类无害重写误判为不变量破坏。
     */
    private static String canonicalRelations(InputStream in) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            org.w3c.dom.Document doc = factory.newDocumentBuilder().parse(in);
            NodeList nodes = doc.getElementsByTagName("Relationship");
            TreeSet<String> rows = new TreeSet<>();
            for (int i = 0; i < nodes.getLength(); i++) {
                Element element = (Element) nodes.item(i);
                String mode = element.getAttribute("TargetMode");
                rows.add(element.getAttribute("Id") + "\u001f" + element.getAttribute("Type") + "\u001f"
                        + element.getAttribute("Target") + "\u001f" + (mode.isBlank() ? "Internal" : mode));
            }
            return String.join("\u001e", rows);
        } catch (IOException | SAXException | ParserConfigurationException ex) {
            throw new SprigException("无法解析 PPTX 关系部件: " + ex.getMessage(), ex);
        }
    }

    /** 核对修改前后包级不变量；不一致时抛出可执行异常，临时文件不会被提交。 */
    static void verifyUnchanged(Snapshot before, Snapshot after) {
        if (!before.names().equals(after.names())) {
            Set<String> added = new TreeSet<>(after.names());
            added.removeAll(before.names());
            Set<String> removed = new TreeSet<>(before.names());
            removed.removeAll(after.names());
            throw new SprigException("写入后核对失败：ZIP 条目集合发生变化（新增 " + added + "，缺失 " + removed + "），已中止");
        }
        verifyPart("媒体", before.media(), after.media());
        verifyPart("关系", before.relations(), after.relations());
        verifyPart("图表", before.charts(), after.charts());
    }

    private static void verifyPart(String label, Map<String, String> before, Map<String, String> after) {
        if (!before.equals(after)) {
            Set<String> changed = new TreeSet<>();
            for (String name : before.keySet()) {
                if (!after.containsKey(name) || !before.get(name).equals(after.get(name))) {
                    changed.add(name);
                }
            }
            for (String name : after.keySet()) {
                if (!before.containsKey(name)) {
                    changed.add(name);
                }
            }
            throw new SprigException("写入后核对失败：" + label + "部件内容摘要发生变化（" + changed + "），已中止");
        }
    }
}
