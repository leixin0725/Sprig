package com.sprig.application;

import com.sprig.domain.document.DocumentVersion;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 文件版本读取与摘要：写事务以 SHA-256 判断并发修改，来源新鲜度用大小与修改时间快速判断。 */
public final class FileVersions {

    private FileVersions() {
    }

    public static DocumentVersion snapshot(Path file) {
        try {
            long size = Files.size(file);
            long modified = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis();
            return new DocumentVersion(sha256(file), size, modified);
        } catch (IOException ex) {
            throw new SprigException("读取文件版本失败: " + file.getFileName(), ex);
        }
    }

    public static DocumentVersion stat(Path file) {
        try {
            return new DocumentVersion("-", Files.size(file), Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis());
        } catch (IOException ex) {
            throw new SprigException("读取文件状态失败: " + file.getFileName(), ex);
        }
    }

    public static boolean matches(Path file, String sha256, long modifiedMillis, long sizeBytes) {
        if (sha256 == null || sha256.isBlank() || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            FileTime modified = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS);
            return Files.size(file) == sizeBytes && modified.toMillis() == modifiedMillis
                    && sha256(file).equalsIgnoreCase(sha256);
        } catch (IOException ex) {
            return false;
        }
    }

    public static boolean statMatches(Path file, long modifiedMillis, long sizeBytes) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            return Files.size(file) == sizeBytes
                    && Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis() == modifiedMillis;
        } catch (IOException ex) {
            return false;
        }
    }

    public static String sha256(Path file) {
        try (InputStream in = Files.newInputStream(file)) {
            return sha256(in);
        } catch (IOException ex) {
            throw new SprigException("计算文件摘要失败: " + file.getFileName(), ex);
        }
    }

    public static String sha256(InputStream in) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JDK 缺少 SHA-256", ex);
        }
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) >= 0) {
            if (read > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
