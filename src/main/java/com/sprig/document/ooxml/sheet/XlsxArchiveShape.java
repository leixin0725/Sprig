package com.sprig.document.ooxml.sheet;

import com.sprig.application.SprigException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * XLSX 压缩容器的结构指纹：媒体条目内容哈希、关系条目名称、外部链接数量。
 * 单格修改与追加行只应改动工作表/共享字符串等正文部件，重写后这些旁路资产必须逐项保持一致。
 */
final class XlsxArchiveShape {

    private static final Pattern EXTERNAL_REL = Pattern.compile(
            "TargetMode\\s*=\\s*[\"']External[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTERNAL_LINK_PART = Pattern.compile("^xl/externalLinks/[^/]+\\.xml$");

    private XlsxArchiveShape() {
    }

    record Shape(SortedMap<String, String> mediaHashes, SortedSet<String> rels,
                 SortedSet<String> externalLinkParts, int externalRelationships) {
        int externalLinks() {
            return externalLinkParts.size() + externalRelationships;
        }
    }

    static Shape capture(Path file) {
        try (ZipFile zip = new ZipFile(file.toFile(), StandardCharsets.UTF_8)) {
            TreeMap<String, String> media = new TreeMap<>();
            TreeSet<String> rels = new TreeSet<>();
            TreeSet<String> externalParts = new TreeSet<>();
            int externalRelationships = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("xl/media/")) {
                    media.put(name, sha256(zip, entry));
                }
                if (name.endsWith(".rels")) {
                    rels.add(name);
                    externalRelationships += countExternalRelationships(readText(zip, entry));
                }
                if (EXTERNAL_LINK_PART.matcher(name).matches()) {
                    externalParts.add(name);
                }
            }
            return new Shape(media, rels, externalParts, externalRelationships);
        } catch (IOException ex) {
            throw new SprigException("无法读取 XLSX 压缩容器: " + ex.getMessage(), ex);
        }
    }

    static int countExternalRelationships(String relsXml) {
        if (relsXml == null || relsXml.isEmpty()) {
            return 0;
        }
        Matcher matcher = EXTERNAL_REL.matcher(relsXml);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    static boolean isExternalLinkPart(String name) {
        return EXTERNAL_LINK_PART.matcher(name).matches();
    }

    /** 核对源文件与重开后的临时输出；任何差异都抛 SprigException，返回实际核对项供 invariants 汇报。 */
    static List<String> verifyPreserved(Shape before, Shape after) {
        List<String> invariants = new ArrayList<>();
        if (!before.mediaHashes().equals(after.mediaHashes())) {
            throw new SprigException("写入后核对失败：ZIP 媒体条目发生变化（" + mediaDiff(before, after)
                    + "）；已中止，原文件未改动");
        }
        invariants.add("重开核对：ZIP 媒体条目 " + before.mediaHashes().size() + " 个内容未变");
        if (!before.rels().equals(after.rels())) {
            throw new SprigException("写入后核对失败：ZIP 关系条目名称发生变化（" + setDiff(before.rels(), after.rels())
                    + "）；已中止，原文件未改动");
        }
        invariants.add("重开核对：ZIP 关系条目 " + before.rels().size() + " 个名称未变");
        if (before.externalLinks() != after.externalLinks()) {
            throw new SprigException("写入后核对失败：外部链接数量由 " + before.externalLinks() + " 变为 "
                    + after.externalLinks() + "；已中止，原文件未改动");
        }
        invariants.add("重开核对：外部链接数量未变（" + before.externalLinks() + " 个）");
        return invariants;
    }

    private static String mediaDiff(Shape before, Shape after) {
        List<String> changed = new ArrayList<>();
        TreeSet<String> all = new TreeSet<>(before.mediaHashes().keySet());
        all.addAll(after.mediaHashes().keySet());
        for (String name : all) {
            String left = before.mediaHashes().get(name);
            String right = after.mediaHashes().get(name);
            if (left == null) {
                changed.add("新增 " + name);
            } else if (right == null) {
                changed.add("缺失 " + name);
            } else if (!left.equals(right)) {
                changed.add("内容变化 " + name);
            }
        }
        return String.join("、", changed.subList(0, Math.min(4, changed.size())))
                + (changed.size() > 4 ? " 等 " + changed.size() + " 项" : "");
    }

    private static String setDiff(Set<String> before, Set<String> after) {
        List<String> changed = new ArrayList<>();
        for (String name : before) {
            if (!after.contains(name)) {
                changed.add("缺失 " + name);
            }
        }
        for (String name : after) {
            if (!before.contains(name)) {
                changed.add("新增 " + name);
            }
        }
        return String.join("、", changed.subList(0, Math.min(4, changed.size())))
                + (changed.size() > 4 ? " 等 " + changed.size() + " 项" : "");
    }

    private static String sha256(ZipFile zip, ZipEntry entry) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("当前 JDK 不支持 SHA-256", ex);
        }
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String readText(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
