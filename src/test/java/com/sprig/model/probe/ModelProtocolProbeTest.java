package com.sprig.model.probe;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelProtocolProbeTest {

    private final StreamingProbeService service = new StreamingProbeService();

    private static ChatRequest simpleRequest(String text) {
        return ChatRequest.builder()
                .messages(List.of(UserMessage.from(text)))
                .build();
    }

    @Test
    void handlesNormalStreamingCompletion() throws Exception {
        StreamingChatModel fakeModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("你好");
                handler.onPartialResponse("，世界");
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("你好，世界"))
                        .finishReason(FinishReason.STOP)
                        .build());
            }
        };

        StringBuilder streamed = new StringBuilder();
        var exec = service.execute(fakeModel, simpleRequest("hi"), Duration.ofSeconds(2), streamed::append);
        var result = exec.future().get(2, TimeUnit.SECONDS);

        assertEquals(StreamingProbeService.ProbeOutcome.COMPLETE, result.outcome());
        assertEquals("你好，世界", result.text());
        assertEquals("你好，世界", streamed.toString());
    }

    @Test
    void distinguishesTruncatedAndUnknownFinishReasons() throws Exception {
        StreamingChatModel truncatedModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("半截回答");
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("半截回答"))
                        .finishReason(FinishReason.LENGTH)
                        .build());
            }
        };

        var truncated = service.execute(truncatedModel, simpleRequest("q"), Duration.ofSeconds(2), null)
                .future().get(2, TimeUnit.SECONDS);
        assertEquals(StreamingProbeService.ProbeOutcome.TRUNCATED, truncated.outcome());

        StreamingChatModel unknownModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse("未知终态");
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from("未知终态"))
                        .finishReason(null)
                        .build());
            }
        };

        var unknown = service.execute(unknownModel, simpleRequest("q"), Duration.ofSeconds(2), null)
                .future().get(2, TimeUnit.SECONDS);
        assertEquals(StreamingProbeService.ProbeOutcome.UNKNOWN_FINISH, unknown.outcome());
    }

    @Test
    void assemblesToolCallIdAndArguments() throws Exception {
        StreamingChatModel toolModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                ToolExecutionRequest req = ToolExecutionRequest.builder()
                        .id("call_001")
                        .name("echo_note")
                        .arguments("{\"note\":\"课程约束\"}")
                        .build();
                handler.onPartialToolCall(
                        PartialToolCall.builder().index(0).id("call_001").name("echo_note").partialArguments("{\"note\":").build(),
                        new PartialToolCallContext(new FakeHandle()));
                handler.onCompleteToolCall(new CompleteToolCall(0, req));
                handler.onCompleteResponse(ChatResponse.builder()
                        .aiMessage(AiMessage.from(List.of(req)))
                        .finishReason(FinishReason.TOOL_EXECUTION)
                        .build());
            }
        };

        var result = service.execute(toolModel, simpleRequest("call tool"), Duration.ofSeconds(2), null)
                .future().get(2, TimeUnit.SECONDS);
        assertEquals(StreamingProbeService.ProbeOutcome.TOOL_CALL, result.outcome());
        assertEquals(1, result.toolCalls().size());
        assertEquals("call_001", result.toolCalls().getFirst().id());
        assertEquals("echo_note", result.toolCalls().getFirst().name());
        assertEquals("{\"note\":\"课程约束\"}", result.toolCalls().getFirst().arguments());
    }

    @Test
    void handlesTimeoutAndCancellation() throws Exception {
        StreamingChatModel hangingModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                // 模拟远端无响应
            }
        };

        var timedOut = service.execute(hangingModel, simpleRequest("slow"), Duration.ofMillis(80), null)
                .future().get(2, TimeUnit.SECONDS);
        assertEquals(StreamingProbeService.ProbeOutcome.FAILED, timedOut.outcome());
        assertInstanceOf(TimeoutException.class, timedOut.error());

        FakeHandle handle = new FakeHandle();
        CountDownLatch firstChunk = new CountDownLatch(1);
        StreamingChatModel slowStreamModel = new StreamingChatModel() {
            @Override
            public void chat(ChatRequest request, StreamingChatResponseHandler handler) {
                handler.onPartialResponse(new PartialResponse("部分"), new PartialResponseContext(handle));
                firstChunk.countDown();
            }
        };

        var exec = service.execute(slowStreamModel, simpleRequest("cancel me"), Duration.ofSeconds(5), null);
        assertTrue(firstChunk.await(1, TimeUnit.SECONDS));
        exec.cancel();
        var cancelled = exec.future().get(1, TimeUnit.SECONDS);

        assertEquals(StreamingProbeService.ProbeOutcome.CANCELLED, cancelled.outcome());
        assertEquals("部分", cancelled.text());
        assertTrue(handle.isCancelled());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "DEEPSEEK_API_KEY", matches = ".+")
    void verifiesRealDeepSeekStreamingAndToolCall() throws Exception {
        StreamingChatModel model = DeepSeekProbeRunner.createModelFromEnv();
        ChatRequest request = DeepSeekProbeRunner.buildToolProbeRequest("请调用 echo_note 工具，参数 note 为 \"ok\"。");
        var result = service.execute(model, request, Duration.ofSeconds(25), null)
                .future().get(30, TimeUnit.SECONDS);
        assertTrue(result.outcome() == StreamingProbeService.ProbeOutcome.TOOL_CALL
                || result.outcome() == StreamingProbeService.ProbeOutcome.COMPLETE);
    }

    private static final class FakeHandle implements StreamingHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);

        @Override
        public void cancel() {
            cancelled.set(true);
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get();
        }
    }
}
