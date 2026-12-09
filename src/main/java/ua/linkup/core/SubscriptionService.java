package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Mandatory channel subscription (REQUIRE_SUBSCRIPTION / CHANNEL_ID). */
public class SubscriptionService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionService.class);

    public static final String CHECK_CALLBACK = "CHECK_SUBSCRIPTION";

    private final Telegram tg;
    /** userId -> time (ms) until which the user counts as subscribed. */
    private final Map<Long, Long> cache = new ConcurrentHashMap<>();

    public SubscriptionService(Telegram tg) {
        this.tg = tg;
    }

    public boolean isSubscribed(long userId) {
        if (!Config.subscriptionCheckEnabled()) return true;
        // Only "subscribed" is cached: after subscribing the check button works at once,
        // and Telegram is not asked on every message
        Long validUntil = cache.get(userId);
        if (validUntil != null) {
            if (validUntil > System.currentTimeMillis()) return true;
            cache.remove(userId);
        }
        try {
            GetChatMember getChatMember = new GetChatMember();
            getChatMember.setChatId(Config.CHANNEL_ID);
            getChatMember.setUserId(userId);

            ChatMember chatMember = tg.bot().execute(getChatMember);
            String status = chatMember.getStatus();

            // Підписаний, якщо він: власник, адмін або учасник
            boolean subscribed = status.equals("creator") || status.equals("administrator") || status.equals("member");
            if (subscribed) {
                cache.put(userId, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(Config.SUBSCRIPTION_CACHE_MINUTES));
            }
            return subscribed;
        } catch (TelegramApiException e) {
            log.warn("Помилка перевірки підписки (перевір, чи бот адмін каналу): " + e.getMessage());
            return false;
        }
    }

    /** Drops expired cache entries so the map does not grow. */
    public void purgeExpired() {
        long now = System.currentTimeMillis();
        cache.values().removeIf(validUntil -> validUntil <= now);
    }

    /**
     * Asks the user to subscribe: in a private chat if possible, otherwise a short note
     * in the group/thread where they wrote. callbackId is set when a button was pressed.
     */
    public void sendRequest(User user, long fallbackChatId, Integer fallbackThreadId, String callbackId) {
        String lang = Messages.langOf(user);
        long userId = user.getId();
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text(Messages.get(lang, "btn_sub")).url(Config.CHANNEL_URL).build()))
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text(Messages.get(lang, "btn_check")).callbackData(CHECK_CALLBACK).build()))
                .build();

        try {
            // 1. Намагаємося відправити в ЛС (chatId = userId)
            tg.bot().execute(SendMessage.builder()
                    .chatId(String.valueOf(userId))
                    .text(Messages.get(lang, "sub_req"))
                    .replyMarkup(markup)
                    .build());
            if (callbackId != null) tg.answerCallback(callbackId, "⚠️ Перевірте особисті повідомлення від бота!");
        } catch (TelegramApiException e) {
            // 2. Бот не може написати в ЛС (юзер його не запускав): коротке повідомлення в чат/гілку
            SendMessage fallbackMsg = SendMessage.builder()
                    .chatId(String.valueOf(fallbackChatId))
                    .text("⚠️ [" + user.getFirstName() + "](tg://user?id=" + userId + "), я не можу написати вам в ЛС! Запустіть мене (@"
                            + Config.BOT_USERNAME + "), щоб отримати доступ.")
                    .parseMode("Markdown")
                    .build();
            if (fallbackThreadId != null) fallbackMsg.setMessageThreadId(fallbackThreadId);
            try { tg.bot().execute(fallbackMsg); } catch (Exception ignored) {}

            if (callbackId != null) tg.answerCallback(callbackId, "❌ Спочатку запустіть бота в ЛС!");
        }
    }
}
