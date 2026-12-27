package com.myith.core.adapter.in.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myith.core.adapter.in.sse.SseRegistry;
import com.myith.core.application.port.AiEnhancementResultStore;
import com.myith.core.application.roadmap.WorkerEventService;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.*;

class WorkerEventConsumerTest {
    private final WorkerEventService service = mock(WorkerEventService.class);
    private final SseRegistry sse = mock(SseRegistry.class);
    private final WorkerEventConsumer consumer = new WorkerEventConsumer(
            sse, service, new ObjectMapper(), mock(AiEnhancementResultStore.class), 30);
    private final UUID id = UUID.randomUUID();

    private Message message(Object type, Object eventId, String payload) {
        return MessageBuilder.withBody(payload.getBytes(StandardCharsets.UTF_8))
                .setHeader("eventType", type).setHeader("eventId", eventId).build();
    }

    @Test
    void progressAndLegacyMessagesStayLocal() {
        when(sse.hasConnection(42L)).thenReturn(true);
        consumer.handleWorkerEvent(message("RoadmapGenerationProgress", id.toString(),
                "{\"roadmapId\":42,\"step\":\"분석\",\"percent\":50}"));
        consumer.handleWorkerEvent(message("StarFeedbackCompleted", id.toString(), "{\"roadmapId\":42}"));

        verify(sse).send(42L, "progress", Map.of("step", "분석", "percent", 50));
        verify(sse).send(42L, "starFeedback", "{\"roadmapId\":42}");
        verifyNoInteractions(service);
    }

    @Test
    void malformedMessagesDoNotClaimEventIds() {
        for (String body : List.of("", "[", "null", "[]", "{}", "{} {}",
                "{\"roadmapId\":1,\"roadmapId\":2}", "{\"roadmapId\":-1}",
                "{\"roadmapId\":1.5}", "{\"roadmapId\":\"9223372036854775808\"}")) {
            consumer.handleWorkerEvent(message("CompetencyExtracted", id.toString(), body));
        }
        consumer.handleWorkerEvent(message("CompetencyExtracted", 123, "{\"roadmapId\":1}"));
        consumer.handleWorkerEvent(message(42, id.toString(), "{\"roadmapId\":1}"));
        consumer.handleWorkerEvent(message("CompetencyExtracted", "1-2-3-4-5", "{\"roadmapId\":1}"));
        consumer.handleWorkerEvent(message("AiEnhancementCompleted", id.toString(), "{\"requestId\":\"\"}"));
        consumer.handleWorkerEvent(message("JobProfileBuilt", id.toString(), "{}"));
        consumer.handleWorkerEvent(message("Unknown", id.toString(), "{}"));
        verifyNoInteractions(sse, service);
    }

    @Test
    void acceptsPositiveNumericStringAndEmptyCompetencies() {
        consumer.handleWorkerEvent(message("CompetencyExtracted", id.toString(),
                "{\"roadmapId\":\"42\",\"competencies\":[]}"));
        verify(service).competencyExtracted(id, 42L);
    }

    @Test
    void oversizedMessagesAndOutOfRangeProgressAreIgnored() {
        String large = "{\"roadmapId\":42,\"extra\":\"" + "a".repeat(1024 * 1024) + "\"}";
        consumer.handleWorkerEvent(message("CompetencyExtracted", id.toString(), large));
        consumer.handleWorkerEvent(message("RoadmapGenerationProgress", id.toString(),
                "{\"roadmapId\":42,\"step\":\"저장\",\"percent\":101}"));
        verifyNoInteractions(sse, service);
    }
}
