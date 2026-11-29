package com.geely.drivemem.sensors;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-JVM bounded LRU cache keyed by ISO calendar date (`YYYY-MM-DD`).
 * Prevents unbounded static growth while retaining fast day/week/month switching.
 */
public final class DailyStatsCache<V> {
    public static final int DEFAULT_MAX_DAYS = 120;

    private final int maxEntries;
    private final Map<String, V> map;

    public DailyStatsCache(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
        this.map = new LinkedHashMap<String, V>(32, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, V> eldest) {
                return size() > DailyStatsCache.this.maxEntries;
            }
        };
    }

    public synchronized V get(String date) {
        return date == null ? null : map.get(date);
    }

    public synchronized void put(String date, V value) {
        if (date != null && value != null) {
            map.put(date, value);
        }
    }

    public synchronized void evict(String date) {
        if (date != null) {
            map.remove(date);
        }
    }

    public synchronized void clear() {
        map.clear();
    }

    public synchronized int size() {
        return map.size();
    }
}
