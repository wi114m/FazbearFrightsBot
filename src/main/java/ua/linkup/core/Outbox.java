package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import ua.linkup.storage.OutboxDao;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Messages that must arrive even if there is no internet right now (power alerts to admins).
 * They are stored in the database and sent in order once Telegram is reachable. Without power
 * there is usually no Wi-Fi either, so a whole outage piles up: then it arrives as one message,
 * "while there was no internet", one line per event with its time, not as a burst of messages.
 * Undeliverable ones (chat gone, bot blocked) are dropped; anything older than 3 days is dropped too.
 */
public class Outbox {

    private static final Logger log = LoggerFactory.getLogger(Outbox.class);
    private static final long LATE_MS = 2 * 60_000;
    private static final long MAX_AGE_MS = 3L * 24 * 60 * 60_000;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd.MM HH:mm");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    /** Telegram allows 4096 characters; a longer pile is sent in several digests. */
    private static final int MAX_DIGEST = 3800;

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
        post(chatId, text, null);
    }

    /**
     * Like {@link #post(long, String)}; a still-queued message with the same topic is replaced,
     * so e.g. only the latest battery level waits for the internet, not every level on the way down.
     */
    public void post(long chatId, String text, String topic) {
        dao.add(chatId, text, clock.getAsLong(), topic);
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

    /**
     * Sends what is queued, oldest first, one message per chat (or per digest of late ones);
     * stops at the first network failure. Returns how many queued items went out.
     */
    public synchronized int flush() {
        int sent = 0;
        Map<Long, List<OutboxDao.Item>> byChat = new LinkedHashMap<>();
        for (OutboxDao.Item item : dao.pending(200)) byChat.computeIfAbsent(item.chatId(), k -> new ArrayList<>()).add(item);
        for (Map.Entry<Long, List<OutboxDao.Item>> chat : byChat.entrySet()) {
            for (List<OutboxDao.Item> part : parts(chat.getValue())) {
                try {
                    sender.send(chat.getKey(), text(part));
                    part.forEach(i -> dao.delete(i.id()));
                    sent += part.size();
                } catch (TelegramApiRequestException e) {
                    Integer code = e.getErrorCode();
                    if (code != null && (code == 400 || code == 403)) {
                        log.warn("Dropping {} queued message(s) to {}: {}", part.size(), chat.getKey(), e.getApiResponse());
                        part.forEach(i -> dao.delete(i.id()));
                        continue;
                    }
                    dao.failedAttempt(part.get(0).id());
                    return logged(sent);
                } catch (Exception e) {
                    dao.failedAttempt(part.get(0).id()); // no internet yet: keep it and the rest in order
                    return logged(sent);
                }
            }
        }
        return logged(sent);
    }

    private static int logged(int sent) {
        if (sent > 0) log.info("Outbox: sent {} queued message(s)", sent);
        return sent;
    }

    /** Fresh messages go one by one; late ones are grouped into digests that fit one Telegram message. */
    private List<List<OutboxDao.Item>> parts(List<OutboxDao.Item> items) {
        List<List<OutboxDao.Item>> parts = new ArrayList<>();
        List<OutboxDao.Item> digest = new ArrayList<>();
        int length = 0;
        for (OutboxDao.Item item : items) {
            if (!late(item)) {
                if (!digest.isEmpty()) { parts.add(digest); digest = new ArrayList<>(); length = 0; }
                parts.add(List.of(item));
                continue;
            }
            int add = item.text().length() + 16;
            if (!digest.isEmpty() && length + add > MAX_DIGEST) { parts.add(digest); digest = new ArrayList<>(); length = 0; }
            digest.add(item);
            length += add;
        }
        if (!digest.isEmpty()) parts.add(digest);
        return parts;
    }

    private boolean late(OutboxDao.Item item) {
        return clock.getAsLong() - item.createdAt() >= LATE_MS;
    }

    String text(List<OutboxDao.Item> part) {
        OutboxDao.Item first = part.get(0);
        if (!late(first)) return first.text();
        if (part.size() == 1) {
            return "🕓 " + WHEN.format(Instant.ofEpochMilli(first.createdAt()).atZone(zone())) + " (не було інтернету)\n" + first.text();
        }
        // Times without the date when everything happened today
        java.time.LocalDate today = Instant.ofEpochMilli(clock.getAsLong()).atZone(zone()).toLocalDate();
        boolean sameDay = part.stream().allMatch(i -> Instant.ofEpochMilli(i.createdAt()).atZone(zone()).toLocalDate().equals(today));
        StringBuilder sb = new StringBuilder("🕓 Поки не було інтернету:\n");
        for (OutboxDao.Item item : part) {
            sb.append('\n').append((sameDay ? TIME : WHEN).format(Instant.ofEpochMilli(item.createdAt()).atZone(zone())))
                    .append(" — ").append(item.text());
        }
        return sb.toString();
    }

    private static ZoneId zone() {
        try {
            return ZoneId.of(Config.TIMEZONE);
        } catch (Exception e) {
            return ZoneId.systemDefault();
        }
    }
}
