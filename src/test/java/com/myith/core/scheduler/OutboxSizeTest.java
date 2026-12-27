package com.myith.core.scheduler;

import com.myith.core.adapter.out.persistence.OutboxJpaRepository;
import com.myith.core.adapter.out.persistence.OutboxRepositoryAdapter;
import com.myith.core.application.port.OutboxRepository;
import com.myith.core.common.PayloadLimit;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OutboxSizeTest {
    @Test
    void eventSizeIsMeasuredInUtf8BytesBeforePersistenceAndDelivery() {
        var storage = mock(OutboxJpaRepository.class);
        var adapter = new OutboxRepositoryAdapter(storage);
        UUID id = UUID.randomUUID();
        String json = "{\"text\":\"" + "가".repeat(350000) + "\"}";
        assertThrows(PayloadLimit.BodyTooLargeException.class,
                () -> adapter.save("Roadmap", "1", id, "RoadmapGenerationRequested", json));
        verifyNoInteractions(storage);
        assertEquals(1048576, PayloadLimit.encode("a".repeat(1048576)).length);

        var queue = mock(OutboxRepository.class);
        var broker = mock(RabbitTemplate.class);
        when(queue.findPending()).thenReturn(List.of(
                new OutboxRepository.OutboxEvent(7L, id, "RoadmapGenerationRequested", json, 0)));
        new OutboxRelayScheduler(queue, broker, "test", 3).relay();
        verify(queue).markFailed(7L);
        verifyNoInteractions(broker);
    }
}
