package com.myith.core.adapter.in.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myith.core.adapter.in.sse.SseRegistry;
import com.myith.core.application.port.AiEnhancementResultStore;
import com.myith.core.application.port.OutboxRepository;
import com.myith.core.application.port.OutboxRepository.OutboxEvent;
import com.myith.core.application.roadmap.WorkerEventService;
import com.myith.core.config.RabbitConfig;
import com.myith.core.scheduler.OutboxRelayScheduler;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.MessageListener;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Worker의 scripts/check_delivery.py에서 선택적으로 실행한다. DB, 브라우저, 외부 모델은 사용하지 않는다. */
public final class WorkerDeliveryCheck {
    private WorkerDeliveryCheck() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !args[0].matches("[0-9]{4,5}")) {
            throw new IllegalArgumentException("Worker 검사 스크립트로 임시 브로커를 먼저 실행하세요.");
        }
        int port = Integer.parseInt(args[0]);
        if (port < 1024 || port > 65535 || port == 5672) {
            throw new IllegalArgumentException("임시 브로커의 할당 포트가 필요합니다.");
        }
        var connection = new CachingConnectionFactory("127.0.0.1", port);
        try {
            verifyDelivery(connection);
        } finally {
            connection.destroy();
        }
    }

    private static void verifyDelivery(CachingConnectionFactory connection) throws Exception {
        var config = new RabbitConfig();
        var admin = new RabbitAdmin(connection);
        var queue = config.instanceQueue("test");
        admin.declareQueue(queue);
        admin.declareBinding(config.workerFanoutBinding(queue, config.workerFanoutExchange()));

        var mapper = new ObjectMapper();
        var requestId = UUID.randomUUID();
        var roadmap = new OutboxEvent(1L, UUID.randomUUID(), "RoadmapGenerationRequested",
                mapper.writeValueAsString(Map.of("userId", 7, "roadmapId", 42, "jobCode", "backend",
                        "profileVersion", 1, "narrative", Map.of("strength", "자료 정리"))), 0);
        var star = new OutboxEvent(2L, requestId, "AiEnhancementRequested",
                mapper.writeValueAsString(Map.of("requestId", requestId.toString(), "userId", 7,
                        "questId", 5, "roadmapId", 42, "star", Map.of(
                                "situation", "수업", "task", "분석", "action", "", "result", ""))), 0);
        var store = mock(OutboxRepository.class);
        when(store.findPending()).thenReturn(List.of(roadmap, star));
        var service = mock(WorkerEventService.class);
        var sse = mock(SseRegistry.class);
        when(sse.hasConnection(42L)).thenReturn(true);
        var consumer = new WorkerEventConsumer(sse, service, mapper, mock(AiEnhancementResultStore.class), 30);

        // 자동 삭제 큐가 응답 사이에 닫히지 않도록 한 소비자가 끝까지 구독한다.
        var replies = new CountDownLatch(6);
        var listener = new SimpleMessageListenerContainer(connection);
        listener.setQueueNames(queue.getName());
        listener.setMessageListener((MessageListener) message -> {
            consumer.handleWorkerEvent(message);
            replies.countDown();
        });
        listener.start();
        try {
            new OutboxRelayScheduler(store, new RabbitTemplate(connection),
                    config.coreEventsExchange().getName(), 3).relay();
            verify(store).markPublished(1L);
            verify(store).markPublished(2L);
            assertThat(replies.await(12, TimeUnit.SECONDS)).as("Worker 응답 6건").isTrue();
        } finally {
            listener.stop();
        }

        var notifications = ArgumentCaptor.forClass(Object.class);
        verify(sse, times(4)).send(eq(42L), eq("progress"), notifications.capture());
        assertThat(notifications.getAllValues().stream().map(data -> ((Map<?, ?>) data).get("percent")).toList())
                .isEqualTo(List.of(25, 60, 90, 100));
        verify(service).competencyExtracted(any(UUID.class), eq(42L));
        var json = ArgumentCaptor.forClass(String.class);
        verify(service).enhancementCompleted(any(UUID.class), eq(42L), eq(requestId.toString()), json.capture());
        var result = mapper.readTree(json.getValue());
        assertThat(result.path("userId").longValue()).isEqualTo(7L);
        assertThat(result.path("questId").longValue()).isEqualTo(5L);
        assertThat(result.path("status").textValue()).isEqualTo("FAILED");
        System.out.println("Core ↔ Worker: progress=25/60/90/100 competencies=1 enhancement=FAILED ids=matched");
    }
}
