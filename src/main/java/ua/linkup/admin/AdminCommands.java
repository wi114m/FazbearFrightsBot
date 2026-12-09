package ua.linkup.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import ua.linkup.core.Config;
import ua.linkup.core.Telegram;
import ua.linkup.games.mafia.MafiaGame;

import java.util.Collections;

/** Commands only for ADMIN_IDS. /stop_mafia lives in MafiaGame because it needs the game state. */
public class AdminCommands {

    private static final Logger log = LoggerFactory.getLogger(AdminCommands.class);

    /** Deep-link payload of the archive post; checked in /start. */
    public static final String ARCHIVE_PAYLOAD = "my_secret_archive";

    private final Telegram tg;
    private final MafiaGame mafia;

    public AdminCommands(Telegram tg, MafiaGame mafia) {
        this.tg = tg;
        this.mafia = mafia;
    }

    /** Returns true if text was an admin command from an admin and has been handled. */
    public boolean handle(String text, long chatId, Integer threadId, Boolean isTopicMessage, long userId) {
        if (!Config.isAdmin(userId)) return false;
        switch (text) {
            case "/post_promo" -> {
                sendPromoPostToChannel();
                tg.send(chatId, "Пост успішно відправлено в канал!");
                return true;
            }
            case "/join_thread" -> {
                mafia.bindThread(chatId, threadId, isTopicMessage);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    private void sendPromoPostToChannel() {
        // Deep link: start=my_secret_archive перевіряється в /start
        String deepLink = "https://t.me/" + Config.BOT_USERNAME + "?start=" + ARCHIVE_PAYLOAD;
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("📥 Завантажити архів").url(deepLink).build()))
                .build();
        try {
            tg.bot().execute(SendMessage.builder()
                    .chatId(Config.CHANNEL_ID)
                    .text("Download 👇")
                    .parseMode("Markdown")
                    .replyMarkup(markup)
                    .build());
        } catch (TelegramApiException e) {
            log.error("Unexpected error", e);
        }
    }
}
