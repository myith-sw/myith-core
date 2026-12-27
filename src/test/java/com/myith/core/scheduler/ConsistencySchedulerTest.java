package com.myith.core.scheduler;

import com.myith.core.application.port.RoadmapRepository;
import com.myith.core.application.roadmap.WorkerEventService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ConsistencySchedulerTest {
    @Test
    @DisplayName("첫 건이 실패해도 동일한 기준 시각으로 다음 후보를 처리한다")
    void oneFailureDoesNotBlockOtherRoadmaps() {
        RoadmapRepository roadmaps = mock(RoadmapRepository.class);
        WorkerEventService service = mock(WorkerEventService.class);
        when(roadmaps.findStuckAnalyzingIds(any())).thenReturn(List.of(42L, 43L));
        doThrow(new IllegalStateException()).when(service).recover(eq(42L), any());

        new ConsistencyScheduler(roadmaps, service, 60).scan();

        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(roadmaps).findStuckAnalyzingIds(cutoff.capture());
        verify(service).recover(42L, cutoff.getValue());
        verify(service).recover(43L, cutoff.getValue());
    }
}
