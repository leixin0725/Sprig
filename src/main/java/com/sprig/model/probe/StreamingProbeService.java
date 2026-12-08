package com.sprig.model.probe;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.CompleteToolCall;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.model.output.FinishReason;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 阶段 00 模型流式协议探针：验证终态区分、取消句柄、超时与工具调用组装。
 */
public final class StreamingProbeService {

    public enum ProbeOutcome {
        COMPLETE,
        TOOL_CALL,
        TRUNCATED,
        UNKNOWN_FINISH,
        CANCELLED,
        FAILED
    }

    public record ProbeResult(
            ProbeOutcome outcome,
            String text,
            List<ToolExecutionRequest> toolCalls,
            FinishReason rawFinishReason,
            Throwable error
    ) {
    }

    public static final class ProbeExecution {
        private final CompletableFuture<ProbeResult> future;
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicReference<StreamingHandle> handleRef = new AtomicReference<>();
        private final StringBuilder accumulated = new StringBuilder();

        ProbeExecution(CompletableFuture<ProbeResult> future) {
            this.future = future;
        }

        public void cancel() {
            if (cancelled.compareAndSet(false, true)) {
                StreamingHandle handle = handleRef.get();
                if (handle != null) {
                    handle.cancel();
                }
                future.complete(new ProbeResult(
                        ProbeOutcome.CANCELLED,
                        accumulated.toString(),
                        List.of(),
                        null,
                        null));
            }
        }

        public CompletableFuture<ProbeResult> future() {
            return future;
        }

        void bindHandle(StreamingHandle handle) {
            if (handle != null && handleRef.compareAndSet(null, handle) && cancelled.get()) {
                handle.cancel();
            }
        }

        void appendText(String delta) {
            if (delta != null) {
                accumulated.append(delta);
            }
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        String currentText() {
            return accumulated.toString();
        }
    }

    public ProbeExecution execute(
            StreamingChatModel model,
            ChatRequest request,
            Duration timeout,
            Consumer<String> onDelta) {
        Objects.requireNonNull(model, "model must not be null");
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(timeout, "timeout must not be null");

        CompletableFuture<ProbeResult> future = new CompletableFuture<>();
        ProbeExecution execution = new ProbeExecution(future);
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sprig-probe-timeout");
            t.setDaemon(true);
            return t;
        });

        var timeoutTask = scheduler.schedule(() -> {
            if (!execution.isCancelled() && !future.isDone()) {
                StreamingHandle handle = execution.handleRef.get();
                if (handle != null) {
                    handle.cancel();
                }
                future.complete(new ProbeResult(
                        ProbeOutcome.FAILED,
                        execution.currentText(),
                        List.of(),
                        null,
                        new TimeoutException("Model stream timed out after " + timeout)));
            }
        }, timeout.toMillis(), TimeUnit.MILLISECONDS);

        future.whenComplete((r, ex) -> {
            timeoutTask.cancel(false);
            scheduler.shutdown();
        });

        model.chat(request, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
                if (context != null) {
                    execution.bindHandle(context.streamingHandle());
                }
                if (execution.isCancelled() || future.isDone()) {
                    return;
                }
                String delta = partialResponse.text();
                execution.appendText(delta);
                if (onDelta != null && delta != null && !delta.isEmpty()) {
                    onDelta.accept(delta);
                }
            }

            @Override
            public void onPartialResponse(String partialResponse) {
                if (execution.isCancelled() || future.isDone()) {
                    return;
                }
                execution.appendText(partialResponse);
                if (onDelta != null && partialResponse != null && !partialResponse.isEmpty()) {
                    onDelta.accept(partialResponse);
                }
            }

            @Override
            public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
                if (context != null) {
                    execution.bindHandle(context.streamingHandle());
                }
            }

            @Override
            public void onCompleteToolCall(CompleteToolCall completeToolCall) {
                // 完整工具列表以 onCompleteResponse 中的 AiMessage 为准
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                if (execution.isCancelled() || future.isDone()) {
                    return;
                }
                AiMessage aiMessage = completeResponse.aiMessage();
                String finalText = aiMessage != null && aiMessage.text() != null
                        ? aiMessage.text()
                        : execution.currentText();
                List<ToolExecutionRequest> toolCalls = aiMessage != null && aiMessage.toolExecutionRequests() != null
                        ? List.copyOf(aiMessage.toolExecutionRequests())
                        : List.of();
                FinishReason finishReason = completeResponse.finishReason();
                ProbeOutcome outcome = classifyFinishReason(finishReason, toolCalls);
                future.complete(new ProbeResult(outcome, finalText, toolCalls, finishReason, null));
            }

            @Override
            public void onError(Throwable error) {
                if (execution.isCancelled() || future.isDone()) {
                    return;
                }
                future.complete(new ProbeResult(
                        ProbeOutcome.FAILED,
                        execution.currentText(),
                        List.of(),
                        null,
                        error));
            }
        });

        return execution;
    }

    private static ProbeOutcome classifyFinishReason(FinishReason reason, List<ToolExecutionRequest> toolCalls) {
        if (reason == null) {
            return ProbeOutcome.UNKNOWN_FINISH;
        }
        return switch (reason) {
            case STOP -> ProbeOutcome.COMPLETE;
            case TOOL_EXECUTION -> toolCalls.isEmpty() ? ProbeOutcome.UNKNOWN_FINISH : ProbeOutcome.TOOL_CALL;
            case LENGTH -> ProbeOutcome.TRUNCATED;
            case CONTENT_FILTER, OTHER -> ProbeOutcome.UNKNOWN_FINISH;
        };
    }
}
