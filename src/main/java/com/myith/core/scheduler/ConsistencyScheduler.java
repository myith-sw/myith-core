package com.myith.core.scheduler;

import com.myith.core.application.port.RoadmapRepository;
import com.myith.core.application.roadmap.WorkerEventService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/** 지연된 로드맵의 ID만 읽고 건별 트랜잭션으로 최신 상태를 확인한다. */
@Component
public class ConsistencyScheduler {
    private static final Logger log = LoggerFactory.getLogger(ConsistencyScheduler.class);

    private final RoadmapRepository roadmapRepository;
    private final WorkerEventService workerEvents;
    private final int timeoutSeconds;

    public ConsistencyScheduler(RoadmapRepository roadmapRepository, WorkerEventService workerEvents,
                                @Value("${policy.analysis.timeout-seconds}") int timeoutSeconds) {
        this.roadmapRepository = roadmapRepository;
        this.workerEvents = workerEvents;
        this.timeoutSeconds = timeoutSeconds;
    }

    @Scheduled(fixedRate = 60000)
    public void scan() {
        Instant cutoff = Instant.now().minusSeconds(timeoutSeconds);
        for (Long id : roadmapRepository.findStuckAnalyzingIds(cutoff)) {
            try {
                workerEvents.recover(id, cutoff);
            } catch (RuntimeException error) {
                log.error("Roadmap {} recovery rolled back ({})", id, error.getClass().getSimpleName());
            }
        }
    }
}
