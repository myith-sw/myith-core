package com.myith.core.adapter.in.messaging;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.myith.core.adapter.in.sse.SseRegistry;
import com.myith.core.application.port.AiEnhancementResultStore;
import com.myith.core.application.roadmap.WorkerEventService;
import com.myith.core.common.IdCodec;
import com.myith.core.common.PayloadLimit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/** fanout 메시지의 형식을 확인하고 상태 변경 이벤트만 트랜잭션으로 보낸다. */
@Component
public class WorkerEventConsumer {
    private static final Logger log = LoggerFactory.getLogger(WorkerEventConsumer.class);

    private final SseRegistry sse;
    private final WorkerEventService service;
    private final ObjectReader reader;
    private final AiEnhancementResultStore results;
    private final int resultTtlMinutes;

    public WorkerEventConsumer(SseRegistry sse, WorkerEventService service, ObjectMapper mapper,
                               AiEnhancementResultStore results,
                               @Value("${policy.ai-enhancement.result-ttl-minutes}") int resultTtlMinutes) {
        this.results = results;
        this.resultTtlMinutes = resultTtlMinutes;
        this.sse = sse;
        this.service = service;
        this.reader = mapper.readerFor(JsonNode.class)
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    @RabbitListener(queues = "#{instanceQueue.name}")
    public void handleWorkerEvent(Message message) {
        if (message.getBody().length > PayloadLimit.MAX_BYTES) {
            log.warn("Skipping oversized worker event");
            return;
        }
        var headers = message.getMessageProperties().getHeaders();
        UUID id = uuid(headers.get("eventId"));
        if (id == null || !(headers.get("eventType") instanceof String type)) {
            log.warn("Skipping worker event with invalid headers");
            return;
        }

        JsonNode payload;
        try {
            payload = reader.readTree(message.getBody());
        } catch (IOException error) {
            log.warn("Skipping invalid worker event JSON, eventId={}", id);
            return;
        }
        if (payload == null || !payload.isObject()) {
            log.warn("Skipping non-object worker event, eventId={}", id);
            return;
        }
        Long roadmapId = positiveId(payload.path("roadmapId"));
        switch (type) {
            case "RoadmapGenerationProgress" -> {
                JsonNode percent = payload.path("percent");
                String step = payload.path("step").textValue();
                if (roadmapId == null || step == null || step.isBlank() || step.length() > 100
                        || !percent.isIntegralNumber() || !percent.canConvertToInt()
                        || percent.intValue() < 0 || percent.intValue() > 100) return;
                if (sse.hasConnection(roadmapId)) {
                    sse.send(roadmapId, "progress", Map.of("step", step, "percent", percent.intValue()));
                }
            }
            case "StarFeedbackCompleted" -> {
                // 큐에 남은 이전 형식도 진행률과 같이 인스턴스별로 전달한다.
                if (roadmapId != null && sse.hasConnection(roadmapId)) {
                    sse.send(roadmapId, "starFeedback", payload.toString());
                }
            }
            case "CompetencyExtracted" -> {
                if (roadmapId == null) {
                    log.warn("Skipping extraction with invalid roadmapId, eventId={}", id);
                    return;
                }
                try {
                    service.competencyExtracted(id, roadmapId);
                } catch (RuntimeException error) {
                    // 서비스 트랜잭션이 롤백된 뒤에만 예외를 흡수한다. 복구 스캔이 다시 시도한다.
                    log.error("Assembly rolled back for roadmap {}, eventId={} ({})",
                            roadmapId, id, error.getClass().getSimpleName());
                }
            }
            case "JobProfileBuilt" -> {
                String code = payload.path("jobCode").textValue();
                if (code != null && !code.isBlank() && service.jobProfileBuilt(id)) {
                    log.info("JobProfileBuilt received, eventId={}", id);
                }
            }
            case "AiEnhancementCompleted" -> {
                UUID request = uuid(payload.path("requestId").textValue());
                if (request == null || (payload.hasNonNull("roadmapId") && roadmapId == null)) {
                    log.warn("Skipping invalid enhancement identifiers, eventId={}", id);
                    return;
                }
                service.enhancementCompleted(id, roadmapId, request.toString(), payload.toString());
            }
            default -> log.debug("Skipping unknown worker event, eventId={}", id);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onGenerationFinished(WorkerEventService.GenerationFinished result) {
        long id = result.roadmapId();
        if (!sse.hasConnection(id)) return;
        if (result.ready()) {
            // Worker가 최종 진행률까지 발행하므로 완료 알림만 보낸다.
            sse.send(id, "done", Map.of("roadmapId", IdCodec.encode(id, "rmp_")));
        } else {
            sse.send(id, "error", Map.of(
                    "code", "GENERATION_FAILED", "message", "직무 프로필을 찾을 수 없습니다."));
        }
        sse.complete(id);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onEnhancementReceived(WorkerEventService.EnhancementReceived result) {
        // 인메모리 캐시는 DB 롤백에 참여하지 않으므로 커밋이 끝난 뒤에 채운다.
        results.save(result.requestId(), result.payload(), resultTtlMinutes);
        if (result.roadmapId() != null && sse.hasConnection(result.roadmapId())) {
            sse.send(result.roadmapId(), "aiEnhancementCompleted", Map.of("requestId", "aie_" + result.requestId()));
        }
    }

    private static UUID uuid(Object value) {
        if (!(value instanceof String text) || text.length() != 36) return null;
        try {
            UUID id = UUID.fromString(text);
            return id.toString().equalsIgnoreCase(text) ? id : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Long positiveId(JsonNode value) {
        if (value.isIntegralNumber() && value.canConvertToLong()) {
            return value.longValue() > 0 ? value.longValue() : null;
        }
        // 기존 Worker가 보낸 숫자 문자열도 허용하되 실수, 음수, 범위 초과는 거른다.
        if (!value.isTextual() || !value.textValue().matches("[1-9][0-9]{0,18}")) return null;
        try {
            return Long.valueOf(value.textValue());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
