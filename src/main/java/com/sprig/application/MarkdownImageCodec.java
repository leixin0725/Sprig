package com.sprig.application;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

/** Markdown 阅读区内嵌位图的严格解码：仅 PNG/JPEG/GIF，限制压缩体积与解码像素。 */
final class MarkdownImageCodec {

    // 内嵌位图会同时占用 Java 与 WebKit 内存，限制压缩体积和解码后的像素数量。
    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;
    private static final long MAX_IMAGE_PIXELS = 32_000_000L;

    private MarkdownImageCodec() {
    }

    static Optional<String> encodeBitmap(Path file) throws IOException {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        if (!name.contains(".")) {
            return Optional.empty();
        }
        String format = switch (name.substring(name.lastIndexOf('.') + 1)) {
            case "jpg", "jpeg" -> "jpeg";
            case "gif" -> "gif";
            case "png" -> "png";
            default -> "";
        };
        if (format.isEmpty() || Files.size(file) > MAX_IMAGE_BYTES) {
            return Optional.empty();
        }
        byte[] bytes;
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(MAX_IMAGE_BYTES + 1);
        }
        if (bytes.length > MAX_IMAGE_BYTES) {
            return Optional.empty();
        }
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                return Optional.empty();
            }
            var reader = readers.next();
            try {
                reader.setInput(input);
                if (!format.equalsIgnoreCase(reader.getFormatName())
                        || (long) reader.getWidth(0) * reader.getHeight(0) > MAX_IMAGE_PIXELS) {
                    return Optional.empty();
                }
                return Optional.of("data:image/" + format + ";base64," + Base64.getEncoder().encodeToString(bytes));
            } finally {
                reader.dispose();
            }
        }
    }
}
