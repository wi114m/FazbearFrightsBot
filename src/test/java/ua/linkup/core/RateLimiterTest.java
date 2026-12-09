package ua.linkup.core;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class RateLimiterTest {

    @Test
    void allowsLimitPerWindowAndTellsOnce() {
        AtomicLong now = new AtomicLong(0);
        RateLimiter limiter = new RateLimiter(3, 60_000, now::get);
        for (int i = 0; i < 3; i++) assertTrue(limiter.check(7).allowed());

        now.set(10_000);
        RateLimiter.Decision blocked = limiter.check(7);
        assertFalse(blocked.allowed());
        assertTrue(blocked.tellUser());
        assertEquals(50, blocked.waitSeconds());
        assertFalse(limiter.check(7).tellUser(), "the user is told only once per window");

        assertTrue(limiter.check(8).allowed(), "other users are not affected");

        now.set(60_000);
        assertTrue(limiter.check(7).allowed(), "the window slides");
    }
}
