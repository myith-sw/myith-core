package com.myith.core.adapter.out.persistence;

import com.myith.core.application.port.OutboxRepository;
import com.myith.core.common.PayloadLimit;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
public class OutboxRepositoryAdapter implements OutboxRepository {

    private final OutboxJpaRepository jpaRepository;

    public OutboxRepositoryAdapter(OutboxJpaRepository jpaRepository) {
        this.jpaRepository = jpaRepository;
    }

    @Override
    public void save(String aggregateType, String aggregateId, UUID eventId,
                     String eventType, String payloadJson) {
        PayloadLimit.encode(payloadJson); // 저장 직전에 실제 UTF-8 길이를 확인한다.
        OutboxJpaEntity entity = OutboxJpaEntity.create(
                aggregateType, aggregateId, eventId, eventType, payloadJson
        );
        jpaRepository.save(entity);
    }

    @Override
    public List<OutboxEvent> findPending() {
        return jpaRepository.findByStatusOrderByCreatedAtAsc("PENDING").stream()
                .map(e -> new OutboxEvent(e.getId(), e.getEventId(),
                        e.getEventType(), e.getPayload(), e.getRetryCount()))
                .toList();
    }

    @Override
    public void markPublished(Long id) {
        jpaRepository.findById(id).ifPresent(e -> {
            e.markPublished();
            jpaRepository.save(e);
        });
    }

    @Override
    public void incrementRetry(Long id) {
        jpaRepository.findById(id).ifPresent(e -> {
            e.incrementRetry();
            jpaRepository.save(e);
        });
    }

    @Override
    public void markFailed(Long id) {
        jpaRepository.findById(id).ifPresent(e -> {
            e.markFailed();
            jpaRepository.save(e);
        });
    }

    @Override
    public Set<String> recentAggregateIds(List<String> ids, String eventType, Instant since) {
        return ids.isEmpty() ? Set.of() : jpaRepository.recentAggregateIds(ids, eventType, since);
    }

    @Override
    public java.util.Optional<EnhancementRequest> findOwnedEnhancement(java.util.UUID eventId, Long userId) {
        return jpaRepository.findOwnedEnhancement(eventId, userId)
                .map(row -> new EnhancementRequest(row.getCreatedAt(), row.getQuestId(), row.getRoadmapId()));
    }
}
