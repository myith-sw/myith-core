package com.myith.core.application.port;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface OutboxRepository {

    void save(String aggregateType, String aggregateId, UUID eventId,
              String eventType, String payloadJson);

    List<OutboxEvent> findPending();

    void markPublished(Long id);

    void incrementRetry(Long id);

    void markFailed(Long id);

    Set<String> recentAggregateIds(List<String> ids, String eventType, Instant since);

    Optional<EnhancementRequest> findOwnedEnhancement(UUID eventId, Long userId);

    record EnhancementRequest(Instant createdAt, Long questId, Long roadmapId) {}

    record OutboxEvent(Long id, UUID eventId, String eventType,
                       String payload, int retryCount) {}
}
