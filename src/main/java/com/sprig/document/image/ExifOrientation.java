package com.sprig.document.image;

import java.awt.image.BufferedImage;

/**
 * 读取 JPEG APP1/EXIF 的 Orientation 标签（0x0112）并把方向应用到像素。
 * 只做有界的 TIFF/IFD0 解析；元数据损坏时返回 1（不校正），不影响图像像素解码。
 */
final class ExifOrientation {

    private ExifOrientation() {
    }

    static int readJpeg(byte[] data) {
        try {
            if (data == null || data.length < 4 || (data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) {
                return 1;
            }
            int pos = 2;
            while (pos + 4 <= data.length) {
                if ((data[pos] & 0xFF) != 0xFF) {
                    pos++;
                    continue;
                }
                int marker = data[pos + 1] & 0xFF;
                if (marker == 0xFF) {
                    pos++;
                    continue;
                }
                if (marker == 0xD9 || marker == 0xDA) {
                    break;
                }
                if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    pos += 2;
                    continue;
                }
                int length = ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
                if (length < 2 || pos + 2 + length > data.length) {
                    break;
                }
                if (marker == 0xE1 && length >= 8) {
                    int start = pos + 4;
                    boolean exif = data[start] == 'E' && data[start + 1] == 'x' && data[start + 2] == 'i'
                            && data[start + 3] == 'f' && data[start + 4] == 0 && data[start + 5] == 0;
                    if (exif) {
                        int orientation = readTiff(data, start + 6, pos + 2 + length);
                        if (orientation >= 1 && orientation <= 8) {
                            return orientation;
                        }
                    }
                }
                pos += 2 + length;
            }
        } catch (RuntimeException ex) {
            return 1;
        }
        return 1;
    }

    private static int readTiff(byte[] data, int base, int end) {
        if (base + 8 > end || end > data.length) {
            return 1;
        }
        boolean little;
        if (data[base] == 'I' && data[base + 1] == 'I') {
            little = true;
        } else if (data[base] == 'M' && data[base + 1] == 'M') {
            little = false;
        } else {
            return 1;
        }
        if (u16(data, base + 2, little) != 42) {
            return 1;
        }
        long ifdOffset = u32(data, base + 4, little);
        if (ifdOffset < 8 || ifdOffset > end - base - 2) {
            return 1;
        }
        int ifd = base + (int) ifdOffset;
        int count = u16(data, ifd, little);
        if (count > 512) {
            count = 512;
        }
        for (int i = 0; i < count; i++) {
            int entry = ifd + 2 + i * 12;
            if (entry + 12 > end) {
                break;
            }
            int tag = u16(data, entry, little);
            if (tag != 0x0112) {
                continue;
            }
            int type = u16(data, entry + 2, little);
            long components = u32(data, entry + 4, little);
            if (components < 1) {
                return 1;
            }
            if (type == 3) {
                return u16(data, entry + 8, little);
            }
            if (type == 4) {
                long value = u32(data, entry + 8, little);
                return value <= 8 ? (int) value : 1;
            }
            return 1;
        }
        return 1;
    }

    private static int u16(byte[] data, int offset, boolean little) {
        if (offset < 0 || offset + 2 > data.length) {
            return 0;
        }
        int a = data[offset] & 0xFF;
        int b = data[offset + 1] & 0xFF;
        return little ? (b << 8) | a : (a << 8) | b;
    }

    private static long u32(byte[] data, int offset, boolean little) {
        if (offset < 0 || offset + 4 > data.length) {
            return 0;
        }
        long a = data[offset] & 0xFFL;
        long b = data[offset + 1] & 0xFFL;
        long c = data[offset + 2] & 0xFFL;
        long d = data[offset + 3] & 0xFFL;
        return little ? (d << 24) | (c << 16) | (b << 8) | a : (a << 24) | (b << 16) | (c << 8) | d;
    }

    /** 应用 EXIF 方向 1..8，返回正立像素；orientation=1 时原样返回。 */
    static BufferedImage apply(BufferedImage source, int orientation) {
        if (orientation <= 1 || orientation > 8) {
            return source;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        boolean swap = orientation >= 5;
        int targetWidth = swap ? height : width;
        int targetHeight = swap ? width : height;
        int[] sourcePixels = source.getRGB(0, 0, width, height, null, 0, width);
        int[] targetPixels = new int[targetWidth * targetHeight];
        for (int y = 0; y < targetHeight; y++) {
            for (int x = 0; x < targetWidth; x++) {
                int sx;
                int sy;
                switch (orientation) {
                    case 2 -> {
                        sx = width - 1 - x;
                        sy = y;
                    }
                    case 3 -> {
                        sx = width - 1 - x;
                        sy = height - 1 - y;
                    }
                    case 4 -> {
                        sx = x;
                        sy = height - 1 - y;
                    }
                    case 5 -> {
                        sx = y;
                        sy = x;
                    }
                    case 6 -> {
                        sx = y;
                        sy = height - 1 - x;
                    }
                    case 7 -> {
                        sx = width - 1 - y;
                        sy = height - 1 - x;
                    }
                    case 8 -> {
                        sx = width - 1 - y;
                        sy = x;
                    }
                    default -> {
                        sx = x;
                        sy = y;
                    }
                }
                targetPixels[y * targetWidth + x] = sourcePixels[sy * width + sx];
            }
        }
        boolean alpha = source.getColorModel().hasAlpha();
        BufferedImage result = new BufferedImage(targetWidth, targetHeight,
                alpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        result.setRGB(0, 0, targetWidth, targetHeight, targetPixels, 0, targetWidth);
        return result;
    }
}
