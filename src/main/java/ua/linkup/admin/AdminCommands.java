package ua.linkup.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import ua.linkup.core.Config;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;
import ua.linkup.games.mafia.MafiaGame;
import ua.linkup.storage.UserDao;

import java.util.Collections;
import java.util.Locale;

/**
 * Commands only for ADMIN_IDS: /stats, /status, /broadcast, /ban, /unban, /update_ytdlp,
 * /post_promo, /join_thread. /stop_mafia lives in MafiaGame because it needs the game state.
 */
public class AdminCommands {

    private static final Logger log = LoggerFactory.getLogger(AdminCommands.class);

    /** Deep-link payload of the archive post; checked in /start. */
    public static final String ARCHIVE_PAYLOAD = "my_secret_archive";

    private final Telegram tg;
    private final MafiaGame mafia;
    private final UserDao users;
    private final StatsReport stats;
    private final ServerStatus status;
    private final Broadcast broadcast;
    private final YtDlpUpdater ytDlp;
    private final Tasks tasks;

    public AdminCommands(Telegram tg, MafiaGame mafia, UserDao users, StatsReport stats, ServerStatus status,
                         Broadcast broadcast, YtDlpUpdater ytDlp, Tasks tasks) {
        this.tg = tg;
        this.mafia = mafia;
        this.users = users;
        this.stats = stats;
        this.status = status;
        this.broadcast = broadcast;
        this.ytDlp = ytDlp;
        this.tasks = tasks;
    }

    /** "/ban@my_bot 123" -> "/ban". */
    static String command(String text) {
        String first = text.split("\\s+", 2)[0];
        int at = first.indexOf('@');
        return (at > 0 ? first.substring(0, at) : first).toLowerCase(Locale.ROOT);
    }

    /** Text after the command, keeping line breaks ("/broadcast line1\nline2"). */
    static String argument(String text) {
        int space = -1;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) { space = i; break; }
        }
        return space < 0 ? "" : text.substring(space + 1).strip();
    }

    /** Returns true if the message was an admin command from an admin and has been handled. */
    public boolean handle(Message message, String text) {
        long userId = message.getFrom().getId();
        if (!Config.isAdmin(userId) || !text.startsWith("/")) return false;
        long chatId = message.getChatId();
        switch (command(text)) {
            case "/post_promo" -> {
                sendPromoPostToChannel();
                tg.send(chatId, "Пост успішно відправлено в канал!");
            }
            case "/join_thread" -> mafia.bindThread(chatId, message.getMessageThreadId(), message.getIsTopicMessage());
            case "/stats" -> tg.send(chatId, stats.render());
            case "/status" -> tasks.light(() -> tg.send(chatId, status.render())); // reads CPU load for ~1 s
            case "/broadcast" -> broadcast.prepare(userId, chatId, argument(text));
            case "/ban" -> setBan(message, text, true);
            case "/unban" -> setBan(message, text, false);
            case "/update_ytdlp" -> {
                tg.send(chatId, "⏳ Оновлюю yt-dlp...");
                tasks.light(() -> tg.send(chatId, "🎬 yt-dlp: " + ytDlp.update() + "\nВерсія: " + ytDlp.version()));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    public boolean handleCallback(CallbackQuery callback) {
        if (!Config.isAdmin(callback.getFrom().getId())) return false;
        return broadcast.handleCallback(callback);
    }

    /** /ban 123, /ban @name, or /ban as a reply to the user's message. */
    private void setBan(Message message, String text, boolean ban) {
        long chatId = message.getChatId();
        Long target = resolveTarget(message, argument(text));
        if (target == null) {
            tg.send(chatId, "Використання: /" + (ban ? "ban" : "unban") + " <id або @username>, або відповіддю на повідомлення користувача.");
            return;
        }
        if (ban && Config.isAdmin(target)) {
            tg.send(chatId, "Адміна забанити не можна.");
            return;
        }
        if (!users.setBanned(target, ban)) {
            tg.send(chatId, "Користувач " + target + " ще не писав боту.");
            return;
        }
        tg.send(chatId, (ban ? "🚫 Заблоковано: " : "✅ Розблоковано: ") + users.describe(target));
        log.info("Admin {} {} user {}", message.getFrom().getId(), ban ? "banned" : "unbanned", target);
    }

    private Long resolveTarget(Message message, String arg) {
        if (arg.isEmpty()) {
            Message reply = message.getReplyToMessage();
            return reply != null && reply.getFrom() != null && !Boolean.TRUE.equals(reply.getFrom().getIsBot())
                    ? reply.getFrom().getId() : null;
        }
        String token = arg.split("\\s+")[0];
        if (token.startsWith("@")) return users.findIdByUsername(token);
        try {
            return Long.parseLong(token);
        } catch (NumberFormatException e) {
            return users.findIdByUsername(token);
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
