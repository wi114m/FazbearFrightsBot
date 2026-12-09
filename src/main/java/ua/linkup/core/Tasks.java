package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Background work with limits sized for a 2-core / 4 GB server.
 * <ul>
 *   <li>heavy: yt-dlp, ffmpeg, rembg, Stable Diffusion. At most MAX_HEAVY_TASKS run at once,
 *       up to MAX_QUEUED_TASKS wait in line and are told their position. Each task has
 *       TASK_TIMEOUT_MINUTES; on timeout the processes it started are killed.</li>
 *   <li>light: short network calls such as music search, so they do not block the update thread.</li>
 * </ul>
 * Processes must be started through {@link #start(ProcessBuilder)} so a timeout can kill them.
 */
public class Tasks {

    private static final Logger log = LoggerFactory.getLogger(Tasks.class);

    /** Processes started by the heavy task running on the current thread. */
    private static final ThreadLocal<List<Process>> CURRENT_PROCESSES = new ThreadLocal<>();

    private final Telegram tg;
    private final ScheduledExecutorService scheduler;
    private final ThreadPoolExecutor heavy;
    private final ExecutorService light;
    private final AtomicInteger waiting = new AtomicInteger();
    /** Heavy tasks per chat, running or queued. */
    private final java.util.Map<Long, Integer> perChat = new java.util.concurrent.ConcurrentHashMap<>();
    private final long maxPerChat;

    public Tasks(Telegram tg, ScheduledExecutorService scheduler) {
        this(tg, scheduler, Config.MAX_TASKS_PER_CHAT);
    }

    Tasks(Telegram tg, ScheduledExecutorService scheduler, long maxPerChat) {
        this.tg = tg;
        this.scheduler = scheduler;
        this.maxPerChat = Math.max(1, maxPerChat);
        int workers = (int) Math.max(1, Config.MAX_HEAVY_TASKS);
        this.heavy = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>((int) Math.max(1, Config.MAX_QUEUED_TASKS)), named("heavy"));
        this.light = Executors.newFixedThreadPool(4, named("light"));
    }

    /**
     * Queues heavy work for a chat. Tells the user their place in line if they must wait,
     * or that the bot is busy if the queue is full.
     */
    public void heavy(String name, long chatId, String lang, Runnable work) {
        // Одна людина не займає всю чергу: не більше MAX_TASKS_PER_CHAT задач на чат (адмінів не обмежуємо)
        int mine = perChat.merge(chatId, 1, Integer::sum);
        if (mine > maxPerChat && !Config.isAdmin(chatId)) {
            release(chatId);
            tg.send(chatId, Messages.format(lang, "too_many_tasks", maxPerChat));
            return;
        }
        int ahead = heavy.getActiveCount() >= heavy.getMaximumPoolSize() ? waiting.get() + 1 : 0;
        Integer queueMsgId = ahead > 0 ? tg.sendForId(chatId, Messages.format(lang, "queue_position", ahead)) : null;
        waiting.incrementAndGet();
        try {
            heavy.execute(new Queued(chatId, lang, queueMsgId, () -> {
                waiting.decrementAndGet();
                tg.deleteQuietly(chatId, queueMsgId);
                try {
                    runWithTimeout(name, chatId, lang, work);
                } finally {
                    release(chatId);
                }
            }));
        } catch (RejectedExecutionException e) {
            release(chatId);
            waiting.decrementAndGet();
            tg.deleteQuietly(chatId, queueMsgId);
            tg.send(chatId, Messages.get(lang, "queue_full"));
        }
    }

    private void release(long chatId) {
        perChat.computeIfPresent(chatId, (k, n) -> n <= 1 ? null : n - 1);
    }

    /** A heavy task still waiting in line: who to tell if it is cancelled. */
    private record Queued(long chatId, String lang, Integer queueMsgId, Runnable body) implements Runnable {
        @Override public void run() { body.run(); }
    }

    /**
     * Drops every task still waiting in line (running ones finish) and tells each user
     * with the given message key. Returns how many were cancelled.
     */
    public int cancelQueued(String messageKey) {
        List<Runnable> dropped = new java.util.ArrayList<>();
        heavy.getQueue().drainTo(dropped);
        for (Runnable r : dropped) {
            waiting.decrementAndGet();
            if (r instanceof Queued q) {
                release(q.chatId());
                tg.deleteQuietly(q.chatId(), q.queueMsgId());
                tg.send(q.chatId(), Messages.get(q.lang(), messageKey));
            }
        }
        if (!dropped.isEmpty()) log.info("Cancelled {} queued task(s)", dropped.size());
        return dropped.size();
    }

    /** Runs short work (network lookups) off the update thread. */
    public void light(Runnable work) {
        light.execute(() -> {
            try {
                work.run();
            } catch (Exception e) {
                log.error("Unexpected error", e);
            }
        });
    }

    /** Starts a process that belongs to the current heavy task, so a timeout can kill it. */
    public static Process start(ProcessBuilder pb) throws java.io.IOException {
        Process process = pb.start();
        List<Process> owned = CURRENT_PROCESSES.get();
        if (owned != null) owned.add(process);
        return process;
    }

    public int activeHeavy() { return heavy.getActiveCount(); }

    public int queuedHeavy() { return heavy.getQueue().size(); }

    /** Stops taking work and waits up to the given time for running tasks; true if all finished. */
    public boolean shutdown(long timeout, TimeUnit unit) throws InterruptedException {
        heavy.shutdown();
        light.shutdown();
        boolean done = heavy.awaitTermination(timeout, unit);
        light.awaitTermination(1, TimeUnit.SECONDS);
        if (!done) {
            heavy.shutdownNow();
            light.shutdownNow();
        }
        return done;
    }

    private void runWithTimeout(String name, long chatId, String lang, Runnable work) {
        List<Process> owned = new CopyOnWriteArrayList<>();
        CURRENT_PROCESSES.set(owned);
        Thread worker = Thread.currentThread();
        java.util.concurrent.atomic.AtomicBoolean timedOut = new java.util.concurrent.atomic.AtomicBoolean();
        ScheduledFuture<?> watchdog = scheduler.schedule(() -> {
            timedOut.set(true);
            log.warn("Task " + name + " timed out after " + Config.TASK_TIMEOUT_MINUTES + " min, killing it");
            owned.forEach(p -> p.descendants().forEach(ProcessHandle::destroyForcibly));
            owned.forEach(Process::destroyForcibly);
            worker.interrupt();
        }, Config.TASK_TIMEOUT_MINUTES, TimeUnit.MINUTES);
        try {
            work.run();
        } catch (Exception e) {
            log.error("Unexpected error", e);
        } finally {
            watchdog.cancel(false);
            CURRENT_PROCESSES.remove();
            Thread.interrupted(); // clear a late interrupt so the pool thread is clean
            if (timedOut.get()) tg.send(chatId, Messages.get(lang, "task_timeout"));
        }
    }

    private static java.util.concurrent.ThreadFactory named(String prefix) {
        AtomicInteger n = new AtomicInteger();
        return r -> {
            Thread t = new Thread(r, prefix + "-" + n.incrementAndGet());
            t.setDaemon(false);
            return t;
        };
    }
}
