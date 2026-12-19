package com.sprig.model;

import com.sprig.domain.document.DocumentVisualPayload;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VisualContextTest {
    @Test
    void onlyIdenticalVersionsAndSizesAreReused() {
        var context = new VisualContext();
        var batch = new ArrayList<DocumentVisualPayload>();
        for (String version : List.of("a", "a", "b")) {
            context.collect("", List.of(new DocumentVisualPayload("a.pdf · page:1", "image/png",
                    new byte[]{1}, 10, 10, "", version)), batch);
        }
        assertEquals(2, batch.size());
        context.collect("", List.of(new DocumentVisualPayload("a.pdf · page:1", "image/png",
                new byte[]{1}, 20, 20, "", "b")), batch);
        assertEquals(3, batch.size());
    }

    @Test
    void unsupportedImageFallsBackOnceWithoutLosingUserText() {
        var context = new VisualContext();
        assertTrue(VisualContext.imageRejected(new Exception("model does not support images")));
        assertFalse(VisualContext.imageRejected(new Exception("timeout")));
        var messages = new ArrayList<ChatMessage>();
        messages.add(UserMessage.from("question"));
        messages.add(UserMessage.from(ImageContent.from("AQ==", "image/png")));
        assertTrue(context.dropRejectedImages(messages));
        assertTrue(context.disabled());
        assertEquals(UserMessage.from("question"), messages.getFirst());
        assertEquals(2, messages.size());
        assertFalse(context.dropRejectedImages(messages));
    }
}
