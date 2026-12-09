package ua.linkup.power;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import ua.linkup.core.Config;
import ua.linkup.core.Messages;
import ua.linkup.core.Telegram;
import ua.linkup.storage.PowerDao;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Runs before any other handling and answers updates the bot must not process:
 * <ul>
 *   <li>The server is on battery: everything is refused with "no power right now".</li>
 *   <li>The message is old (sent while the bot was unreachable, usually a power cut):
 *       the user is told what happened and asked to send it again. A backlog of old
 *       downloads is not processed: it would overload the server right after power returns.</li>
 * </ul>
 * In groups only commands get a reply, so a chat is not flooded; other messages are dropped.
 * Each chat gets at most one notice per {@link #NOTICE_INTERVAL_MS}.
 */
public class PowerGate {

    static final long NOTICE_INTERVAL_MS = 10 * 60 * 1000;
    /** An outage that ended longer ago than this before the message is not the reason it is late. */
    private static final long OUTAGE_RELEVANCE_MS = 60 * 60 * 1000;

    private final Telegram tg;
    private final PowerMonitor monitor;
    private final PowerDao dao;
    private final LongSupplier clock;
    private final Map<Long, Long> lastNotice = new ConcurrentHashMap<>();

    public PowerGate(Telegram tg, PowerMonitor monitor, PowerDao dao) {
        this(tg, monitor, dao, System::currentTimeMillis);
    }

    PowerGate(Telegram tg, PowerMonitor monitor, PowerDao dao, LongSupplier clock) {
        this.tg = tg;
        this.monitor = monitor;
        this.dao = dao;
        this.clock = clock;
    }

    /** True if the update was answered (or dropped) here and must not be handled further. */
    public boolean intercept(Update update) {
        long now = clock.getAsLong();
        if (update.hasCallbackQuery()) {
            if (!monitor.onBattery()) return false;
            CallbackQuery cb = update.getCallbackQuery();
            tg.answerCallback(cb.getId(), Messages.get(Messages.langOf(cb.getFrom()), "power_off_short"));
            return true;
        }
        if (!update.hasMessage()) return false;

        Message message = update.getMessage();
        String lang = Messages.langOf(message.getFrom());
        boolean stale = message.getDate() != null
                && now - message.getDate() * 1000L > Config.STALE_MESSAGE_SECONDS * 1000;

        String notice;
        boolean adminCommand = message.getFrom() != null && Config.isAdmin(message.getFrom().getId())
                && message.hasText() && message.getText().startsWith("/");
        if (monitor.onBattery() && !adminCommand) {
            Long since = monitor.outageStart();
            notice = Messages.format(lang, "power_off_now", PowerTexts.time(since != null ? since : now, now),
                    PowerTexts.battery(lang, monitor.batteryPercent()));
        } else if (stale) {
            notice = missedNotice(lang, message.getDate() * 1000L, now);
        } else {
            return false;
        }

        if (shouldReply(message) && noticeAllowed(message.getChatId(), now)) {
            if (message.getMessageThreadId() != null && Boolean.TRUE.equals(message.getIsTopicMessage())) {
                tg.sendToThread(message.getChatId(), message.getMessageThreadId(), notice);
            } else {
                tg.send(message.getChatId(), notice);
            }
        }
        return true;
    }

    private String missedNotice(String lang, long sentAt, long now) {
        PowerDao.Outage outage = dao.latestStartedBefore(sentAt);
        if (outage == null || outage.endOr(now) < sentAt - OUTAGE_RELEVANCE_MS) {
            return Messages.get(lang, "offline_missed");
        }
        if (!outage.isPowerCut()) return Messages.get(lang, "restart_missed");
        return Messages.format(lang, "power_missed",
                PowerTexts.time(outage.startedAt(), now), PowerTexts.time(outage.endOr(now), now));
    }

    /** Private chats always; groups only for commands, so chatter in a group is not answered. */
    private static boolean shouldReply(Message message) {
        if (message.getChat() == null || message.getChat().isUserChat()) return true;
        return message.hasText() && message.getText().startsWith("/");
    }

    private boolean noticeAllowed(long chatId, long now) {
        Long last = lastNotice.get(chatId);
        if (last != null && now - last < NOTICE_INTERVAL_MS) return false;
        lastNotice.put(chatId, now);
        return true;
    }

    /** Forgets old throttle entries; call from the hourly sweep. */
    public void purge() {
        long now = clock.getAsLong();
        lastNotice.values().removeIf(t -> now - t > NOTICE_INTERVAL_MS);
    }
}
