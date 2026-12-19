package com.sprig.application;

import com.sprig.domain.AppSettings;
import com.sprig.domain.ContextReference;
import com.sprig.domain.ReferenceScope;
import com.sprig.domain.ReferenceTargetType;
import com.sprig.domain.AppTheme;
import com.sprig.domain.ModelProviderPreset;
import com.sprig.domain.RequestStatus;
import com.sprig.domain.document.DocumentFormat;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PdfVisualAccessTest {
    @Test
    void explicitDecisionIsBoundToRequestFileAndVersion() {
        var calls = new AtomicInteger();
        var stopped = new AtomicBoolean();
        var settings = new AppSettings(ModelProviderPreset.OPENAI, "https://example.invalid/v1",
                "gpt-4o-mini", "", AppTheme.LIGHT);
        var listener = new ChatStreamListener() {
            public boolean onVisualPermission(VisualAccessRequest request) { return calls.incrementAndGet() == 1; }
            public void onDelta(String ws, String node, String id, String delta) {}
            public void onTerminal(String ws, String node, String id, RequestStatus status, String text, String error) {}
            public void onPersistenceFailure(String ws, String node, String id, Throwable error) {}
        };
        var broker = VisualAccessCoordinator.bind(listener, settings, stopped::get, "r1", List.of());
        assertEquals(VisualAccessBroker.Outcome.APPROVED, broker.requestAccess(page("a", 1)));
        assertEquals(VisualAccessBroker.Outcome.APPROVED, broker.requestAccess(page("a", 4)));
        assertEquals(1, calls.get());
        assertEquals(VisualAccessBroker.Outcome.DENIED, broker.requestAccess(page("b", 1)));
        assertEquals(VisualAccessBroker.Outcome.DENIED, broker.requestAccess(page("b", 3)));
        assertEquals(2, calls.get());
        var next = VisualAccessCoordinator.bind(listener, settings, stopped::get, "r2", List.of());
        assertEquals(VisualAccessBroker.Outcome.DENIED, next.requestAccess(page("a", 1)));
        stopped.set(true);
        assertEquals(VisualAccessBroker.Outcome.CANCELLED, broker.requestAccess(page("a", 2)));
        assertEquals(3, calls.get());
    }

    @Test
    void onlyTheUploadedPdfVersionInThisTurnIsCovered() {
        var ref = new ContextReference("tmp", "n", ReferenceTargetType.FILE, "files/a.pdf", "a.pdf",
                ReferenceScope.TEMPORARY, Instant.now(), "page:1", "", "a", 1, 2);
        var settings = new AppSettings(ModelProviderPreset.OPENAI, "https://example.invalid/v1",
                "gpt-4o-mini", "", AppTheme.LIGHT);
        var broker = VisualAccessCoordinator.bind(ChatStreamListener.NONE, settings, () -> false, "r1",
                List.of(ref.asUpload("w")));
        assertEquals(VisualAccessBroker.Outcome.APPROVED, broker.requestAccess(page("a", 3)));
        assertEquals(VisualAccessBroker.Outcome.DENIED, broker.requestAccess(page("b", 1)));
        assertEquals(VisualAccessBroker.Outcome.DENIED, broker.requestAccess(new VisualAccessRequest(
                "w", "n", "", "files/discovered.pdf", DocumentFormat.PDF, "page:1", 4, "", "", "a")));
        assertEquals(VisualAccessBroker.Outcome.DENIED, broker.requestAccess(new VisualAccessRequest(
                "other", "n", "", "files/a.pdf", DocumentFormat.PDF, "page:1", 4, "", "", "a")));
        var regular = VisualAccessCoordinator.bind(ChatStreamListener.NONE, settings, () -> false, "r2", List.of(ref));
        assertEquals(VisualAccessBroker.Outcome.DENIED, regular.requestAccess(page("a", 1)));
        var retry = VisualAccessCoordinator.bind(ChatStreamListener.NONE, settings, () -> false, "r3", List.of());
        assertEquals(VisualAccessBroker.Outcome.DENIED, retry.requestAccess(page("a", 1)));
    }

    private VisualAccessRequest page(String version, int page) {
        return new VisualAccessRequest("w", "n", "", "files/a.pdf", DocumentFormat.PDF,
                "page:" + page, 4, "", "", version);
    }
}
