package com.myith.core.adapter.out.persistence;

import com.myith.core.application.port.ProcessedEventRepository;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface ProcessedEventJpaRepository
        extends JpaRepository<ProcessedEventJpaEntity, UUID>, ProcessedEventRepository {
    @Override
    @Modifying
    @Query(value = """
            INSERT INTO processed_event (event_id, consumed_at)
            VALUES (:eventId, CURRENT_TIMESTAMP)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("eventId") UUID eventId);
}
