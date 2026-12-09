package ua.linkup.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import ua.linkup.core.Telegram;
import ua.linkup.storage.UserDao;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * /broadcast <text>: shows a preview with the number of recipients and sends only after
 * the admin presses "Send". About 20 messages a second (Telegram allows ~30); users who
 * blocked the bot are marked and skipped next time.
 */
public class Broadcast {

    private static final Logger log = LoggerFactory.getLogger(Broadcast.class);
    static final String YES = "BCAST_YES";
    static final String NO = "BCAST_NO";
    private static final long PAUSE_MS = 50;

    private final Telegram tg;
    private final UserDao users;
    /** adminId -> text waiting for confirmation. */
    private final Map<Long, String> pending = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean();
    private final Executor background;

    public Broadcast(Telegram tg, UserDao users, Executor background) {
        this.tg = tg;
        this.users = users;
        this.background = background;
    }

    /** "/broadcast text": preview and confirmation buttons. */
    public void prepare(long adminId, long chatId, String text) {
        if (text.isBlank()) {
            tg.send(chatId, "Використання: /broadcast текст повідомлення\n(можна з кількох рядків)");
            return;
        }
        int count = users.broadcastRecipients().size();
        pending.put(adminId, text);
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(List.of(
                        InlineKeyboardButton.builder().text("✅ Надіслати " + count).callbackData(YES).build(),
                        InlineKeyboardButton.builder().text("❌ Скасувати").callbackData(NO).build()))
                .build();
        tg.sendWithMarkup(chatId, "📣 Розсилка для " + count + " користувачів. Ось як виглядатиме повідомлення:\n\n" + text, markup);
    }

    /** True if the callback is a broadcast button; then it is handled here. */
    public boolean handleCallback(CallbackQuery callback) {
        String data = callback.getData();
        if (!YES.equals(data) && !NO.equals(data)) return false;
        long adminId = callback.getFrom().getId();
        long chatId = callback.getMessage().getChatId();
        Integer messageId = callback.getMessage().getMessageId();
        String text = pending.remove(adminId);
        if (text == null) {
            tg.answerCallback(callback.getId(), "Розсилка вже неактуальна");
            return true;
        }
        if (NO.equals(data)) {
            tg.answerCallback(callback.getId(), "Скасовано");
            tg.editQuietly(chatId, messageId, "❌ Розсилку скасовано.");
            return true;
        }
        if (!running.compareAndSet(false, true)) {
            pending.put(adminId, text);
            tg.answerCallback(callback.getId(), "Інша розсилка ще триває");
            return true;
        }
        tg.answerCallback(callback.getId(), "Розсилаю");
        tg.editQuietly(chatId, messageId, "⏳ Розсилаю...");
        background.execute(() -> {
            try {
                send(text, chatId, messageId);
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    void send(String text, long adminChatId, Integer statusId) {
        List<Long> recipients = users.broadcastRecipients();
        int ok = 0, blocked = 0, failed = 0;
        for (long id : recipients) {
            boolean done = false;
            for (int attempt = 0; attempt < 2 && !done; attempt++) {
                try {
                    tg.bot().execute(SendMessage.builder().chatId(String.valueOf(id)).text(text).build());
                    ok++;
                    done = true;
                } catch (TelegramApiRequestException e) {
                    Integer code = e.getErrorCode();
                    if (code != null && code == 429 && e.getParameters() != null && e.getParameters().getRetryAfter() != null) {
                        sleep(e.getParameters().getRetryAfter() * 1000L); // flood limit: wait and retry once
                        continue;
                    }
                    if (code != null && (code == 403 || code == 400)) {
                        users.markBlocked(id); // blocked the bot or never opened a private chat
                        blocked++;
                    } else {
                        failed++;
                    }
                    done = true;
                } catch (Exception e) {
                    failed++;
                    done = true;
                }
            }
            if (!done) failed++;
            sleep(PAUSE_MS);
        }
        String report = "✅ Розсилку завершено.\nДоставлено: " + ok + "\nНе можуть отримати (заблокували бота): " + blocked
                + (failed > 0 ? "\nПомилки: " + failed : "");
        log.info("Broadcast finished: {} ok, {} blocked, {} failed", ok, blocked, failed);
        tg.editQuietly(adminChatId, statusId, report);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
