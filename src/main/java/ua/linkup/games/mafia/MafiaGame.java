package ua.linkup.games.mafia;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.send.SendChatAction;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import ua.linkup.core.Config;
import ua.linkup.core.SubscriptionService;
import ua.linkup.core.Telegram;

import java.security.SecureRandom;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Mafia in supergroup topics. Several games can run at once: each is keyed by chatId_threadId.
 * Implemented so far: registration with a timer, early start, roles sent by DM.
 * The day/night/voting logic is not written yet.
 */
public class MafiaGame {

    private static final Logger log = LoggerFactory.getLogger(MafiaGame.class);

    private static final int REGISTRATION_SECONDS = 60;

    private final Telegram tg;
    private final SubscriptionService subscription;
    private final ScheduledExecutorService scheduler;

    /** chatId (group) -> messageThreadId of the topic bound to games by an admin. */
    private final Map<Long, Integer> gameThreads = new ConcurrentHashMap<>();
    private final Map<String, MafiaSession> games = new ConcurrentHashMap<>();
    /** userId -> gameKey of the game the player is in. */
    private final Map<Long, String> playerGames = new ConcurrentHashMap<>();

    public MafiaGame(Telegram tg, SubscriptionService subscription, ScheduledExecutorService scheduler) {
        this.tg = tg;
        this.subscription = subscription;
        this.scheduler = scheduler;
    }

    private static String gameKey(long chatId, int threadId) {
        return chatId + "_" + threadId;
    }

    /** Admin /join_thread: binds the current topic to games. */
    public void bindThread(long chatId, Integer threadId, Boolean isTopicMessage) {
        if (threadId != null && Boolean.TRUE.equals(isTopicMessage)) {
            gameThreads.put(chatId, threadId);
            tg.sendToThread(chatId, threadId, "✅ Бот успішно прив'язаний до цієї гілки! Ігровий режим активовано.");
        } else {
            tg.send(chatId, "⚠️ Цю команду потрібно викликати безпосередньо всередині створеної гілки (топіку) в супергрупі.");
        }
    }

    /**
     * Handles /mafia and, while a game runs in the topic, swallows every message there
     * (so it is not treated as a link or song search). Returns true if the message was consumed.
     */
    public boolean handleMessage(String text, long chatId, Integer threadId, Boolean isTopicMessage, long userId) {
        if (text.equals("/mafia")) {
            createGame(chatId, threadId, isTopicMessage);
            return true;
        }

        // Щит для ігрової гілки під час гри
        if (threadId != null) {
            String key = gameKey(chatId, threadId);
            MafiaSession session = games.get(key);
            if (session != null && session.getPhase() != GamePhase.FINISHED) {
                if (text.equals("/stop_mafia") && Config.isAdmin(userId)) {
                    session.stopTimer();
                    games.remove(key);
                    tg.sendToThread(chatId, threadId, "🛑 Гра примусово зупинена. Тепер тут знову можна качати музику.");
                    return true;
                }
                // ТУТ БУДЕ ЛОГІКА ДЕННОГО СПІЛКУВАННЯ ТА ГОЛОСУВАННЯ
                return true;
            }
        }
        return false;
    }

    /** True if the callback is a mafia button (MAFIA_*); then it is handled here. */
    public boolean handleCallback(CallbackQuery callback) {
        String data = callback.getData();
        if (data == null || !data.startsWith("MAFIA_")) return false;
        long chatId = callback.getMessage().getChatId();
        if (data.startsWith("MAFIA_JOIN_")) {
            join(callback, chatId, Integer.parseInt(data.substring("MAFIA_JOIN_".length())));
        } else if (data.startsWith("MAFIA_START_")) {
            startEarly(callback, chatId, Integer.parseInt(data.substring("MAFIA_START_".length())));
        }
        return true;
    }

    private void createGame(long chatId, Integer threadId, Boolean isTopicMessage) {
        if (threadId == null || !Boolean.TRUE.equals(isTopicMessage)) {
            tg.send(chatId, "❌ Гру можна запустити тільки в ігровій гілці!");
            return;
        }
        // Чи прив'язана ця гілка до ігор (/join_thread)
        if (!threadId.equals(gameThreads.get(chatId))) {
            tg.send(chatId, "⚠️ Ця гілка не налаштована для гри в мафію. Зверніться до адміністратора бота.");
            return;
        }
        String key = gameKey(chatId, threadId);
        if (games.containsKey(key)) {
            tg.sendToThread(chatId, threadId, "⚠️ Гра в цій гілці вже створена!");
            return;
        }

        MafiaSession session = new MafiaSession(chatId, threadId);
        games.put(key, session);
        session.setTimeLeft(REGISTRATION_SECONDS);

        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("✋ Приєднатися (0)").callbackData("MAFIA_JOIN_" + threadId).build()))
                .build();
        SendMessage msg = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .messageThreadId(threadId)
                .text(String.format("🕵️‍♂️ *Гра МАФІЯ розпочинається!*\n\n⏳ *До початку:* %d сек.\n\n👥 *Гравці (0):*", session.getTimeLeft()))
                .parseMode("Markdown")
                .replyMarkup(markup)
                .build();

        try {
            Message sent = tg.bot().execute(msg);
            session.setRegistrationMessageId(sent.getMessageId());

            // Таймер реєстрації: щосекунди
            ScheduledFuture<?> timer = scheduler.scheduleAtFixedRate(() -> {
                session.setTimeLeft(session.getTimeLeft() - 1);
                if (session.getTimeLeft() <= 0) {
                    session.stopTimer();
                    if (session.getPlayers().isEmpty()) {
                        tg.sendToThread(chatId, threadId, "🛑 Гра скасована: недостатньо гравців.");
                        games.remove(key);
                    } else {
                        startGame(chatId, threadId, key, session);
                    }
                } else {
                    updateRegistrationMessage(chatId, session);
                }
            }, 1, 1, TimeUnit.SECONDS);
            session.setCurrentTimer(timer);
        } catch (TelegramApiException e) {
            log.error("Unexpected error", e);
        }
    }

    private void join(CallbackQuery callback, long chatId, int threadId) {
        String callbackId = callback.getId();
        MafiaSession session = games.get(gameKey(chatId, threadId));
        if (session == null || session.getPhase() != GamePhase.REGISTRATION) {
            tg.answerCallback(callbackId, "❌ Реєстрація вже закрита або гри не існує.");
            return;
        }

        long joinerId = callback.getFrom().getId();
        String joinerName = callback.getFrom().getFirstName();
        if (session.hasPlayer(joinerId)) {
            tg.answerCallback(callbackId, "⚠️ Ви вже в грі!");
            return;
        }

        // Підписка і можливість писати в ЛС (ролі приходять туди)
        boolean isSubscribed = subscription.isSubscribed(joinerId);
        boolean canDM = true;
        try {
            tg.bot().execute(SendChatAction.builder().chatId(String.valueOf(joinerId)).action("typing").build());
        } catch (TelegramApiException e) {
            canDM = false;
        }

        if (!isSubscribed || !canDM) {
            String deepLink = "https://t.me/" + Config.BOT_USERNAME + "?start=auth_" + chatId + "_" + threadId;
            InlineKeyboardMarkup authMarkup = InlineKeyboardMarkup.builder()
                    .keyboardRow(Collections.singletonList(
                            InlineKeyboardButton.builder().text("🤖 Авторизація").url(deepLink).build()))
                    .build();
            SendMessage authMsg = SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .messageThreadId(threadId)
                    .text("⚠️ [" + joinerName + "](tg://user?id=" + joinerId + "), для участі потрібно підписатися на канал та запустити бота!")
                    .parseMode("Markdown")
                    .replyMarkup(authMarkup)
                    .build();
            try {
                Message sentAuth = tg.bot().execute(authMsg);
                scheduler.schedule(() -> tg.deleteQuietly(chatId, sentAuth.getMessageId()), 15, TimeUnit.SECONDS);
            } catch (Exception ignored) {}

            tg.answerCallback(callbackId, "⚠️ Потрібна авторизація (див. повідомлення в чаті)");
            return;
        }

        session.addPlayer(new MafiaPlayer(joinerId, joinerName));
        tg.answerCallback(callbackId, "✅ Ви приєдналися до гри!");
        updateRegistrationMessage(chatId, session);
    }

    /** "Почати гру достроково" button. */
    private void startEarly(CallbackQuery callback, long chatId, int threadId) {
        String key = gameKey(chatId, threadId);
        MafiaSession session = games.get(key);
        if (session == null || session.getPhase() != GamePhase.REGISTRATION) {
            tg.answerCallback(callback.getId(), "❌ Гра не знайдена або вже почалася.");
            return;
        }
        if (session.getPlayers().isEmpty()) {
            tg.answerCallback(callback.getId(), "⚠️ Немає гравців для старту!");
            return;
        }
        // The early start used its own simpler role split; it now shares startGame with the timer
        startGame(chatId, threadId, key, session);
        tg.answerCallback(callback.getId(), "✅ Ролі успішно розіслані в ЛС!");
    }

    private void updateRegistrationMessage(long chatId, MafiaSession session) {
        if (session.getRegistrationMessageId() == null) return;

        StringBuilder playersList = new StringBuilder();
        for (int i = 0; i < session.getPlayers().size(); i++) {
            playersList.append(i + 1).append(". ").append(session.getPlayers().get(i).getName()).append("\n");
        }
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("✋ Приєднатися (" + session.getPlayers().size() + ")")
                                .callbackData("MAFIA_JOIN_" + session.getThreadId()).build()))
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("🚀 Почати гру достроково")
                                .callbackData("MAFIA_START_" + session.getThreadId()).build()))
                .build();
        String text = String.format("🕵️‍♂️ *Гра МАФІЯ розпочинається!*\n\n⏳ *До початку:* %d сек.\n\n👥 *Гравці (%d):*\n%s",
                session.getTimeLeft(), session.getPlayers().size(), playersList);
        try {
            tg.bot().execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(session.getRegistrationMessageId())
                    .text(text)
                    .parseMode("Markdown")
                    .replyMarkup(markup)
                    .build());
        } catch (TelegramApiException ignored) {
            // text did not change since the last second
        }
    }

    private synchronized void startGame(long chatId, int threadId, String key, MafiaSession session) {
        if (session.getPhase() != GamePhase.REGISTRATION) return;
        session.stopTimer();
        session.setPhase(GamePhase.NIGHT);

        List<MafiaPlayer> players = session.getPlayers();
        Collections.shuffle(players, new SecureRandom());
        int total = players.size();

        // Мафія є завжди; лікар з 4 гравців, комісар з 5; решта мирні
        players.get(0).setRole(MafiaRole.MAFIA);
        if (total >= 4) players.get(1).setRole(MafiaRole.DOCTOR);
        if (total >= 5) players.get(2).setRole(MafiaRole.DETECTIVE);
        for (int i = (total >= 5 ? 3 : (total >= 4 ? 2 : 1)); i < total; i++) {
            players.get(i).setRole(MafiaRole.CIVILIAN);
        }

        try {
            tg.bot().execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(session.getRegistrationMessageId())
                    .text("🕵️‍♂️ *Гра МАФІЯ почалася!*\n\nУсім гравцям надіслано їхні ролі в особисті повідомлення (ЛС).\n\n🌃 *Настала ніч.* Місто засинає...")
                    .parseMode("Markdown")
                    .build());
        } catch (TelegramApiException e) { log.error("Unexpected error", e); }

        for (MafiaPlayer player : players) {
            playerGames.put(player.getUserId(), key);
            SendMessage roleMsg = SendMessage.builder()
                    .chatId(String.valueOf(player.getUserId()))
                    .text("🎭 Ваша роль у цій грі: *" + player.getRole().getEmojiName() + "*\n\nОчікуйте інструкцій. Нікому не кажіть свою роль!")
                    .parseMode("Markdown")
                    .build();
            try {
                tg.bot().execute(roleMsg);
            } catch (TelegramApiException e) {
                tg.sendToThread(chatId, threadId, "⚠️ Увага! Я не зміг надіслати роль гравцю " + player.getName()
                        + ", бо він не запустив мене в особистих повідомленнях!");
            }
        }
    }

    // --- Заготовки для авторизації через /start auth_<chat>_<thread>; поки не підключені ---

    @SuppressWarnings("unused")
    private void sendBackToGameButton(long userId, long groupChatId, int groupThreadId) {
        String chatIdStr = String.valueOf(groupChatId).replace("-100", "");
        String groupLink = "https://t.me/c/" + chatIdStr + "/" + groupThreadId;
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("🔙 Повернутися до гри").url(groupLink).build()))
                .build();
        tg.sendWithMarkup(userId, "✅ Авторизація успішна! Ви підписані на канал і я можу надсилати вам ролі. \n\nПовертайтеся в гру та тисніть 'Приєднатися' ще раз!", markup);
    }

    @SuppressWarnings("unused")
    private void sendAuthSubscriptionRequest(long userId, long groupChatId, int groupThreadId) {
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("📢 Підписатися").url(Config.CHANNEL_URL).build()))
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("✅ Я підписався")
                                .callbackData("CHECK_AUTH_" + groupChatId + "_" + groupThreadId).build()))
                .build();
        tg.sendWithMarkup(userId, "🔒 Для участі в грі необхідно підписатися на наш канал!", markup);
    }
}
