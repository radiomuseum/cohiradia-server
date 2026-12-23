package org.radiomuseum.cohiradia.server.auth.shared;

import io.vertx.core.http.HttpServerRequest;
import jakarta.enterprise.context.ApplicationScoped;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/** Fixed-window counters in memory, protecting the public forms that trigger e-mails. */
@ApplicationScoped
public class RateLimiter {

    private static final int MAX_PER_ADDRESS = 5;
    private static final int MAX_PER_CLIENT = 30;
    private static final long WINDOW_NANOS = Duration.ofHours(1).toNanos();

    private final Map<String, Integer> counts = new HashMap<>();
    private long windowStart = System.nanoTime();

    /** False when this client sent too many forms. */
    public boolean allowClient(HttpServerRequest request) {
        var address = request.remoteAddress();
        return tryAcquire("client|" + (address == null ? "" : address.hostAddress()), MAX_PER_CLIENT);
    }

    /** False when too many mails of this kind went to the address. */
    public boolean allowAddress(String kind, String email) {
        return tryAcquire(kind + "|" + email, MAX_PER_ADDRESS);
    }

    /** Counts one attempt for the key; false once the hourly limit is exceeded. */
    private synchronized boolean tryAcquire(String key, int limitPerHour) {
        if (System.nanoTime() - windowStart > WINDOW_NANOS) {
            counts.clear();
            windowStart = System.nanoTime();
        }
        return counts.merge(key, 1, Integer::sum) <= limitPerHour;
    }
}
