package com.sprig.document.odf;

import com.sprig.application.SprigException;
import com.sprig.document.image.ImageSupport;
import com.sprig.domain.document.DocumentFormat;
import com.sprig.domain.document.DocumentVisualPayload;
import com.sprig.domain.document.DocumentVisualRequest;
import com.sprig.domain.document.DocumentVisualResult;
import org.odftoolkit.odfdom.doc.OdfDocument;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * ODT/ODP 的视觉输入：只支持 image:N 提取嵌入图片并转 PNG；不伪造整页渲染。
 * 仅返回本次模型调用所需字节，不写日志、缓存或磁盘。
 */
final class OdfVisuals {

    private static final Pattern IMAGE_LOCATION = Pattern.compile("^image:([1-9]\\d{0,5})$");

    private OdfVisuals() {
    }

    static DocumentVisualResult renderImage(Path file, OdfKind kind, DocumentFormat format,
                                            DocumentVisualRequest request, String pageRejectMessage) {
        String location = request.normalizedLocation();
        if (location.isBlank()) {
            location = "image:1";
        }
        if (location.startsWith("page:") || location.startsWith("pages:") || location.startsWith("slide:")
                || location.startsWith("slides:")) {
            throw new SprigException(pageRejectMessage);
        }
        Matcher matcher = IMAGE_LOCATION.matcher(location);
        if (!matcher.matches()) {
            throw new SprigException("不支持的视觉定位: " + request.location()
                    + "（" + kind.shortName() + " 仅支持 image:N 提取嵌入图片；不支持整页视觉渲染）");
        }
        int index = Integer.parseInt(matcher.group(1));
        try (OdfContainer.Loaded loaded = OdfContainer.open(file, kind)) {
            OdfImages images = OdfImages.collect(loaded.contentRoot());
            OdfImages.Ref ref = images.byIndex(index);
            if (ref.external()) {
                throw new SprigException("第 " + index + " 张图片是外部链接（" + OdfImages.shortHref(ref)
                        + "）；出于安全与离线限制不访问外部资源，请将图片嵌入文档后再试");
            }
            byte[] embedded = OdfMedia.embeddedBytes(loaded.document(), ref.href(), OdfMedia.MAX_IMAGE_BYTES);
            if (embedded == null) {
                throw new SprigException("第 " + index + " 张嵌入图片的数据缺失（href=" + ref.href() + "），无法提取");
            }
            ImageSupport.Visual visual = ImageSupport.renderForModel(embedded, 0,
                    request.maxPixelsPerImage(), request.maxTotalBytes());
            String note = visualNote(kind, index, images.count(), visual);
            DocumentVisualPayload payload = new DocumentVisualPayload("image:" + index, "image/png",
                    visual.data(), visual.width(), visual.height(), note);
            List<String> missing = new ArrayList<>();
            missing.add("仅提取第 " + index + " 张嵌入图片并转为 PNG；未渲染页面文字与版式（无整页渲染引擎）");
            String coverage = "image:" + index + "（第 " + index + "/" + images.count() + " 张嵌入图片）";
            return new DocumentVisualResult(format, "", List.of(payload), missing, coverage, note);
        }
    }

    private static String visualNote(OdfKind kind, int index, int total, ImageSupport.Visual visual) {
        StringBuilder note = new StringBuilder();
        note.append("ODF 嵌入图片 ").append(index).append('/').append(total).append("（")
                .append(kind.shortName()).append("），仅用于本次模型输入（不写入日志/缓存/磁盘）：源 ")
                .append(visual.sourceFormat().toUpperCase(Locale.ROOT)).append(' ')
                .append(visual.sourceWidth()).append('×').append(visual.sourceHeight());
        if (visual.exifOrientation() > 1) {
            note.append("，已按 EXIF 方向 ").append(visual.exifOrientation()).append(" 校正");
        }
        note.append("；输出 PNG ").append(visual.width()).append('×').append(visual.height());
        if (visual.scaled()) {
            note.append("（已按像素/字节上限缩小）");
        }
        if (visual.sourceFrames() > 1) {
            note.append("；源图为 ").append(visual.sourceFrames()).append(" 帧动图，仅取首帧，动画未保留");
        }
        return note.toString();
    }
}
