package com.sprig.document.odf;

import com.sprig.application.SprigException;
import org.odftoolkit.odfdom.doc.OdfDocument;
import org.odftoolkit.odfdom.pkg.OdfPackage;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;

/** 嵌入图片定位、读取与像素尺寸探测；不访问外部链接，不使用磁盘缓存。 */
final class OdfMedia {

    static final int MAX_IMAGE_BYTES = 64 * 1024 * 1024;
    static final long MAX_IMAGE_PIXELS = 64_000_000L;

    static {
        ImageIO.scanForPlugins();
    }

    private OdfMedia() {
    }

    static boolean isExternal(String href) {
        if (href == null || href.isBlank()) {
            return false;
        }
        String lower = href.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("//") || lower.startsWith("/") || lower.startsWith("file:") || lower.startsWith("http:")
                || lower.startsWith("https:") || lower.startsWith("ftp:") || lower.startsWith("mailto:")) {
            return true;
        }
        int slash = lower.indexOf('/');
        int colon = lower.indexOf(':');
        return colon > 0 && (slash < 0 || colon < slash);
    }

    /** 将 xlink:href 规范为包内路径：去掉 ./、fragment，并对百分号编码做一次解码。 */
    static String normalize(String href) {
        String candidate = href.trim();
        int hash = candidate.indexOf('#');
        if (hash >= 0) {
            candidate = candidate.substring(0, hash);
        }
        while (candidate.startsWith("./")) {
            candidate = candidate.substring(2);
        }
        if (candidate.startsWith("/")) {
            candidate = candidate.substring(1);
        }
        return candidate;
    }

    static String decode(String href) {
        try {
            return URLDecoder.decode(href.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return href;
        }
    }

    /**
     * 从 ODF 包内读取嵌入媒体字节。外部链接、缺失条目与超限由调用方按场景处理；
     * 条目不存在返回 null，超过 maxBytes 抛 SprigException。
     */
    static byte[] embeddedBytes(OdfDocument document, String href, int maxBytes) {
        if (href == null || href.isBlank() || isExternal(href)) {
            return null;
        }
        OdfPackage pkg = document.getPackage();
        String path = normalize(href);
        String decoded = decode(path);
        String actual = pkg.contains(path) ? path : (pkg.contains(decoded) ? decoded : null);
        if (actual == null) {
            return null;
        }
        long size = pkg.getSize(actual);
        if (size > maxBytes) {
            throw new SprigException("嵌入图片 " + actual + " 超过 " + (maxBytes / 1024 / 1024) + " MiB 字节上限，已拒绝读取");
        }
        try (InputStream in = pkg.getInputStream(actual)) {
            if (in == null) {
                return null;
            }
            byte[] data = in.readNBytes(maxBytes + 1);
            if (data.length > maxBytes) {
                throw new SprigException("嵌入图片 " + actual + " 超过 " + (maxBytes / 1024 / 1024) + " MiB 字节上限，已拒绝读取");
            }
            return data;
        } catch (SprigException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SprigException("无法读取嵌入图片 " + actual + ": " + OdfContainer.message(ex), ex);
        }
    }

    /** 仅读图片头获取像素尺寸；无法识别或超限返回 null。全程内存流，不写磁盘缓存。 */
    static int[] imageSize(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, false, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_IMAGE_PIXELS) {
                    return null;
                }
                return new int[]{width, height};
            } finally {
                reader.dispose();
            }
        } catch (Exception ex) {
            return null;
        }
    }
}
