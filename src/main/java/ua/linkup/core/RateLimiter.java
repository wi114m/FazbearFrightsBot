package ua.linkup.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** Sliding-window limit: at most `limit` requests per user per window. */
public class RateLimiter {

    /** Result of a request: allowed, or how long to wait and whether to tell the user (once per window). */
    public record Decision(boolean allowed, long waitSeconds, boolean tellUser) {}

    private final long limit;
    private final long windowMs;
    private final LongSupplier clock;
    private final Map<Long, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final Map<Long, Long> notified = new ConcurrentHashMap<>();

    public RateLimiter(long limit, long windowMs) {
        this(limit, windowMs, System::currentTimeMillis);
    }

    RateLimiter(long limit, long windowMs, LongSupplier clock) {
        this.limit = Math.max(1, limit);
        this.windowMs = windowMs;
        this.clock = clock;
    }

    public Decision check(long userId) {
        long now = clock.getAsLong();
        Deque<Long> times = hits.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() >= windowMs) times.pollFirst();
            if (times.size() < limit) {
                times.addLast(now);
                return new Decision(true, 0, false);
            }
            long wait = Math.max(1, (times.peekFirst() + windowMs - now + 999) / 1000);
            Long last = notified.get(userId);
            boolean tell = last == null || now - last >= windowMs;
            if (tell) notified.put(userId, now);
            return new Decision(false, wait, tell);
        }
    }

    /** Forgets users idle for a whole window; call from the hourly sweep. */
    public void purge() {
        long now = clock.getAsLong();
        hits.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().isEmpty() || now - e.getValue().peekLast() >= windowMs;
            }
        });
        notified.values().removeIf(t -> now - t >= windowMs);
    }
}
