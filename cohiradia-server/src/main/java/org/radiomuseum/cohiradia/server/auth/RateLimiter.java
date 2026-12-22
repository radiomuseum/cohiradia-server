package org.radiomuseum.cohiradia.server.auth;

import jakarta.enterprise.context.ApplicationScoped;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Fixed-window counters in memory, protecting the public forms that trigger e-mails. */
@ApplicationScoped
public class RateLimiter {

    private static final long WINDOW_NANOS = Duration.ofHours(1).toNanos();

    private final Map<String, Integer> counts = new HashMap<>();
    private long windowStart = System.nanoTime();

    /** Counts one attempt for the key; false once the hourly limit is exceeded. */
    public synchronized boolean tryAcquire(String key, int limitPerHour) {
        if (System.nanoTime() - windowStart > WINDOW_NANOS) {
            counts.clear();
            windowStart = System.nanoTime();
        }
        return counts.merge(key, 1, Integer::sum) <= limitPerHour;
    }
}
