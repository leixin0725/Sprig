package com.sprig.application;

/**
 * 视觉识别许可端口：只在用户明确许可后，适配器生成的图片才会进入模型消息。
 * 图片字节不进入工具结果文本、日志、SQLite 或检索缓存。
 */
@FunctionalInterface
public interface VisualAccessBroker {

    enum Outcome { APPROVED, DENIED, UNSUPPORTED, CANCELLED }

    Outcome requestAccess(VisualAccessRequest request);

    VisualAccessBroker DENY = request -> Outcome.DENIED;
}
