package com.sprig.model;

import com.sprig.domain.document.DocumentVisualPayload;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.UserMessage;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 只跟踪当前 SDK 消息列表仍持有的页面。不同轮次、版本与分辨率之间不能复用。 */
final class VisualContext {
    static final String REJECTED = "模型拒绝图片输入";
    private record Page(String location, String version, int width, int height) {}
    private final Set<Page> present = new HashSet<>();
    private boolean disabled;

    boolean disabled() {
        return disabled;
    }

    String collect(String text, List<DocumentVisualPayload> images, List<DocumentVisualPayload> batch) {
        int reused = 0;
        for (var image : images) {
            if (image.version().isEmpty() || present.add(new Page(image.location(), image.version(),
                    image.width(), image.height()))) {
                batch.add(image);
            } else {
                reused++;
            }
        }
        return reused == 0 ? text : text + "\n其中 " + reused + " 张复用当前上下文中的同版本页面，不重复附图。";
    }

    static boolean imageRejected(Throwable error) {
        String detail = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT);
        return detail.contains("image") && (detail.contains("does not support")
                || detail.contains("not supported") || detail.contains("only supported by")
                || detail.contains("unsupported image"));
    }

    boolean dropRejectedImages(List<ChatMessage> messages) {
        if (disabled || !messages.removeIf(message -> message instanceof UserMessage user
                && user.contents().stream().anyMatch(ImageContent.class::isInstance))) return false;
        present.clear();
        disabled = true;
        messages.add(UserMessage.from("本轮端点拒绝图片，之前的图片已移除。仅使用可确认的文字证据，说明影响结论的缺失。"));
        return true;
    }
}
