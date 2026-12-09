package ua.linkup.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Runs with MAX_HEAVY_TASKS=2 and MAX_QUEUED_TASKS=2 (set for tests in pom.xml). */
class TasksTest {

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
    private final FakeTelegram tg = new FakeTelegram();
    private final Tasks tasks = new Tasks(tg, scheduler, 100);

    @AfterEach
    void stop() throws InterruptedException {
        tasks.shutdown(5, TimeUnit.SECONDS);
        scheduler.shutdownNow();
    }

    @Test
    void runsAtMostTwoAtOnceAndReportsQueuePosition() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        CountDownLatch allDone = new CountDownLatch(4);

        Runnable work = () -> {
            int now = running.incrementAndGet();
            maxRunning.accumulateAndGet(now, Math::max);
            started.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            running.decrementAndGet();
            allDone.countDown();
        };

        tasks.heavy("a", 1, "en", work);
        tasks.heavy("b", 1, "en", work);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        tasks.heavy("c", 1, "en", work); // waits: #1
        tasks.heavy("d", 1, "en", work); // waits: #2

        assertEquals(2, tasks.activeHeavy());
        assertEquals(2, tasks.queuedHeavy());
        assertTrue(tg.sent.contains(Messages.format("en", "queue_position", 1)), tg.sent.toString());
        assertTrue(tg.sent.contains(Messages.format("en", "queue_position", 2)), tg.sent.toString());

        release.countDown();
        assertTrue(allDone.await(5, TimeUnit.SECONDS));
        assertEquals(2, maxRunning.get());
    }

    @Test
    void tellsUserWhenQueueIsFull() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        Runnable block = () -> {
            started.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        };
        tasks.heavy("a", 1, "en", block);
        tasks.heavy("b", 1, "en", block);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        tasks.heavy("c", 1, "en", block);
        tasks.heavy("d", 1, "en", block);
        tasks.heavy("e", 1, "en", block); // queue (2) is full

        assertTrue(tg.sent.contains(Messages.get("en", "queue_full")), tg.sent.toString());
        release.countDown();
    }

    @Test
    void failingTaskDoesNotKillTheWorker() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        tasks.heavy("boom", 1, "en", () -> { throw new IllegalStateException("boom"); });
        tasks.heavy("ok", 1, "en", done::countDown);
        assertTrue(done.await(5, TimeUnit.SECONDS));
    }

    @Test
    void shutdownWaitsForRunningTaskAndRefusesNewOnes() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicInteger finished = new AtomicInteger();
        tasks.heavy("slow", 1, "en", () -> {
            started.countDown();
            try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            finished.incrementAndGet();
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));
        assertTrue(tasks.shutdown(5, TimeUnit.SECONDS));
        assertEquals(1, finished.get());

        tasks.heavy("late", 1, "en", finished::incrementAndGet);
        assertTrue(tg.sent.contains(Messages.get("en", "queue_full")), tg.sent.toString());
        assertEquals(1, finished.get());
    }

    @Test
    void cancelQueuedTellsWaitingUsersAndLetsRunningFinish() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch started = new CountDownLatch(2);
        AtomicInteger ran = new AtomicInteger();
        Runnable block = () -> {
            started.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            ran.incrementAndGet();
        };
        tasks.heavy("a", 1, "uk", block);
        tasks.heavy("b", 1, "uk", block);
        assertTrue(started.await(5, TimeUnit.SECONDS));
        tasks.heavy("c", 1, "uk", ran::incrementAndGet);

        assertEquals(1, tasks.cancelQueued("power_cancelled"));
        assertTrue(tg.sent.contains(Messages.get("uk", "power_cancelled")), tg.sent.toString());

        release.countDown();
        assertTrue(tasks.shutdown(5, TimeUnit.SECONDS));
        assertEquals(2, ran.get(), "running tasks finish, the cancelled one never runs");
    }

    @Test
    void oneChatCannotFillTheQueue() throws Exception {
        Tasks limited = new Tasks(tg, scheduler, 2);
        CountDownLatch release = new CountDownLatch(1);
        Runnable block = () -> { try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) {} };
        limited.heavy("a", 5, "en", block);
        limited.heavy("b", 5, "en", block);
        limited.heavy("c", 5, "en", block); // third from the same chat
        assertTrue(tg.sent.contains(Messages.format("en", "too_many_tasks", 2L)), tg.sent.toString());

        CountDownLatch other = new CountDownLatch(1);
        limited.heavy("d", 6, "en", other::countDown); // another chat still gets in line
        release.countDown();
        assertTrue(other.await(5, TimeUnit.SECONDS));
        assertTrue(limited.shutdown(5, TimeUnit.SECONDS));
    }
}
