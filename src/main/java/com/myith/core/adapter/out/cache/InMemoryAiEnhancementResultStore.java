package com.myith.core.adapter.out.cache;

import com.myith.core.application.port.AiEnhancementResultStore;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class InMemoryAiEnhancementResultStore implements AiEnhancementResultStore {

    private final ConcurrentHashMap<String, TimedEntry> store = new ConcurrentHashMap<>();

    @Override
    public void save(String requestId, String resultJson, int ttlMinutes) {
        Instant expiresAt = Instant.now().plusSeconds((long) ttlMinutes * 60);
        store.put(requestId, new TimedEntry(resultJson, expiresAt));
    }

    @Override
    public Optional<String> find(String requestId) {
        TimedEntry entry = store.get(requestId);
        if (entry == null) {
            return Optional.empty();
        }
        if (!Instant.now().isBefore(entry.expiresAt())) {
            store.remove(requestId, entry);
            return Optional.empty();
        }
        return Optional.of(entry.json());
    }

    // 사용자가 조회하지 않은 결과도 만료 이후 메모리에서 제거한다.
    @Scheduled(fixedDelay = 60_000)
    int purgeExpired() {
        Instant now = Instant.now();
        int removed = 0;
        for (var item : store.entrySet()) {
            var value = item.getValue();
            if (!now.isBefore(value.expiresAt()) && store.remove(item.getKey(), value)) removed++;
        }
        return removed;
    }

    private record TimedEntry(String json, Instant expiresAt) {}
}
