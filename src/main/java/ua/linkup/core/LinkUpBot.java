package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.bots.DefaultBotOptions;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeChat;
import org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeDefault;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import ua.linkup.admin.AdminCommands;
import ua.linkup.admin.Broadcast;
import ua.linkup.admin.ServerStatus;
import ua.linkup.admin.StatsReport;
import ua.linkup.admin.YtDlpUpdater;
import ua.linkup.download.DownloadProvider;
import ua.linkup.download.DownloadService;
import ua.linkup.download.LinkHandler;
import ua.linkup.download.MusicHandler;
import ua.linkup.download.YtDlpVideoProvider;
import ua.linkup.games.mafia.MafiaGame;
import ua.linkup.media.Converter;
import ua.linkup.media.ImageGenerator;
import ua.linkup.media.PhotoTools;
import ua.linkup.power.PowerAlerts;
import ua.linkup.power.PowerGate;
import ua.linkup.power.PowerMonitor;
import ua.linkup.power.PowerReader;
import ua.linkup.power.PowerStats;
import ua.linkup.power.PowerSaver;
import ua.linkup.power.SafeShutdown;
import ua.linkup.storage.OutboxDao;
import ua.linkup.storage.SettingsDao;
import ua.linkup.download.InlineSearch;
import ua.linkup.storage.Database;
import ua.linkup.storage.DownloadDao;
import ua.linkup.storage.FileCacheDao;
import ua.linkup.storage.PowerDao;
import ua.linkup.storage.UserDao;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The bot: receives updates, applies the subscription gate and routes each update
 * to the module that owns it. No feature logic lives here.
 */
public class LinkUpBot extends TelegramLongPollingBot {

    private static final Logger log = LoggerFactory.getLogger(LinkUpBot.class);

    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(5);
    private final Telegram tg = new Telegram(this);
    private final Tasks tasks = new Tasks(tg, scheduler);
    private final DownloadsCleaner cleaner = new DownloadsCleaner(new File(Config.DOWNLOADS_DIR));
    private final SubscriptionService subscription = new SubscriptionService(tg);

    private final Database db;
    private final UserDao users;
    private final PowerMonitor power;
    private final PowerGate powerGate;
    private final PowerStats powerStats;
    private final RateLimiter rateLimiter = new RateLimiter(Config.RATE_LIMIT_PER_MINUTE, 60_000);

    private final List<DownloadProvider> providers = YtDlpVideoProvider.defaults();
    private final DownloadService downloads;
    private final MusicHandler music;
    private final LinkHandler links;
    private final Converter converter;
    private final PhotoTools photos = new PhotoTools(tg, tasks, cleaner.dir());
    private final ImageGenerator imageGenerator = new ImageGenerator(tg, tasks, cleaner.dir());
    private final MafiaGame mafia = new MafiaGame(tg, subscription, scheduler);
    private final AdminCommands admin;
    private final UserSettings settings;
    private final SettingsMenu settingsMenu;
    private final InlineSearch inline;
    private final YtDlpUpdater ytDlp = new YtDlpUpdater(tasks);

    public LinkUpBot(Database db) {
        super(botOptions(), Config.BOT_TOKEN);
        this.db = db;
        this.users = new UserDao(db);
        this.downloads = new DownloadService(tg, cleaner.dir(), new DownloadDao(db), new FileCacheDao(db));
        // /settings: the chosen language applies to every module through Messages.langOf
        this.settings = new UserSettings(new SettingsDao(db));
        Messages.useChosenLanguage(settings::lang);
        // The command menu follows a language picked in /settings
        this.settingsMenu = new SettingsMenu(tg, settings, id -> tasks.light(() -> applyCommands(id)));
        this.music = new MusicHandler(tg, downloads, tasks, settings);
        this.links = new LinkHandler(tg, tasks, downloads, providers, settings);
        this.converter = new Converter(tg, tasks, cleaner.dir(), new FileCacheDao(db));

        // Світло: стан живлення і "пульс"; до старту polling, щоб старі повідомлення вже знали про відключення
        PowerDao powerDao = new PowerDao(db);
        this.power = new PowerMonitor(new PowerReader(), powerDao);
        this.powerGate = new PowerGate(tg, power, powerDao);
        this.powerStats = new PowerStats(power, powerDao);
        power.onPowerLost(() -> tasks.cancelQueued("power_cancelled"));
        // Admin alerts wait in the database until there is internet
        Outbox outbox = new Outbox(new OutboxDao(db), (chatId, text) ->
                execute(SendMessage.builder().chatId(String.valueOf(chatId)).text(text).build()), tasks::light);
        if (Config.POWER_ALERTS && !Config.ADMIN_IDS.isEmpty()) power.addListener(new PowerAlerts(outbox, Config.ADMIN_IDS));
        // A powered-off laptop stays off: where it can sleep with an alarm it does that instead
        if (PowerSaver.enabled()) {
            new PowerSaver(power).start(scheduler);
        } else {
            power.addListener(new SafeShutdown(power));
        }
        power.start(scheduler);
        outbox.start(scheduler);
        this.inline = new InlineSearch(tg, tasks, new FileCacheDao(db), settings, power::onBattery);

        // Адмінка і щоденне оновлення yt-dlp
        DownloadDao downloadDao = new DownloadDao(db);
        this.admin = new AdminCommands(tg, mafia, users, new StatsReport(users, downloadDao),
                new ServerStatus(tasks, power, ytDlp), new Broadcast(tg, users, tasks::light), ytDlp, tasks);
        ytDlp.start(scheduler);

        // Прибиральник: перший прохід через хвилину після старту, далі щогодини
        scheduler.scheduleAtFixedRate(() -> {
            cleaner.sweep();
            subscription.purgeExpired();
            powerGate.purge();
            rateLimiter.purge();
        }, 1, 60, TimeUnit.MINUTES);
    }

    private static DefaultBotOptions botOptions() {
        DefaultBotOptions options = new DefaultBotOptions();
        options.setBaseUrl(Config.TELEGRAM_API_URL + "bot");
        return options;
    }

    @Override public String getBotUsername() { return Config.BOT_USERNAME; }

    @Override public String getBotToken() { return Config.BOT_TOKEN; }

    @Override
    public void onUpdateReceived(Update update) {
        User user = null;
        long chatId = 0;
        Integer threadId = null;
        if (update.hasMessage()) {
            user = update.getMessage().getFrom();
            chatId = update.getMessage().getChatId();
            threadId = update.getMessage().getMessageThreadId();
        } else if (update.hasCallbackQuery()) {
            user = update.getCallbackQuery().getFrom();
            Message source = update.getCallbackQuery().getMessage(); // null for buttons under inline messages
            chatId = source != null ? source.getChatId() : user.getId();
            threadId = source != null ? source.getMessageThreadId() : null;
        } else if (update.hasInlineQuery()) {
            user = update.getInlineQuery().getFrom();
        }

        if (user != null && !Boolean.TRUE.equals(user.getIsBot())) {
            users.touch(user.getId(), user.getUserName(), user.getFirstName(), Messages.langOf(user));
        }

        // Забанені: мовчки ігноруємо
        if (user != null && !Config.isAdmin(user.getId()) && users.isBanned(user.getId())) return;

        // Inline-режим (@bot пісня в будь-якому чаті): без перевірки підписки, бо відповісти там нікуди
        if (update.hasInlineQuery()) {
            inline.answer(update.getInlineQuery());
            return;
        }

        // Немає світла або повідомлення застаріло (бот був недоступний): пояснюємо і не обробляємо
        if (powerGate.intercept(update)) return;
        if (update.hasCallbackQuery() && update.getCallbackQuery().getMessage() == null) {
            tg.answerCallback(update.getCallbackQuery().getId(), null); // a button the bot no longer has
            return;
        }

        boolean isCheckButton = update.hasCallbackQuery()
                && SubscriptionService.CHECK_CALLBACK.equals(update.getCallbackQuery().getData());

        // Глобальна перевірка підписки (можна вимкнути через REQUIRE_SUBSCRIPTION=false)
        if (user != null && !isCheckButton && Config.subscriptionCheckEnabled() && !subscription.isSubscribed(user.getId())) {
            String callbackId = update.hasCallbackQuery() ? update.getCallbackQuery().getId() : null;
            subscription.sendRequest(user, chatId, threadId, callbackId);
            return;
        }

        if (update.hasMessage()) {
            Message message = update.getMessage();
            if (message.hasPhoto()) {
                String lang = Messages.langOf(message.getFrom());
                if (rateLimited(message.getFrom().getId(), message.getChatId(), lang, null)) return;
                photos.showMenu(message.getChatId(), message.getPhoto(), lang);
            } else if (message.hasText()) {
                handleText(message);
            } else {
                converter.offer(message, Messages.langOf(message.getFrom()));
            }
        } else if (update.hasCallbackQuery()) {
            handleCallback(update.getCallbackQuery());
        }
    }

    private void handleText(Message message) {
        String text = message.getText().trim();
        long chatId = message.getChatId();
        long userId = message.getFrom().getId();
        String lang = Messages.langOf(message.getFrom());
        Integer threadId = message.getMessageThreadId();
        Boolean isTopicMessage = message.getIsTopicMessage();

        // 1. Базові команди
        if (text.startsWith("/start")) {
            handleStart(text, userId, chatId, lang);
            return;
        }
        if (text.equals("/settings") || text.startsWith("/settings@")) {
            settingsMenu.show(chatId, userId, lang);
            return;
        }
        if (text.equals("/power") || text.startsWith("/power@")) {
            tg.send(chatId, powerStats.report(lang));
            return;
        }
        if (admin.handle(message, text)) return;
        if (text.startsWith("/imagine")) {
            imageGenerator.handleCommand(chatId, text, lang);
            return;
        }

        // 2. Мафія: /mafia і "щит" ігрової гілки під час гри
        if (mafia.handleMessage(text, chatId, threadId, isTopicMessage, userId)) return;

        // 3. Посилання та пошук музики (лише якщо це не гра і не команда).
        // LinkHandler бере лише перевірене http(s)-посилання з тексту, а не весь текст:
        // інакше повідомлення на кшталт "--exec=... tiktok.com" пішло б у yt-dlp як опція.
        try {
            if (rateLimited(userId, chatId, lang, null)) return;
            if (!links.handle(text, userId, chatId, lang)) {
                // Пошук триває ~2-3 с: не блокуємо потік, що приймає оновлення для всіх
                tasks.light(() -> music.search(text, userId, chatId, threadId, lang));
            }
        } catch (Exception e) {
            log.error("Unexpected error", e);
            tg.send(chatId, Messages.get(lang, "tiktok_error"));
        }
    }

    private void handleStart(String text, long userId, long chatId, String lang) {
        String[] parts = text.split("\\s+");
        if (parts.length > 1 && parts[1].startsWith(InlineSearch.SONG_PAYLOAD)) {
            // "Слухати в боті" з inline-режиму
            music.sendSong(parts[1].substring(InlineSearch.SONG_PAYLOAD.length()), userId, chatId, lang);
            return;
        }
        if (parts.length > 1 && parts[1].equals(AdminCommands.ARCHIVE_PAYLOAD)) {
            File zipFile = new File(cleaner.dir(), "Transator.zip");
            if (zipFile.exists()) {
                tg.send(chatId, Messages.get(lang, "archive_here"));
                tg.sendFile(chatId, zipFile, lang);
            } else {
                tg.send(chatId, Messages.get(lang, "archive_missing"));
            }
            return;
        }
        tg.send(chatId, Messages.get(lang, "start"), "Markdown");
    }

    private void handleCallback(CallbackQuery callback) {
        String lang = Messages.langOf(callback.getFrom());
        long chatId = callback.getMessage().getChatId();

        // Кнопки, що запускають важку роботу, рахуються в той самий ліміт, що й повідомлення
        String data = callback.getData() == null ? "" : callback.getData();
        if ((data.startsWith("SONG_") || data.startsWith("AUDIO_") || data.startsWith("VQ_") || data.startsWith("IMG_") || data.startsWith("CONV_"))
                && rateLimited(callback.getFrom().getId(), chatId, lang, callback.getId())) return;

        if (SubscriptionService.CHECK_CALLBACK.equals(callback.getData())) {
            if (subscription.isSubscribed(callback.getFrom().getId())) {
                tg.answerCallback(callback.getId(), Messages.get(lang, "sub_thanks"));
                tg.deleteQuietly(chatId, callback.getMessage().getMessageId());
                tg.send(chatId, Messages.get(lang, "start"), "Markdown");
            } else {
                tg.answerCallback(callback.getId(), Messages.get(lang, "sub_fail"));
            }
            return;
        }
        if (settingsMenu.handleCallback(callback)) return;
        if (photos.handleCallback(callback, lang)) return;
        if (music.handleCallback(callback, lang)) return;
        if (links.handleCallback(callback, lang)) return;
        if (converter.handleCallback(callback, lang)) return;
        if (admin.handleCallback(callback)) return;
        mafia.handleCallback(callback);
    }

    /**
     * Anti-spam: true if the user sent more than RATE_LIMIT_PER_MINUTE requests in the last minute.
     * They are told once per minute; a button gets a short popup instead.
     */
    private boolean rateLimited(long userId, long chatId, String lang, String callbackId) {
        if (Config.isAdmin(userId)) return false;
        RateLimiter.Decision d = rateLimiter.check(userId);
        if (d.allowed()) return false;
        String text = Messages.format(lang, "rate_limited", d.waitSeconds());
        if (callbackId != null) tg.answerCallback(callbackId, text);
        else if (d.tellUser()) tg.send(chatId, text);
        return true;
    }

    /**
     * Graceful stop: no new heavy work, wait up to waitSeconds for running downloads
     * (killing what is left after that), then stop timers. The caller stops polling first
     * and closes the database after.
     */
    public void shutdown(long waitSeconds) {
        power.markCleanStop();
        try {
            int running = tasks.activeHeavy(), queued = tasks.queuedHeavy();
            if (running + queued > 0) log.info("Waiting up to {} s for {} running and {} queued task(s)", waitSeconds, running, queued);
            if (!tasks.shutdown(waitSeconds, TimeUnit.SECONDS)) log.warn("Tasks did not finish in {} s, stopped them", waitSeconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        scheduler.shutdownNow();
    }

    static List<BotCommand> userCommands(String lang) {
        List<BotCommand> commands = new ArrayList<>();
        commands.add(new BotCommand("/start", Messages.get(lang, "cmd_start")));
        commands.add(new BotCommand("/settings", Messages.get(lang, "cmd_settings")));
        commands.add(new BotCommand("/power", Messages.get(lang, "cmd_power")));
        if (Config.FEATURE_IMAGINE) commands.add(new BotCommand("/imagine", Messages.get(lang, "cmd_imagine")));
        return commands;
    }

    /**
     * The command menu in every language (Telegram shows the one of the user's app),
     * plus each admin's own menu with the admin commands.
     */
    public void registerCommands() {
        setCommands(userCommands(Messages.DEFAULT_LANG), new BotCommandScopeDefault(), null);
        for (String lang : Messages.SUPPORTED) setCommands(userCommands(lang), new BotCommandScopeDefault(), lang);
        for (Long adminId : Config.ADMIN_IDS) applyCommands(adminId);
        if (Config.ADMIN_IDS.isEmpty()) log.warn("ADMIN_IDS is empty: admin commands are disabled");
    }

    /**
     * A user's own command menu: a language picked in /settings overrides the app's language.
     * Admins always have their own menu (with admin commands), in every language or the picked one.
     */
    void applyCommands(long userId) {
        String chosen = settings.lang(userId);
        BotCommandScopeChat scope = new BotCommandScopeChat(String.valueOf(userId));
        if (Config.isAdmin(userId)) {
            // A menu with a language code wins over one without, so those go when a language is picked
            for (String lang : Messages.SUPPORTED) {
                if (chosen == null) setCommands(adminCommands(lang), scope, lang);
                else deleteCommands(scope, lang);
            }
            setCommands(adminCommands(chosen != null ? chosen : Messages.DEFAULT_LANG), scope, null);
        } else if (chosen != null) {
            setCommands(userCommands(chosen), scope, null);
        } else {
            deleteCommands(scope, null);
        }
    }

    private void setCommands(List<BotCommand> commands, org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScope scope,
                             String lang) {
        try {
            execute(new SetMyCommands(commands, scope, lang));
        } catch (TelegramApiException e) {
            log.warn("Setting the command menu failed: {}", e.getMessage());
        }
    }

    private void deleteCommands(org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScope scope, String lang) {
        try {
            execute(new org.telegram.telegrambots.meta.api.methods.commands.DeleteMyCommands(scope, lang));
        } catch (TelegramApiException e) {
            log.debug("Deleting the command menu failed: {}", e.getMessage());
        }
    }

    private static List<BotCommand> adminCommands(String lang) {
        List<BotCommand> adminCommands = new ArrayList<>(userCommands(lang));
        adminCommands.add(new BotCommand("/stats", "Статистика: користувачі, завантаження"));
        adminCommands.add(new BotCommand("/status", "Стан сервера: CPU, RAM, диск, черга"));
        adminCommands.add(new BotCommand("/broadcast", "Розсилка всім (з підтвердженням)"));
        adminCommands.add(new BotCommand("/ban", "Заблокувати: id, @username або відповіддю"));
        adminCommands.add(new BotCommand("/unban", "Розблокувати користувача"));
        adminCommands.add(new BotCommand("/update_ytdlp", "Оновити yt-dlp зараз"));
        adminCommands.add(new BotCommand("/join_thread", "Приєднати бота до вітки"));
        return adminCommands;
    }
}
