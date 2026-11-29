package com.geely.drivemem.sensors;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class DailyStatsCacheTest {

    @Test
    public void lruEvictionAndSingleDayRemovalWorkCorrectly() {
        DailyStatsCache<String> cache = new DailyStatsCache<>(3);
        cache.put("2026-11-01", "a");
        cache.put("2026-11-02", "b");
        cache.put("2026-11-03", "c");
        assertEquals(3, cache.size());

        // Touch 2026-11-01 so 2026-11-02 becomes the least recently used
        assertEquals("a", cache.get("2026-11-01"));
        cache.put("2026-11-04", "d");

        assertEquals(3, cache.size());
        assertNull(cache.get("2026-11-02"));
        assertEquals("a", cache.get("2026-11-01"));
        assertEquals("c", cache.get("2026-11-03"));
        assertEquals("d", cache.get("2026-11-04"));

        cache.evict("2026-11-03");
        assertNull(cache.get("2026-11-03"));
        assertEquals(2, cache.size());

        cache.clear();
        assertEquals(0, cache.size());
        assertNull(cache.get(null));
    }
}
