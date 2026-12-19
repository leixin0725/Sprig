package com.sprig.document.image;

import com.sprig.application.DocumentAdapter;
import com.sprig.application.SprigException;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentFragment;
import com.sprig.domain.document.DocumentInspection;
import com.sprig.domain.document.DocumentMutationDraft;
import com.sprig.domain.document.DocumentMutationRequest;
import com.sprig.domain.document.DocumentReadRequest;
import com.sprig.domain.document.DocumentReadResult;
import com.sprig.domain.document.DocumentSearchRequest;
import com.sprig.domain.document.DocumentSearchResult;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 图片适配器：PNG/JPEG/GIF/BMP/WebP 元数据读取、首帧限制、嵌入视觉输入与变换写回。
 * 仅支持静态 PNG/JPEG 输出；GIF/BMP/WebP 与跨格式输出必须提供 targetPath。全程内存解码，不使用磁盘缓存。
 */
public final class ImageAdapter implements DocumentAdapter {

    static final Set<DocumentFormat> SUPPORTED = Set.of(
            DocumentFormat.PNG, DocumentFormat.JPEG, DocumentFormat.GIF, DocumentFormat.BMP, DocumentFormat.WEBP);
    private static final Pattern LOCATION = Pattern.compile("^(image|frame):([1-9]\\d{0,6})$");
    private static final int MAX_VISUAL_DIMENSION = 40_000;
    private static final String OCR_MISSING = "图片不含文字层，图片内文字需通过视觉识别（不提供 OCR），不能据此断言图片不含某内容";

    @Override
    public Set<DocumentFormat> formats() {
        return SUPPORTED;
    }

    @Override
    public DocumentInspection inspect(Path file, DocumentFormat format) {
        byte[] bytes = readImageBytes(file, format);
        ImageSupport.Info info = ImageSupport.inspect(bytes);
        requireActualFormat(format, info.format());
        String excerpt = info.width() + "×" + info.height() + " · " + format.name() + " · " + info.frames() + " 帧"
                + (info.animated() ? "（动画）" : "");
        return new DocumentInspection(format, file.getFileName().toString(), bytes.length, info.frames(), false, false,
                "image:1", excerpt, warningsOf(info), missingOf(info));
    }

    @Override
    public DocumentReadResult read(Path file, DocumentFormat format, DocumentReadRequest request) {
        byte[] bytes = readImageBytes(file, format);
        ImageSupport.Info info = ImageSupport.inspect(bytes);
        requireActualFormat(format, info.format());
        String title = file.getFileName().toString();
        if (request.mode() == DocumentReadRequest.Mode.CONTINUE) {
            throw new SprigException("图片读取不支持 CONTINUE 续读：元数据一次返回，不产生续读游标；请使用 RANGE image:1 或 frame:N");
        }
        List<String> missing = missingOf(info);
        if (request.mode() == DocumentReadRequest.Mode.OVERVIEW) {
            String body = metadata(file, bytes, info, null);
            return new DocumentReadResult(format, "", title, "image:1（图片元数据；共 " + info.frames() + " 帧）", true, null,
                    List.of(new DocumentFragment("image:1", body, "IMAGE_METADATA", missing, true)), missing);
        }
        String rawLocation = request.location().isBlank() ? "image:1" : request.location();
        int frame = parseFrameLocation(rawLocation, info);
        int frameWidth = info.width();
        int frameHeight = info.height();
        if (frame > 1) {
            ImageSupport.Decoded decoded = ImageSupport.decodeFrame(bytes, frame - 1);
            frameWidth = decoded.image().getWidth();
            frameHeight = decoded.image().getHeight();
        }
        String body = metadata(file, bytes, info, new FrameView(frame, frameWidth, frameHeight));
        String normalized = rawLocation.toLowerCase(Locale.ROOT);
        String coverage = normalized + "（第 " + frame + "/" + info.frames() + " 帧元数据）";
        DocumentFragment fragment = new DocumentFragment(normalized, body, "IMAGE_METADATA", missing, true);
        return new DocumentReadResult(format, "", title, coverage, true, null, List.of(fragment), missing);
    }

    @Override
    public DocumentSearchResult search(Path file, DocumentFormat format, DocumentSearchRequest request) {
        byte[] bytes = readImageBytes(file, format);
        ImageSupport.Info info = ImageSupport.inspect(bytes);
        requireActualFormat(format, info.format());
        List<String> missing = List.of(
                "图片不含文字层，无法按关键词检索；请使用视觉识别查看图片内容（不能据此断言图片中不包含关键词）");
        return new DocumentSearchResult(format, "", List.of(), "图片无文字层（未执行关键词检索）", true, null, missing);
    }

    @Override
    public DocumentVisualResult renderVisual(Path file, DocumentFormat format, DocumentVisualRequest request) {
        byte[] bytes = readImageBytes(file, format);
        ImageSupport.Info info = ImageSupport.inspect(bytes);
        requireActualFormat(format, info.format());
        String normalized = request.normalizedLocation().isBlank() ? "image:1" : request.normalizedLocation();
        Matcher matcher = LOCATION.matcher(normalized);
        if (!matcher.matches()) {
            throw new SprigException("不支持的视觉定位: " + request.location()
                    + "（单张图片支持 image:1，或 frame:N / image:N 选择动图帧）");
        }
        int frame = Integer.parseInt(matcher.group(2));
        if (frame > info.frames()) {
            throw new SprigException("图片只有 " + info.frames() + " 帧，无法渲染第 " + frame + " 帧");
        }
        ImageSupport.Visual visual = ImageSupport.renderForModel(bytes, frame - 1,
                request.maxPixelsPerImage(), request.maxTotalBytes());
        String note = visualNote(info, visual, frame);
        List<String> missing = new ArrayList<>();
        if (info.animated()) {
            missing.add("动图共 " + info.frames() + " 帧，本次只输出第 " + frame + " 帧；其余 " + (info.frames() - 1) + " 帧未输出");
        }
        DocumentVisualPayload payload = new DocumentVisualPayload(normalized, "image/png", visual.data(),
                visual.width(), visual.height(), note);
        return new DocumentVisualResult(format, "", List.of(payload), missing,
                normalized + "（第 " + frame + "/" + info.frames() + " 帧，已转为 PNG）", note);
    }


    @Override
    public DocumentMutationDraft mutate(Path source, Path tempOutput, DocumentFormat format,
                                        DocumentMutationRequest request, List<Path> resolvedSources) {
        return ImageMutator.mutate(source, tempOutput, format, request, resolvedSources);
    }

    // ---------------------------------------------------------------- 读取/校验辅助

    static byte[] readImageBytes(Path file, DocumentFormat format) {
        if (format == null || !SUPPORTED.contains(format)) {
            throw new SprigException("ImageAdapter 仅支持 PNG/JPEG/GIF/BMP/WebP 图片");
        }
        if (file == null || !Files.isRegularFile(file)) {
            throw new SprigException("图片文件不存在或不可访问: " + (file == null ? "(null)" : file.getFileName()));
        }
        try {
            long size = Files.size(file);
            if (size > ImageSupport.MAX_INPUT_BYTES) {
                throw new SprigException("图片文件超过 " + (ImageSupport.MAX_INPUT_BYTES / 1024 / 1024) + " MiB 上限，已拒绝读取");
            }
            return Files.readAllBytes(file);
        } catch (IOException ex) {
            throw new SprigException("无法读取图片文件: " + ImageSupport.message(ex), ex);
        }
    }

    static String readerFormatName(DocumentFormat format) {
        return switch (format) {
            case PNG -> "png";
            case JPEG -> "jpeg";
            case GIF -> "gif";
            case BMP -> "bmp";
            case WEBP -> "webp";
            default -> throw new SprigException("ImageAdapter 仅支持 PNG/JPEG/GIF/BMP/WebP 图片: " + format);
        };
    }

    static void requireActualFormat(DocumentFormat expected, String actual) {
        String expectedName = readerFormatName(expected);
        if (!expectedName.equals(actual)) {
            throw new SprigException("图片扩展名与实际格式不符：扩展名对应 " + expected.label() + "（" + expectedName
                    + "），实际解码为 " + actual.toUpperCase(Locale.ROOT) + "；请更正扩展名后重试");
        }
    }

    private static List<String> warningsOf(ImageSupport.Info info) {
        List<String> warnings = new ArrayList<>();
        if (info.animated()) {
            warnings.add("动图共 " + info.frames() + " 帧：读取仅识别首帧，动画时序未解析；视觉输出可用 frame:N 逐帧选择");
        }
        if (info.exifOrientation() > 1) {
            warnings.add("检测到 EXIF 方向 " + info.exifOrientation() + "：宽高与视觉输出已按方向校正（存储尺寸 "
                    + info.storedWidth() + "×" + info.storedHeight() + "）");
        }
        return warnings;
    }

    private static List<String> missingOf(ImageSupport.Info info) {
        List<String> missing = new ArrayList<>();
        missing.add(OCR_MISSING);
        if (info.animated()) {
            missing.add("动图仅首帧可读/仅识别首帧（共 " + info.frames() + " 帧）；其余帧仅可读取尺寸信息并按 frame:N 单独渲染");
        }
        return missing;
    }

    private record FrameView(int frame, int width, int height) {
    }

    private static int parseFrameLocation(String location, ImageSupport.Info info) {
        Matcher matcher = LOCATION.matcher(location.toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            throw new SprigException("不支持的读取位置: " + location + "（图片支持 image:1，或 frame:N / image:N 选择动图帧）");
        }
        int frame = Integer.parseInt(matcher.group(2));
        if (frame > info.frames()) {
            throw new SprigException("图片只有 " + info.frames() + " 帧，无法读取第 " + frame + " 帧");
        }
        return frame;
    }

    private static String metadata(Path file, byte[] bytes, ImageSupport.Info info, FrameView view) {
        StringBuilder body = new StringBuilder();
        body.append("图片：").append(file.getFileName()).append('\n');
        body.append("格式：").append(info.format().toUpperCase(Locale.ROOT)).append("（实际解码格式，与扩展名一致）\n");
        body.append("宽高：").append(info.width()).append('×').append(info.height()).append(" 像素");
        if (info.exifOrientation() > 1) {
            body.append("（已按 EXIF 方向 ").append(info.exifOrientation()).append(" 校正；存储尺寸 ")
                    .append(info.storedWidth()).append('×').append(info.storedHeight()).append('）');
        }
        body.append('\n');
        if (info.animated()) {
            body.append("帧数：").append(info.frames()).append("（动画；仅首帧可读，其余帧可按 frame:N 或 image:N 查看帧信息）\n");
        } else {
            body.append("帧数：").append(info.frames()).append("（静态）\n");
        }
        body.append("透明通道：").append(info.hasAlpha() ? "有" : "无").append('\n');
        body.append("EXIF 方向：").append(info.exifOrientation() > 1 ? info.exifOrientation() + "（已应用）" : "无").append('\n');
        body.append("文件大小：").append(bytes.length).append(" 字节\n");
        body.append("文字层：无（图片文字需通过视觉识别，不提供 OCR）");
        if (view != null) {
            body.append("\n当前帧：第 ").append(view.frame()).append(" 帧 / 共 ").append(info.frames()).append(" 帧");
            if (view.frame() == 1) {
                body.append("（首帧）");
            }
            body.append("\n帧尺寸：").append(view.width()).append('×').append(view.height()).append(" 像素");
            body.append("\n说明：仅读取该帧的静态像素尺寸信息，不解析帧延时或动画合成时序");
        }
        return body.toString();
    }

    private static String visualNote(ImageSupport.Info info, ImageSupport.Visual visual, int frame) {
        StringBuilder note = new StringBuilder();
        note.append("仅用于本次模型输入（不写入日志/缓存/磁盘）：源 ").append(info.format().toUpperCase(Locale.ROOT))
                .append(' ').append(info.width()).append('×').append(info.height());
        if (info.animated()) {
            note.append("，取第 ").append(frame).append('/').append(info.frames()).append(" 帧");
        } else {
            note.append("，完整静态图");
        }
        note.append("；输出 PNG ").append(visual.width()).append('×').append(visual.height());
        if (visual.scaled()) {
            note.append("（已按像素/字节上限缩小）");
        }
        if (info.exifOrientation() > 1) {
            note.append("；已按 EXIF 方向 ").append(info.exifOrientation()).append(" 校正");
        }
        return note.toString();
    }
}
