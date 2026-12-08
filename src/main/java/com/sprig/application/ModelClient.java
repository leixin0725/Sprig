package com.sprig.application;

import com.sprig.domain.ChatMessage;
import com.sprig.domain.RequestStatus;

import java.util.List;
import java.util.function.Consumer;

/**
 * 模型流式调用端口，隔离 LangChain4j 与供应商协议细节。
 */
public interface ModelClient {

    interface ModelExecution {
        void cancel();
    }

    record ModelTerminal(
            RequestStatus status,
            String finalText,
            String errorMessage
    ) {
    }

    ModelExecution streamChat(
            List<ChatMessage> history,
            Consumer<String> onDelta,
            Consumer<ModelTerminal> onTerminal
    );
}
