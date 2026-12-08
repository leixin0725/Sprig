package com.sprig.model;

import com.sprig.application.ModelClient;
import com.sprig.domain.ChatMessage;
import com.sprig.domain.MessageRole;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.ToolCallSummary;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 离线预览与测试用假模型客户端，模拟流式分段输出与取消。
 */
public final class FakeModelClient implements ModelClient {

    private final long chunkDelayMs;

    public FakeModelClient() {
        this(45);
    }

    public FakeModelClient(long chunkDelayMs) {
        this.chunkDelayMs = chunkDelayMs;
    }

    @Override
    public ModelExecution streamChat(
            ChatTurnRequest turnRequest,
            Consumer<String> onDelta,
            Consumer<ToolCallSummary> onToolCall,
            Consumer<ModelTerminal> onTerminal) {
        AtomicBoolean cancelled = new AtomicBoolean(false);
        List<ChatMessage> history = turnRequest.history();
        String lastUser = history.stream()
                .filter(m -> m.role() == MessageRole.USER)
                .reduce((a, b) -> b)
                .map(ChatMessage::content)
                .orElse("");

        List<String> chunks = List.of(
                "### 离线预览回复\n\n",
                "已收到你的输入（共 " + lastUser.length() + " 字）。\n\n",
                "| 验证项 | 状态 |\n| --- | --- |\n",
                "| 历史轮次 | " + history.size() + " 条 |\n",
                "| Markdown 表格 | 正常渲染 |\n");

        Thread worker = new Thread(() -> {
            StringBuilder sb = new StringBuilder();
            for (String chunk : chunks) {
                if (cancelled.get()) {
                    return;
                }
                if (chunkDelayMs > 0) {
                    try {
                        Thread.sleep(chunkDelayMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
                if (cancelled.get()) {
                    return;
                }
                sb.append(chunk);
                onDelta.accept(chunk);
            }
            if (!cancelled.get()) {
                onTerminal.accept(new ModelTerminal(
                        RequestStatus.COMPLETED,
                        sb.toString(),
                        null,
                        List.of(),
                        List.of(),
                        new ModelCallMetrics(1, 0, 0, chunkDelayMs * chunks.size())));
            }
        }, "sprig-fake-model");
        worker.setDaemon(true);
        worker.start();

        return () -> {
            cancelled.set(true);
            worker.interrupt();
        };
    }
}
