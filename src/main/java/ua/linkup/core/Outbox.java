package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import ua.linkup.storage.OutboxDao;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Messages that must arrive even if there is no internet right now (power alerts to admins).
 * They are stored in the database and sent in order once Telegram is reachable; a message
 * sent late says when it was written. Undeliverable ones (chat gone, bot blocked) are dropped,
 * and anything older than 3 days is no longer worth sending.
 */
public class Outbox {

    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    private static final long LATE_MS = 2 * 60_000;
    private static final long MAX_AGE_MS = 3L * 24 * 60 * 60_000;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM HH:mm");

    /** Sends one message; throws when it did not go out. */
    public interface Sender {
        void send(long chatId, String text) throws Exception;
    }

    private final OutboxDao dao;
    private final Sender sender;
    private final Executor background;
    private final LongSupplier clock;

    public Outbox(OutboxDao dao, Sender sender, Executor background) {
        this(dao, sender, background, System::currentTimeMillis);
    }

    Outbox(OutboxDao dao, Sender sender, Executor background, LongSupplier clock) {
        this.dao = dao;
        this.sender = sender;
        this.background = background;
        this.clock = clock;
    }

    /** Queues the message and tries to send it right away, in the background. */
    public void post(long chatId, String text) {
        dao.add(chatId, text, clock.getAsLong());
        background.execute(this::flush);
    }

    /** Retries every minute. */
    public void start(ScheduledExecutorService scheduler) {
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                dao.purgeBefore(clock.getAsLong() - MAX_AGE_MS);
                flush();
            } catch (Exception e) {
                log.warn("Outbox flush failed: {}", e.getMessage());
            }
        }, 1, 1, TimeUnit.MINUTES);
    }

    /** Sends what is queued, oldest first; stops at the first network failure. Returns how many went out. */
    public synchronized int flush() {
        int sent = 0;
        for (OutboxDao.Item item : dao.pending(50)) {
            try {
                sender.send(item.chatId(), withTime(item));
                dao.delete(item.id());
                sent++;
            } catch (TelegramApiRequestException e) {
                Integer code = e.getErrorCode();
                if (code != null && (code == 400 || code == 403)) {
                    log.warn("Dropping a queued message to {}: {}", item.chatId(), e.getApiResponse());
                    dao.delete(item.id());
                    continue;
                }
                dao.failedAttempt(item.id());
                break;
            } catch (Exception e) {
                dao.failedAttempt(item.id()); // no internet yet: keep it and the rest in order
                break;
            }
        }
        if (sent > 0) log.info("Outbox: sent {} queued message(s)", sent);
        return sent;
    }

    private String withTime(OutboxDao.Item item) {
        if (clock.getAsLong() - item.createdAt() < LATE_MS) return item.text();
        String when = WHEN.format(Instant.ofEpochMilli(item.createdAt()).atZone(zone()));
        return "🕓 " + when + " (не було інтернету)\n" + item.text();
    }

    private static ZoneId zone() {
        try {
            return ZoneId.of(Config.TIMEZONE);
        } catch (Exception e) {
            return ZoneId.systemDefault();
        }
    }
}
