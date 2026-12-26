package com.myith.core.adapter.out.cache;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryAiEnhancementResultStoreTest {
    @Test
    void unusedResultsArePurgedWhileFreshResultsRemainReadable() {
        var store = new InMemoryAiEnhancementResultStore();
        store.save("expired", "old", 0);
        store.save("current", "fresh", 10);
        assertEquals(1, store.purgeExpired());
        assertEquals(0, store.purgeExpired());
        assertTrue(store.find("expired").isEmpty());
        assertEquals("fresh", store.find("current").orElseThrow());
    }
}
