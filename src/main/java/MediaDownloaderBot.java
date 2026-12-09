import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.groupadministration.GetChatMember;
import org.telegram.telegrambots.meta.api.methods.send.SendAudio;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendSticker;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.PhotoSize;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.chatmember.ChatMember;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class MediaDownloaderBot extends TelegramLongPollingBot {

    private final Map<Long, Integer> pageMap = new ConcurrentHashMap<>();
    private static final int PAGE_SIZE = 5;
    private final Map<Long, List<DownloaderAPI.YouTubeSong>> youtubeMap = new ConcurrentHashMap<>();
    private final Map<Long, Boolean> chatMode = new ConcurrentHashMap<>();
    private final File downloadsDir = new File(Config.DOWNLOADS_DIR);
    private final Map<String, Map<String, String>> langMessages = new HashMap<>();
    private final Map<Long, String> currentPhotoMap = new ConcurrentHashMap<>();
    private enum UserState { IDLE, WAITING_FOR_PACK_TITLE, WAITING_FOR_PACK_NAME, ADDING_STICKERS_TO_PACK }
    private final Map<Long, UserState> userStateMap = new ConcurrentHashMap<>();
    private final Map<Long, String> tempPackTitle = new ConcurrentHashMap<>();
    private final Map<Long, String> tempPackName = new ConcurrentHashMap<>();
    private static final String CHANNEL_ID = Config.CHANNEL_ID;
    private static final String CHANNEL_URL = Config.CHANNEL_URL;
    // Зберігає зв'язок: chatId (групи) -> messageThreadId (гілки)
    private final Map<Long, Integer> activeGameThreads = new ConcurrentHashMap<>();
    private final Map<String, MafiaSession> activeMafiaGames = new ConcurrentHashMap<>();
    // Зберігає прив'язку: userId -> gameKey (до якої гри зараз прив'язаний гравець)
    private final Map<Long, String> playerActiveGames = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(5);
    /** userId -> час (мс), до якого вважаємо користувача підписаним на канал. */
    private final Map<Long, Long> subscriptionCache = new ConcurrentHashMap<>();

    private String getGameKey(long chatId, int threadId) {
        return chatId + "_" + threadId;
    }

    public MediaDownloaderBot() {
        super();
        if (!downloadsDir.exists()) downloadsDir.mkdirs();
        initMessages();
        // Прибиральник: перший прохід через хвилину після старту, далі щогодини
        scheduler.scheduleAtFixedRate(this::sweepDownloads, 1, 60, TimeUnit.MINUTES);
    }

    /** Файли в downloads/, які прибиральник ніколи не чіпає (архів для /start my_secret_archive). */
    private static final Set<String> PROTECTED_DOWNLOADS = Set.of("Transator.zip");

    /**
     * Видаляє з downloads/ усе старше DOWNLOADS_MAX_AGE_HOURS: залишки після помилок,
     * недокачані .part, проміжні файли. Свіжі файли не чіпає, бо їх може саме обробляти задача.
     */
    private void sweepDownloads() {
        // Заодно прибираємо прострочені записи кешу підписки, щоб мапа не росла
        long now = System.currentTimeMillis();
        subscriptionCache.values().removeIf(validUntil -> validUntil <= now);
        try {
            File[] files = downloadsDir.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(Config.DOWNLOADS_MAX_AGE_HOURS);
            int removed = 0;
            long freed = 0;
            for (File file : files) {
                if (!file.isFile() || PROTECTED_DOWNLOADS.contains(file.getName())) continue;
                if (file.lastModified() >= cutoff) continue;
                long size = file.length();
                if (file.delete()) { removed++; freed += size; }
            }
            if (removed > 0) {
                System.out.printf("Downloads sweep: removed %d file(s), freed %.1f MB%n", removed, freed / 1048576.0);
            }
        } catch (Exception e) {
            // Помилка прибиральника не повинна зупиняти наступні запуски scheduleAtFixedRate
            System.err.println("Downloads sweep failed: " + e.getMessage());
        }
    }

    /** Видаляє тимчасовий файл після відправки (ігноруючи захищені). */
    private void deleteQuietly(File file) {
        if (file == null || PROTECTED_DOWNLOADS.contains(file.getName())) return;
        if (file.exists() && !file.delete()) {
            System.err.println("Could not delete " + file.getAbsolutePath() + ", the sweeper will retry");
        }
    }

    private void initMessages() {
        // --- ENGLISH (EN) ---
        langMessages.put("en", new HashMap<>() {{
            put("start", "*🎉 Welcome to Fazbear Frights Bot!* 🎵\n\n" +
                    "• Send a TikTok link and I will download it without a watermark!\n" +
                    "• Write the name of the song or artist and I’ll find it on YouTube!\n" +
                    "• Send a PHOTO to enhance its quality using AI!\n\n" +
                    "Support: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
            put("ai_enabled", "🤖 AI Chat enabled!");
            put("ai_disabled", "🛑 AI Chat disabled.");
            put("tiktok_wait", "⏳ Downloading TikTok video...");
            put("tiktok_error", "Oops, I have some problems. Contact admin 🥰");
            put("youtube_not_found", "Oops, I can’t find any songs. 🤔");
            put("youtube_download_error", "Oops, trouble downloading. Try again 🥰");
            put("youtube_choice_error", "Sorry, wrong choice! 😓");
            put("youtube_menu", "Choose the song:");
            put("callback_expired", "Request expired. Search again ⏰");
            put("callback_downloading", "Downloading started...");
            put("file_error", "Error sending file ❌");
            put("downloading", "⏳ Downloading: %s");
            put("twitter_image", "Bro… On Twitter you can download images directly 😎");
            put("pinterest_wait", "⏳ Downloading Pinterest video...");
            put("pinterest_error", "❌ Failed to download Pinterest video.");
            put("pinterest_caption", "🎬 Downloaded from Pinterest!");

            // --- FOTO & AI (ОНОВЛЕНО) ---
            put("photo_menu", "📸 Photo received! Select an option:");
            put("btn_enhance", "✨ Enhance Quality (HD)");
            put("btn_resize", "📏 Resize (Coming soon)");
            put("photo_expired", "❌ Photo expired. Please resend.");
            put("ai_toast", "🚀 Working on it... (10-20s)");
            put("ai_processing", "🎨 Enhancing quality... Please wait a moment."); // <-- ЗМІНЕНО
            put("ai_caption", "✨ Here is your HD photo"); // <-- ЗМІНЕНО
            put("ai_error", "❌ Error: %s");
            put("coming_soon", "🚧 Coming soon!");
            put("btn_remove_bg", "✂️ Remove Background"); // <-- ЗАМІНЕНО
            put("bg_processing", "✂️ Removing background... %s"); // <-- ДОДАНО (для прогрес-бару)
            put("bg_caption", "✨ Here is your PNG without background"); // <-- ДОДАНО
            put("gen_start", "🎨 Починаю малювати... Це займе 10-20 секунд (завантажую GPU).");
            put("gen_wait", "🎨 Малюю: '%s'...");
            put("gen_done", "✨ Готово! Ось ваш арт.");
            put("gen_error", "❌ Не вдалося згенерувати. Спробуйте простіший запит англійською.");

            put("sub_req", "🔒 To use the bot, please subscribe to our channel!");
            put("btn_sub", "📢 Subscribe");
            put("btn_check", "✅ I Subscribed");
            put("sub_thanks", "🎉 Thanks! You can now use the bot.");
            put("sub_fail", "❌ You are not subscribed yet. Please join.");
        }});

        // --- UKRAINIAN (UK) ---
        langMessages.put("uk", new HashMap<>() {{
            put("start", "*🎉 Ласкаво просимо в Fazbear Frights Bot!* 🎵\n\n" +
                    "• Надішліть посилання TikTok, і я завантажу його без водяного знаку!\n" +
                    "• Напишіть назву пісні, і я знайду її на YouTube!\n" +
                    "• Надішліть ФОТО, щоб покращити його якість за допомогою AI!\n\n" +
                    "Підтримка: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
            put("ai_enabled", "🤖 Чат з AI увімкнено!");
            put("ai_disabled", "🛑 Чат з AI вимкнено.");
            put("tiktok_wait", "⏳ Завантаження TikTok...");
            put("tiktok_error", "Упс, проблеми. Пишіть адміну 🥰");
            put("youtube_not_found", "Упс, пісню не знайдено. 🤔");
            put("youtube_download_error", "Помилка завантаження. Спробуйте ще раз 🥰");
            put("youtube_choice_error", "Неправильний вибір! 😓");
            put("youtube_menu", "Оберіть пісню:");
            put("callback_expired", "Запит застарів. Шукайте знову ⏰");
            put("callback_downloading", "Завантаження розпочато...");
            put("file_error", "Помилка надсилання файлу ❌");
            put("downloading", "⏳ Завантаження: %s");
            put("twitter_image", "Бро… У Твіттері і так можна скачати картинку 😎");
            put("pinterest_wait", "⏳ Завантаження Pinterest...");
            put("pinterest_error", "❌ Не вдалося завантажити з Pinterest.");
            put("pinterest_caption", "🎬 Завантажено з Pinterest!");

            // --- FOTO & AI (ОНОВЛЕНО) ---
            put("photo_menu", "📸 Фото отримано! Оберіть дію:");
            put("btn_enhance", "✨ Покращити якість (HD)");
            put("btn_resize", "📏 Змінити розмір (Скоро)");
            put("btn_remove_bg", "✂️ Видалити фон");
            put("photo_expired", "❌ Фото застаріло. Надішліть знову.");
            put("ai_toast", "🚀 Чаклуємо... (10-20с)");
            put("ai_processing", "🎨 Покращую якість фото... Зачекайте хвилинку."); // <-- ЗМІНЕНО
            put("ai_caption", "✨ Ваше фото у кращій якості"); // <-- ЗМІНЕНО
            put("ai_error", "❌ Помилка: %s");
            put("coming_soon", "🚧 Скоро буде!");
            put("gen_start", "🎨 Починаю малювати... Це займе 10-20 секунд (завантажую GPU).");
            put("gen_wait", "🎨 Малюю: '%s'...");
            put("gen_done", "✨ Готово! Ось ваш арт.");
            put("gen_error", "❌ Не вдалося згенерувати. Спробуйте простіший запит англійською.");

            put("sub_req", "🔒 Щоб користуватися ботом, підпишіться на наш канал!");
            put("btn_sub", "📢 Підписатися");
            put("btn_check", "✅ Я підписався");
            put("sub_thanks", "🎉 Дякую! Тепер ви можете користуватися ботом.");
            put("sub_fail", "❌ Ви ще не підписалися. Будь ласка, вступіть у канал.");
        }});

        // --- GERMAN (DE) ---
        langMessages.put("de", new HashMap<>() {{
            put("start", "*🎉 Willkommen beim Fazbear Frights Bot!* 🎵\n\n" +
                    "• Sende einen TikTok-Link, und ich lade es ohne Wasserzeichen herunter!\n" +
                    "• Schreibe den Songnamen, und ich finde ihn auf YouTube!\n" +
                    "• Sende ein FOTO, um die Qualität mit KI zu verbessern!\n\n" +
                    "Support: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
            put("ai_enabled", "🤖 KI-Chat aktiviert!");
            put("ai_disabled", "🛑 KI-Chat deaktiviert.");
            put("tiktok_wait", "⏳ TikTok wird heruntergeladen...");
            put("tiktok_error", "Hoppla, Probleme. Kontaktiere den Admin 🥰");
            put("youtube_not_found", "Hoppla, Song nicht gefunden. 🤔");
            put("youtube_download_error", "Fehler beim Laden. Versuch es nochmal 🥰");
            put("youtube_choice_error", "Falsche Wahl! 😓");
            put("youtube_menu", "Wähle den Song:");
            put("callback_expired", "Anfrage abgelaufen. Suche erneut ⏰");
            put("callback_downloading", "Download gestartet...");
            put("file_error", "Fehler beim Senden der Datei ❌");
            put("downloading", "⏳ Wird geladen: %s");
            put("twitter_image", "Brudi… Auf Twitter kannst du Bilder direkt laden 😎");
            put("pinterest_wait", "⏳ Pinterest wird geladen...");
            put("pinterest_error", "❌ Fehler beim Laden von Pinterest.");
            put("pinterest_caption", "🎬 Von Pinterest heruntergeladen!");

            // --- FOTO & AI (ОНОВЛЕНО) ---
            put("photo_menu", "📸 Foto erhalten! Wähle eine Option:");
            put("btn_enhance", "✨ Qualität verbessern (HD)");
            put("btn_resize", "📏 Größe ändern (Bald)");
            put("photo_expired", "❌ Foto veraltet. Bitte erneut senden.");
            put("ai_toast", "🚀 Arbeitet daran... (10-20s)");
            put("ai_processing", "🎨 Verbessere die Qualität... Bitte warten."); // <-- ЗМІНЕНО
            put("ai_caption", "✨ Hier ist dein HD-Foto"); // <-- ЗМІНЕНО
            put("ai_error", "❌ Fehler: %s");
            put("coming_soon", "🚧 Bald verfügbar!");

            put("sub_req", "🔒 Um den Bot zu nutzen, abonnieren Sie bitte unseren Kanal!");
            put("btn_sub", "📢 Abonnieren");
            put("btn_check", "✅ Ich habe abonniert");
            put("sub_thanks", "🎉 Danke! Du kannst den Bot jetzt nutzen.");
            put("sub_fail", "❌ Du hast noch nicht abonniert.");
        }});

        // --- SPANISH (ES) ---
        langMessages.put("es", new HashMap<>() {{
            put("start", "*🎉 ¡Bienvenido a Fazbear Frights Bot!* 🎵\n\n" +
                    "• ¡Envía un enlace de TikTok y lo descargaré sin marca de agua!\n" +
                    "• ¡Escribe el nombre de la canción y la encontraré en YouTube!\n" +
                    "• ¡Envía una FOTO para mejorar su calidad con IA!\n\n" +
                    "Soporte: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
            put("ai_enabled", "🤖 Chat IA activado!");
            put("ai_disabled", "🛑 Chat IA desactivado.");
            put("tiktok_wait", "⏳ Descargando TikTok...");
            put("tiktok_error", "Ups, problemas. Contacta al admin 🥰");
            put("youtube_not_found", "Ups, canción no encontrada. 🤔");
            put("youtube_download_error", "Error de descarga. Intenta de nuevo 🥰");
            put("youtube_choice_error", "¡Elección incorrecta! 😓");
            put("youtube_menu", "Elige la canción:");
            put("callback_expired", "Solicitud expirada. Busca de nuevo ⏰");
            put("callback_downloading", "Descarga iniciada...");
            put("file_error", "Error al enviar archivo ❌");
            put("downloading", "⏳ Descargando: %s");
            put("twitter_image", "Bro… En Twitter puedes descargar imágenes directamente 😎");
            put("pinterest_wait", "⏳ Descargando Pinterest...");
            put("pinterest_error", "❌ Falló la descarga de Pinterest.");
            put("pinterest_caption", "🎬 ¡Descargado de Pinterest!");

            // --- FOTO & AI (ОНОВЛЕНО) ---
            put("photo_menu", "📸 ¡Foto recibida! Selecciona una opción:");
            put("btn_enhance", "✨ Mejorar Calidad (HD)");
            put("btn_resize", "📏 Cambiar tamaño (Pronto)");
            put("photo_expired", "❌ Foto expirada. Envíala de nuevo.");
            put("ai_toast", "🚀 Trabajando... (10-20s)");
            put("ai_processing", "🎨 Mejorando la calidad... Por favor espera."); // <-- ЗМІНЕНО
            put("ai_caption", "✨ Aquí tienes tu foto en HD"); // <-- ЗМІНЕНО
            put("ai_error", "❌ Error: %s");
            put("coming_soon", "🚧 ¡Pronto disponible!");

            put("sub_req", "🔒 Para usar el bot, ¡suscríbete a nuestro canal!");
            put("btn_sub", "📢 Suscribirse");
            put("btn_check", "✅ Me suscribí");
            put("sub_thanks", "🎉 ¡Gracias! Ahora puedes usar el bot.");
            put("sub_fail", "❌ Aún no te has suscrito.");
        }});
    }

    private String getLang(Update update) {
        if (update != null && update.hasMessage() && update.getMessage().getFrom() != null) {
            String code = update.getMessage().getFrom().getLanguageCode();
            if (code != null) {
                if (code.startsWith("uk")) return "uk";
                if (code.startsWith("de")) return "de";
                if (code.startsWith("es")) return "es";
            }
        }
        // Якщо мова не визначена або інша - повертаємо англійську
        return "en";
    }

    private String msg(Update update, String key) {
        return langMessages.getOrDefault(getLang(update), langMessages.get("en")).getOrDefault(key, key);
    }

    @Override
    public String getBotUsername() { return Config.BOT_USERNAME; }

    @Override
    public String getBotToken() { return Config.BOT_TOKEN; }

    @Override
    public void onUpdateReceived(Update update) {
        long userId = 0;
        long chatId = 0;
        Integer messageThreadId = null; // Додаємо змінну для гілки

        // Отримуємо ID користувача та гілки незалежно від типу апдейту
        if (update.hasMessage()) {
            userId = update.getMessage().getFrom().getId();
            chatId = update.getMessage().getChatId();
            messageThreadId = update.getMessage().getMessageThreadId();
        } else if (update.hasCallbackQuery()) {
            userId = update.getCallbackQuery().getFrom().getId();
            chatId = update.getCallbackQuery().getMessage().getChatId();
            messageThreadId = update.getCallbackQuery().getMessage().getMessageThreadId();
        }

        boolean isCheckButton = update.hasCallbackQuery() && update.getCallbackQuery().getData().equals("CHECK_SUBSCRIPTION");

        // Глобальна перевірка підписки (можна вимкнути через REQUIRE_SUBSCRIPTION=false)
        if (userId != 0 && !isCheckButton && Config.subscriptionCheckEnabled()) {
            if (!isUserSubscribed(userId)) {
                sendSubscriptionRequest(userId, chatId, messageThreadId, update);
                return;
            }
        }

        if (update.hasMessage()) {
            if (update.getMessage().hasPhoto()) {
                handlePhoto(update);
            } else if (update.getMessage().hasText()) {
                handleMessage(update);
            }
        } else if (update.hasCallbackQuery()) {
            handleCallback(update.getCallbackQuery());
        }
    }

    private boolean isUserSubscribed(long userId) {
        if (!Config.subscriptionCheckEnabled()) return true;
        // Кешуємо лише "підписаний": після підписки кнопка перевірки спрацює одразу,
        // а запит до Telegram не йде на кожне повідомлення
        Long validUntil = subscriptionCache.get(userId);
        if (validUntil != null) {
            if (validUntil > System.currentTimeMillis()) return true;
            subscriptionCache.remove(userId);
        }
        try {
            GetChatMember getChatMember = new GetChatMember();
            getChatMember.setChatId(CHANNEL_ID);
            getChatMember.setUserId(userId);

            ChatMember chatMember = execute(getChatMember);
            String status = chatMember.getStatus();

            // Користувач підписаний, якщо він: власник, адмін або учасник
            boolean subscribed = status.equals("creator") || status.equals("administrator") || status.equals("member");
            if (subscribed) {
                subscriptionCache.put(userId, System.currentTimeMillis()
                        + TimeUnit.MINUTES.toMillis(Config.SUBSCRIPTION_CACHE_MINUTES));
            }
            return subscribed;
        } catch (TelegramApiException e) {
            System.err.println("Помилка перевірки підписки (перевір, чи бот адмін каналу): " + e.getMessage());
            // Якщо помилка (наприклад, канал не знайдено), краще повернути true, щоб не блокувати всіх, або false для суворості
            return false;
        }
    }

    private void sendSubscriptionRequest(long userId, long fallbackChatId, Integer fallbackThreadId, Update update) {
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder()
                                .text(msg(update, "btn_sub"))
                                .url(CHANNEL_URL)
                                .build()
                ))
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder()
                                .text(msg(update, "btn_check"))
                                .callbackData("CHECK_SUBSCRIPTION")
                                .build()
                ))
                .build();

        // 1. НАМАГАЄМОСЯ ВІДПРАВИТИ В ЛС (chatId = userId)
        SendMessage msg = SendMessage.builder()
                .chatId(String.valueOf(userId))
                .text(msg(update, "sub_req"))
                .replyMarkup(markup)
                .build();

        try {
            execute(msg);

            // Якщо це був клік по кнопці, показуємо спливаюче вікно
            if (update.hasCallbackQuery()) {
                answerCallback(update.getCallbackQuery().getId(), "⚠️ Перевірте особисті повідомлення від бота!");
            }

        } catch (TelegramApiException e) {
            // 2. ЯКЩО БОТ НЕ МОЖЕ НАПИСАТИ В ЛС (юзер його не запускав)
            // Формуємо коротке повідомлення в гілку, щоб людина пішла в бота

            String firstName = update.hasMessage() ?
                    update.getMessage().getFrom().getFirstName() :
                    update.getCallbackQuery().getFrom().getFirstName();

            SendMessage fallbackMsg = SendMessage.builder()
                    .chatId(String.valueOf(fallbackChatId))
                    .text("⚠️ [" + firstName + "](tg://user?id=" + userId + "), я не можу написати вам в ЛС! Запустіть мене (@" + getBotUsername() + "), щоб отримати доступ.")
                    .parseMode("Markdown")
                    .build();

            if (fallbackThreadId != null) {
                fallbackMsg.setMessageThreadId(fallbackThreadId);
            }

            try { execute(fallbackMsg); } catch (Exception ignored) {}

            // Показуємо помилку на кнопці (якщо клікали)
            if (update.hasCallbackQuery()) {
                answerCallback(update.getCallbackQuery().getId(), "❌ Спочатку запустіть бота в ЛС!");
            }
        }
    }

    // --- Обробка вхідного фото ---
    private void handlePhoto(Update update) {
        long chatId = update.getMessage().getChatId();

        List<PhotoSize> photos = update.getMessage().getPhoto();
        String fileId = photos.get(photos.size() - 1).getFileId();
        currentPhotoMap.put(chatId, fileId);

        // Кнопки вимкнених фіч (FEATURE_UPSCALE / FEATURE_REMOVE_BG) не показуємо
        var markupBuilder = InlineKeyboardMarkup.builder();
        if (Config.FEATURE_UPSCALE) {
            markupBuilder.keyboardRow(Collections.singletonList(
                    InlineKeyboardButton.builder().text(msg(update, "btn_enhance")).callbackData("IMG_ENHANCE").build()));
        }
        markupBuilder.keyboardRow(Collections.singletonList(
                InlineKeyboardButton.builder().text(msg(update, "btn_resize")).callbackData("IMG_RESIZE").build()));
        if (Config.FEATURE_REMOVE_BG) {
            markupBuilder.keyboardRow(Collections.singletonList(
                    InlineKeyboardButton.builder().text(msg(update, "btn_remove_bg")).callbackData("IMG_REMOVE_BG").build()));
            // Стікер теж потребує rembg
            markupBuilder.keyboardRow(Collections.singletonList(
                    InlineKeyboardButton.builder().text(msg(update, "btn_sticker")).callbackData("IMG_STICKER").build()));
        }
        InlineKeyboardMarkup markup = markupBuilder.build();

        sendLongMessageWithMarkup(chatId, msg(update, "photo_menu"), markup);
    }

    // --- Логіка покращення якості ---
    private void processImageEnhance(long chatId, String callbackId, Update update, Integer menuMessageId) {
        if (!currentPhotoMap.containsKey(chatId)) {
            sendLongMessage(chatId, msg(update, "photo_expired"), null);
            deleteMessage(chatId, menuMessageId);
            return;
        }

        String fileId = currentPhotoMap.get(chatId);
        answerCallback(callbackId, msg(update, "ai_toast")); // "Working..."

        // Відправляємо "Enhancing..." і запам'ятовуємо ID цього повідомлення
        Integer statusMsgId = null;
        try {
            var sent = execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(msg(update, "ai_processing"))
                    .build());
            statusMsgId = sent.getMessageId();
        } catch (TelegramApiException e) { e.printStackTrace(); }

        final Integer finalStatusMsgId = statusMsgId;

        new Thread(() -> {
            try {
                File downloadedFile = downloadPhotoByFileId(fileId);
                if (downloadedFile == null) return;

                File resultFile = new File(downloadsDir, "enhanced_" + UUID.randomUUID() + ".jpg");

                // Виклик Real-ESRGAN
                ImageUtils.enhanceImage(downloadedFile, resultFile);

                if (resultFile.exists()) {
                    execute(SendDocument.builder()
                            .chatId(String.valueOf(chatId))
                            .document(new InputFile(resultFile))
                            .caption(msg(update, "ai_caption"))
                            .build());

                    downloadedFile.delete();
                    resultFile.delete();

                    // --- ЧИСТИМО ЧАТ ---
                    deleteMessage(chatId, menuMessageId);       // Видаляємо меню
                    deleteMessage(chatId, finalStatusMsgId);    // Видаляємо "Please wait"
                }
            } catch (Exception e) {
                e.printStackTrace();
                sendLongMessage(chatId, String.format(msg(update, "ai_error"), e.getMessage()), null);
                deleteMessage(chatId, finalStatusMsgId);
            }
        }).start();
    }

    // --- Допоміжний метод: Відправка повідомлення з кнопками ---
    private void sendLongMessageWithMarkup(long chatId, String text, InlineKeyboardMarkup markup) {
        SendMessage msg = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .text(text)
                .replyMarkup(markup)
                .build();
        try { execute(msg); } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void handleMessage(Update update) {
        if (!update.getMessage().hasText()) return; // Запобіжник на випадок порожнього тексту

        String text = update.getMessage().getText().trim();
        long chatId = update.getMessage().getChatId();
        long userId = update.getMessage().getFrom().getId();

        // Отримуємо дані про топік (гілку), якщо вони є
        Integer messageThreadId = update.getMessage().getMessageThreadId();
        Boolean isTopicMessage = update.getMessage().getIsTopicMessage();

        // ==========================================
        // 1. БЛОК БАЗОВИХ КОМАНД
        // ==========================================
        if (text.startsWith("/start")) {
            String[] parts = text.split("\\s+");
            if (parts.length > 1 && parts[1].equals("my_secret_archive")) {
                File zipFile = new File(downloadsDir, "Transator.zip");
                if (zipFile.exists()) {
                    sendLongMessage(chatId, "🎁 Here is your archive:");
                    sendFile(chatId, zipFile);
                } else {
                    sendLongMessage(chatId, "❌ Вибачте, архів зараз недоступний (файл не знайдено).");
                }
                return;
            }
            sendLongMessage(chatId, msg(update, "start"), "Markdown");
            return;
        }

        if (text.equals("/post_promo") && Config.isAdmin(userId)) {
            sendPromoPostToChannel();
            sendLongMessage(chatId, "Пост успішно відправлено в канал!");
            return;
        }

        if (text.equals("/join_thread") && Config.isAdmin(userId)) {
            if (messageThreadId != null && Boolean.TRUE.equals(isTopicMessage)) {
                activeGameThreads.put(chatId, messageThreadId);
                sendThreadMessage(chatId, messageThreadId, "✅ Бот успішно прив'язаний до цієї гілки! Ігровий режим активовано.");
            } else {
                sendLongMessage(chatId, "⚠️ Цю команду потрібно викликати безпосередньо всередині створеної гілки (топіку) в супергрупі.");
            }
            return;
        }

        if (text.startsWith("/imagine")) {
            if (!Config.FEATURE_IMAGINE) {
                sendLongMessage(chatId, "🛠 Генерація зображень тимчасово недоступна.");
                return;
            }
            String prompt = InputValidator.sanitizePrompt(text.replaceFirst("/imagine", ""));
            if (prompt != null) {
                processGenerateImage(chatId, prompt, update);
            } else {
                sendLongMessage(chatId, "⚠️ Будь ласка, додайте опис після команди.\nНаприклад: `/imagine кіт у космосі`");
            }
            return;
        }

        // ==========================================
// 2. БЛОК МАФІЇ (СТВОРЕННЯ ГРИ)
// ==========================================
        if (text.equals("/mafia")) {
            if (messageThreadId == null || !Boolean.TRUE.equals(isTopicMessage)) {
                sendLongMessage(chatId, "❌ Гру можна запустити тільки в ігровій гілці!");
                return;
            }

            // ПЕРЕВІРКА: чи прив'язана ця гілка до ігор (тобто чи ти її перед цим додав)
            if (!activeGameThreads.containsKey(chatId) || !activeGameThreads.get(chatId).equals(messageThreadId)) {
                sendLongMessage(chatId, "⚠️ Ця гілка не налаштована для гри в мафію. Зверніться до адміністратора бота.");
                return;
            }

            String gameKey = getGameKey(chatId, messageThreadId);
            if (activeMafiaGames.containsKey(gameKey)) {
                sendThreadMessage(chatId, messageThreadId, "⚠️ Гра в цій гілці вже створена!");
                return;
            }

            MafiaSession session = new MafiaSession(chatId, messageThreadId);
            activeMafiaGames.put(gameKey, session);

            session.setTimeLeft(60); // 60 секунд на реєстрацію

            InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                    .keyboardRow(Collections.singletonList(
                            InlineKeyboardButton.builder().text("✋ Приєднатися (0)").callbackData("MAFIA_JOIN_" + messageThreadId).build()
                    ))
                    .build();

            SendMessage msg = SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .messageThreadId(messageThreadId)
                    .text(String.format("🕵️‍♂️ *Гра МАФІЯ розпочинається!*\n\n⏳ *До початку:* %d сек.\n\n👥 *Гравці (0):*", session.getTimeLeft()))
                    .parseMode("Markdown")
                    .replyMarkup(markup)
                    .build();

            try {
                var sentMsg = execute(msg);
                session.setRegistrationMessageId(sentMsg.getMessageId());

                // --- ЗАПУСК ТАЙМЕРА (КОЖНУ СЕКУНДУ) ---
                ScheduledFuture<?> timer = scheduler.scheduleAtFixedRate(() -> {
                    session.setTimeLeft(session.getTimeLeft() - 1);

                    if (session.getTimeLeft() <= 0) {
                        session.stopTimer();

                        if (session.getPlayers().size() < 1) {
                            sendThreadMessage(chatId, messageThreadId, "🛑 Гра скасована: недостатньо гравців.");
                            activeMafiaGames.remove(gameKey);
                        } else {
                            startMafiaGame(chatId, messageThreadId, gameKey, session);
                        }
                    } else {
                        updateRegistrationMessage(chatId, session);
                    }
                }, 1, 1, TimeUnit.SECONDS);

                session.setCurrentTimer(timer);

            } catch (TelegramApiException e) { e.printStackTrace(); }

            return;
        }

        // ==========================================
        // 3. ЩИТ ДЛЯ ІГРОВОЇ ГІЛКИ (ПІД ЧАС ГРИ)
        // ==========================================
        if (messageThreadId != null) {
            String gameKey = getGameKey(chatId, messageThreadId);
            if (activeMafiaGames.containsKey(gameKey)) {
                MafiaSession session = activeMafiaGames.get(gameKey);

                // Якщо гра активна
                if (session.getPhase() != GamePhase.FINISHED) {

                    if (text.equals("/stop_mafia") && Config.isAdmin(userId)) {
                        activeMafiaGames.remove(gameKey);
                        sendThreadMessage(chatId, messageThreadId, "🛑 Гра примусово зупинена. Тепер тут знову можна качати музику.");
                        return;
                    }

                    // ТУТ БУДЕ ЛОГІКА ДЕННОГО СПІЛКУВАННЯ ТА ГОЛОСУВАННЯ

                    // Блокуємо перехід до YouTube/TikTok
                    return;
                }
            }
        }

        // ==========================================
        // 4. БЛОК ЗАВАНТАЖЕННЯ МЕДІА ТА YOUTUBE
        // (Виконується ТІЛЬКИ якщо ми не в грі і це не команда)
        // ==========================================
        try {
            // Беремо лише перевірене http(s)-посилання з тексту, а не весь текст:
            // інакше повідомлення на кшталт "--exec=... tiktok.com" пішло б у yt-dlp як опція.
            String url = InputValidator.extractUrl(text);
            if (url != null && InputValidator.hostMatches(url, "tiktok.com"))
                new Thread(() -> startDownload(chatId, url, "mp4", update, false)).start();
            else if (url != null && InputValidator.hostMatches(url, "instagram.com", "instagr.am"))
                new Thread(() -> startDownload(chatId, url, "mp4", update, false)).start();
            else if (url != null && InputValidator.hostMatches(url, "twitter.com", "x.com")) {
                if (url.matches(".*\\.(jpg|jpeg|png|gif|webp)(\\?.*)?$")) sendLongMessage(chatId, msg(update, "twitter_image"));
                else new Thread(() -> startDownload(chatId, url, "mp4", update, true)).start();
            } else if (url != null && InputValidator.hostMatches(url, "reddit.com", "redd.it"))
                new Thread(() -> startDownload(chatId, url, "mp4", update, false)).start();
            else if (url != null && InputValidator.hostMatches(url, "pinterest.com", "pin.it"))
                new Thread(() -> startDownload(chatId, url, "mp4", update, false)).start();
            else
                handleYouTubeSearch(update, text, chatId);
        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, msg(update, "tiktok_error"));
        }
    }

    private void sendThreadMessage(long chatId, Integer messageThreadId, String text) {
        SendMessage msg = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .messageThreadId(messageThreadId) // Ключовий параметр для гілок!
                .text(text)
                .build();
        try {
            execute(msg);
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }

    private void sendPromoPostToChannel() {
        // 1. Формуємо посилання (Deep Link)
        // start=my_secret_archive має співпадати з тим, що ми перевіряємо в handleMessage
        String deepLink = "https://t.me/" + getBotUsername() + "?start=my_secret_archive";

        // 2. Створюємо кнопку
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder()
                                .text("📥 Завантажити архів")
                                .url(deepLink) // Важливо: тип url, а не callbackData
                                .build()
                ))
                .build();

        // 3. Відправляємо повідомлення в канал
        SendMessage msg = SendMessage.builder()
                .chatId(CHANNEL_ID) // Беремо ID каналу з ваших констант
                .text("Download 👇")
                .parseMode("Markdown")
                .replyMarkup(markup)
                .build();

        try {
            execute(msg);
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }

    private void processGenerateImage(long chatId, String prompt, Update update) {
        sendLongMessage(chatId, msg(update, "gen_start")); // "Починаю малювати..."

        new Thread(() -> {
            try {
                // Файл куди збережемо
                File resultFile = new File(downloadsDir, "gen_" + UUID.randomUUID() + ".png");

                // Шляхи з конфігу: PYTHON_PATH, GEN_SCRIPT_PATH
                String pythonPath = Config.PYTHON_PATH;
                String scriptPath = Config.GEN_SCRIPT_PATH;

                ProcessBuilder pb = new ProcessBuilder(
                        pythonPath,
                        scriptPath,
                        prompt,                      // Аргумент 1: Текст
                        resultFile.getAbsolutePath() // Аргумент 2: Шлях для збереження
                );

                pb.redirectErrorStream(true); // Щоб бачити помилки
                Process process = pb.start();

                // Читаємо логи (щоб бачити прогрес в консолі IDEA)
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        System.out.println("AI_LOG: " + line);
                    }
                }

                int exitCode = process.waitFor();

                if (exitCode == 0 && resultFile.exists()) {
                    execute(SendDocument.builder()
                            .chatId(String.valueOf(chatId))
                            .document(new InputFile(resultFile))
                            .caption(msg(update, "gen_done") + "\nPrompt: " + prompt)
                            .build());

                    resultFile.delete();
                } else {
                    sendLongMessage(chatId, msg(update, "gen_error") + " (Code: " + exitCode + ")");
                }

            } catch (Exception e) {
                e.printStackTrace();
                sendLongMessage(chatId, "❌ Java Error: " + e.getMessage());
            }
        }).start();
    }

    private void handleYouTubeSearch(Update update, String query, long chatId) {
        List<DownloaderAPI.YouTubeSong> results = DownloaderAPI.searchYouTube(query);
        if (results.isEmpty()) sendLongMessage(chatId, msg(update, "youtube_not_found"));
        else if (results.size() <= 2) {
            youtubeMap.put(chatId, results);
            new Thread(() -> startYouTubeDownload(chatId, results.get(0), update)).start();
        } else {
            youtubeMap.put(chatId, results);
            sendYouTubeMenu(chatId, results, update);
        }
    }

    private void handleCallback(CallbackQuery callbackQuery) {
        long chatId = callbackQuery.getMessage().getChatId();
        Integer messageId = callbackQuery.getMessage().getMessageId();
        String data = callbackQuery.getData();
        String callbackId = callbackQuery.getId(); // Потрібен ID для відповіді

        Update update = new Update();
        update.setMessage(callbackQuery.getMessage());

        if (data.equals("CHECK_SUBSCRIPTION")) {
            if (isUserSubscribed(callbackQuery.getFrom().getId())) {
                // 1. Показуємо спливаюче повідомлення "Дякую!"
                answerCallback(callbackId, msg(update, "sub_thanks"));

                // 2. Видаляємо повідомлення з проханням підписатися (щоб не смітити в чаті)
                deleteMessage(chatId, messageId);

                // 3. ВІДПРАВЛЯЄМО ПОВІДОМЛЕННЯ START (Ось виправлення)
                // Ми просто беремо текст для "start" і відправляємо його
                sendLongMessage(chatId, msg(update, "start"), "Markdown");

            } else {
                // Якщо досі не підписаний - сваримось
                answerCallback(callbackId, msg(update, "sub_fail"));
            }
            return;
        }
        // ------------------------------------------
        update.setMessage(callbackQuery.getMessage());

        // 1. Обробка кнопок зображень
        if (data.equals("IMG_ENHANCE")) {
            if (!Config.FEATURE_UPSCALE) { answerCallback(callbackQuery.getId(), msg(update, "coming_soon")); return; }
            processImageEnhance(chatId, callbackQuery.getId(), update, messageId);
            return;
        }
        else if (data.equals("IMG_REMOVE_BG")) {
            if (!Config.FEATURE_REMOVE_BG) { answerCallback(callbackQuery.getId(), msg(update, "coming_soon")); return; }
            processRemoveBackground(chatId, callbackQuery.getId(), update, messageId);
            return;
        }
        else if (data.equals("IMG_RESIZE")) {
            answerCallback(callbackQuery.getId(), msg(update, "coming_soon"));
            return;
        }
        else if (data.equals("IMG_STICKER")) {
            if (!Config.FEATURE_REMOVE_BG) { answerCallback(callbackQuery.getId(), msg(update, "coming_soon")); return; }
            processCreateSticker(chatId, callbackQuery.getId(), update, messageId);
            return;
        }

        // 2. Перевірка на застарілі дані (для музики)
        if (data != null && (data.startsWith("PAGE_") || data.startsWith("SONG_"))) {
            if (!youtubeMap.containsKey(chatId)) {
                answerCallback(callbackQuery.getId(), msg(update, "callback_expired"));
                deleteMessage(chatId, messageId);
                return;
            }

            if (data.startsWith("PAGE_")) handlePagination(callbackQuery, data, update);
            else if (data.startsWith("SONG_")) handleSongSelection(callbackQuery, data, update);

            return;
        }

        // 3. Музика
        if (data.startsWith("PAGE_")) handlePagination(callbackQuery, data, update);
        else if (data.startsWith("SONG_")) handleSongSelection(callbackQuery, data, update);

        if (data.startsWith("MAFIA_JOIN_")) {
            int threadId = Integer.parseInt(data.replace("MAFIA_JOIN_", ""));
            String gameKey = getGameKey(chatId, threadId);

            MafiaSession session = activeMafiaGames.get(gameKey);
            if (session == null || session.getPhase() != GamePhase.REGISTRATION) {
                answerCallback(callbackId, "❌ Реєстрація вже закрита або гри не існує.");
                return;
            }

            long joinerId = callbackQuery.getFrom().getId();
            String joinerName = callbackQuery.getFrom().getFirstName();

            if (session.hasPlayer(joinerId)) {
                answerCallback(callbackId, "⚠️ Ви вже в грі!");
                return;
            }

            // --- ПЕРЕВІРКА ПІДПИСКИ ТА ЛС ---
            boolean isSubscribed = isUserSubscribed(joinerId);
            boolean canDM = true;
            try {
                execute(org.telegram.telegrambots.meta.api.methods.send.SendChatAction.builder()
                        .chatId(String.valueOf(joinerId))
                        .action("typing")
                        .build());
            } catch (TelegramApiException e) {
                canDM = false;
            }

            if (!isSubscribed || !canDM) {
                String deepLink = "https://t.me/" + getBotUsername() + "?start=auth_" + chatId + "_" + threadId;

                InlineKeyboardMarkup authMarkup = InlineKeyboardMarkup.builder()
                        .keyboardRow(Collections.singletonList(
                                InlineKeyboardButton.builder().text("🤖 Авторизація").url(deepLink).build()
                        )).build();

                SendMessage authMsg = SendMessage.builder()
                        .chatId(String.valueOf(chatId))
                        .messageThreadId(threadId)
                        .text("⚠️ [" + joinerName + "](tg://user?id=" + joinerId + "), для участі потрібно підписатися на канал та запустити бота!")
                        .parseMode("Markdown")
                        .replyMarkup(authMarkup)
                        .build();

                try {
                    var sentAuthMsg = execute(authMsg);
                    new Thread(() -> {
                        try { Thread.sleep(15000); deleteMessage(chatId, sentAuthMsg.getMessageId()); } catch (Exception ignored) {}
                    }).start();
                } catch (Exception ignored) {}

                answerCallback(callbackId, "⚠️ Потрібна авторизація (див. повідомлення в чаті)");
                return;
            }

            // Якщо все ок - додаємо гравця в гру
            session.addPlayer(new MafiaPlayer(joinerId, joinerName));
            answerCallback(callbackId, "✅ Ви приєдналися до гри!");

            // Оновлюємо повідомлення в гілці (працює і з таймером, і зі списком)
            updateRegistrationMessage(chatId, session);

            return;
        }

        if (data.startsWith("MAFIA_START_")) {
            int threadId = Integer.parseInt(data.replace("MAFIA_START_", ""));
            String gameKey = getGameKey(chatId, threadId);

            MafiaSession session = activeMafiaGames.get(gameKey);
            if (session == null || session.getPhase() != GamePhase.REGISTRATION) {
                answerCallback(callbackId, "❌ Гра не знайдена або вже почалася.");
                return;
            }

            // Перевіряємо кількість гравців (наприклад, 1 для тесту, але в реальності треба хоча б 4)
            if (session.getPlayers().isEmpty()) {
                answerCallback(callbackId, "⚠️ Немає гравців для старту!");
                return;
            }

            // 1. Змінюємо фазу гри на НІЧ
            session.setPhase(GamePhase.NIGHT);

            List<MafiaPlayer> players = session.getPlayers();
            Collections.shuffle(players); // Перемішуємо гравців для випадкових ролей

            // 2. Роздаємо ролі (проста тестова логіка)
            if (players.size() >= 1) players.get(0).setRole(MafiaRole.MAFIA);
            if (players.size() >= 2) players.get(1).setRole(MafiaRole.DOCTOR);
            if (players.size() >= 3) players.get(2).setRole(MafiaRole.DETECTIVE);
            for (int i = 3; i < players.size(); i++) {
                players.get(i).setRole(MafiaRole.CIVILIAN);
            }

            // 3. Оновлюємо повідомлення в гілці (пишемо, що гра почалась)
            try {
                execute(EditMessageText.builder()
                        .chatId(String.valueOf(chatId))
                        .messageId(session.getRegistrationMessageId())
                        .text("🕵️‍♂️ *Гра МАФІЯ почалася!*\n\nУсім гравцям надіслано їхні ролі в особисті повідомлення (ЛС).\n\n🌃 *Настала ніч.* Місто засинає...")
                        .parseMode("Markdown")
                        .build());
            } catch (TelegramApiException e) { e.printStackTrace(); }

            // 4. ВІДПРАВЛЯЄМО РОЛІ В ЛС КОЖНОМУ ГРАВЦЮ!
            for (MafiaPlayer player : players) {
                // Запам'ятовуємо, в якій грі бере участь юзер
                playerActiveGames.put(player.getUserId(), gameKey);

                SendMessage roleMsg = SendMessage.builder()
                        // ВАЖЛИВО: Пишемо на userId, щоб повідомлення прийшло в ЛС!
                        .chatId(String.valueOf(player.getUserId()))
                        .text("🎭 Ваша роль у цій грі: *" + player.getRole().getEmojiName() + "*\n\nОчікуйте інструкцій. Нікому не кажіть свою роль!")
                        .parseMode("Markdown")
                        .build();

                try {
                    execute(roleMsg);
                } catch (TelegramApiException e) {
                    // Якщо юзер ніколи не натискав /start у бота, бот не має права йому писати в ЛС.
                    sendThreadMessage(chatId, threadId, "⚠️ Увага! Я не зміг надіслати роль гравцю " + player.getName() + ", бо він не запустив мене в особистих повідомленнях!");
                }
            }

            answerCallback(callbackId, "✅ Ролі успішно розіслані в ЛС!");
            return;
        }
    }

    private void processCreateSticker(long chatId, String callbackId, Update update, Integer menuMessageId) {
        if (!currentPhotoMap.containsKey(chatId)) {
            sendLongMessage(chatId, msg(update, "photo_expired"), null);
            deleteMessage(chatId, menuMessageId);
            return;
        }

        String fileId = currentPhotoMap.get(chatId);
        answerCallback(callbackId, msg(update, "ai_toast"));

        Integer statusMsgId = null;
        try {
            var sent = execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(String.format(msg(update, "sticker_processing"), "0%"))
                    .build());
            statusMsgId = sent.getMessageId();
        } catch (TelegramApiException e) { e.printStackTrace(); return; }

        final Integer finalStatusMsgId = statusMsgId;

        new Thread(() -> {
            try {
                // 1. Скачуємо оригінал
                File downloadedFile = downloadPhotoByFileId(fileId);
                if (downloadedFile == null) return;

                // Файли: проміжний (без фону) і фінальний (стікер)
                File noBgFile = new File(downloadsDir, "temp_nobg_" + UUID.randomUUID() + ".png");
                File stickerFile = new File(downloadsDir, "sticker_" + UUID.randomUUID() + ".webp");

                // Оновлюємо статус
                updateStatus(chatId, finalStatusMsgId, String.format(msg(update, "sticker_processing"), "30% (Removing BG...)"));

                // 2. ВИДАЛЕННЯ ФОНУ (rembg)
                String rembgCmd = Config.REMBG_PATH;

                ProcessBuilder pbRembg = new ProcessBuilder(rembgCmd, "i", downloadedFile.getAbsolutePath(), noBgFile.getAbsolutePath());
                Process pRembg = pbRembg.start();
                pRembg.waitFor();

                if (!noBgFile.exists()) {
                    sendLongMessage(chatId, "❌ Error removing background for sticker.");
                    deleteMessage(chatId, finalStatusMsgId);
                    return;
                }

                updateStatus(chatId, finalStatusMsgId, String.format(msg(update, "sticker_processing"), "70% (Converting...)"));

                // 3. КОНВЕРТАЦІЯ В STICKER (FFmpeg)
                // Вимога Telegram: одна сторона 512px, інша <= 512px, формат WebP
                ProcessBuilder pbFfmpeg = new ProcessBuilder(
                        DownloaderAPI.FFMPEG_PATH, // Беремо шлях з твого класу DownloaderAPI
                        "-i", noBgFile.getAbsolutePath(),
                        "-vf", "scale='if(gt(iw,ih),512,-1)':'if(gt(iw,ih),-1,512)'", // Магія масштабування
                        "-c:v", "libwebp",
                        "-quality", "75",
                        "-compression_level", "6",
                        "-loop", "0",
                        stickerFile.getAbsolutePath()
                );

                // Логування помилок FFmpeg, якщо щось піде не так
                pbFfmpeg.redirectErrorStream(true);
                Process pFfmpeg = pbFfmpeg.start();
                pFfmpeg.waitFor();

                // 4. ВІДПРАВКА
                if (stickerFile.exists()) {
                    updateStatus(chatId, finalStatusMsgId, String.format(msg(update, "sticker_processing"), "100%"));

                    // Використовуємо SendSticker!
                    execute(SendSticker.builder()
                            .chatId(String.valueOf(chatId))
                            .sticker(new InputFile(stickerFile))
                            .build());

                    // Чистимо
                    downloadedFile.delete();
                    noBgFile.delete();
                    stickerFile.delete();
                    deleteMessage(chatId, menuMessageId);
                    deleteMessage(chatId, finalStatusMsgId);
                } else {
                    sendLongMessage(chatId, "❌ Error creating webp file.");
                    deleteMessage(chatId, finalStatusMsgId);
                }

            } catch (Exception e) {
                e.printStackTrace();
                sendLongMessage(chatId, "❌ Error: " + e.getMessage());
                deleteMessage(chatId, finalStatusMsgId);
            }
        }).start();
    }

    // Допоміжний метод для оновлення статусу, щоб не дублювати try-catch
    private void updateStatus(long chatId, int messageId, String text) {
        try {
            execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(messageId)
                    .text(text)
                    .build());
        } catch (Exception e) { /* ігноруємо */ }
    }

    private void processRemoveBackground(long chatId, String callbackId, Update update, Integer menuMessageId) {
        if (!currentPhotoMap.containsKey(chatId)) {
            sendLongMessage(chatId, msg(update, "photo_expired"), null);
            deleteMessage(chatId, menuMessageId);
            return;
        }

        String fileId = currentPhotoMap.get(chatId);
        answerCallback(callbackId, msg(update, "ai_toast"));

        Integer statusMsgId = null;
        try {
            var sent = execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(String.format(msg(update, "bg_processing"), "[░░░░░░░░░░] 0%"))
                    .build());
            statusMsgId = sent.getMessageId();
        } catch (TelegramApiException e) { e.printStackTrace(); return; }

        final Integer finalStatusMsgId = statusMsgId;

        new Thread(() -> {
            java.util.concurrent.atomic.AtomicBoolean isProcessing = new java.util.concurrent.atomic.AtomicBoolean(true);

            // --- ПОТІК АНІМАЦІЇ ---
            Thread progressThread = new Thread(() -> {
                int percent = 0;
                while (isProcessing.get() && percent < 90) { // Стопаємо на 90%
                    try {
                        Thread.sleep(1000); // Повільніше (раз в секунду)
                        percent += 5;
                        int filledLength = percent / 10;
                        String bar = "█".repeat(filledLength) + "░".repeat(10 - filledLength);
                        try {
                            execute(EditMessageText.builder()
                                    .chatId(String.valueOf(chatId))
                                    .messageId(finalStatusMsgId)
                                    .text(String.format(msg(update, "bg_processing"), "[" + bar + "] " + percent + "%"))
                                    .build());
                        } catch (Exception e) {}
                    } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
            });
            progressThread.start();

            // --- ОСНОВНА ОБРОБКА ---
            try {
                File downloadedFile = downloadPhotoByFileId(fileId);
                if (downloadedFile == null) { isProcessing.set(false); return; }

                File resultFile = new File(downloadsDir, "nobg_" + UUID.randomUUID() + ".png");

                // Шлях з конфігу (REMBG_PATH): ім'я в PATH або повний шлях до exe
                String command = Config.REMBG_PATH;

                ProcessBuilder pb = new ProcessBuilder(
                        command, "i",
                        downloadedFile.getAbsolutePath(),
                        resultFile.getAbsolutePath()
                );

                // Об'єднуємо потоки помилок, щоб ми їх бачили
                pb.redirectErrorStream(true);

                Process process = pb.start();

                // Читаємо вивід (логи) програми, щоб зловити помилку
                StringBuilder outputLog = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        outputLog.append(line).append("\n");
                        System.out.println("REMBG LOG: " + line); // Виводимо в консоль IDEA
                    }
                }

                int exitCode = process.waitFor();
                isProcessing.set(false); // Зупиняємо анімацію

                if (exitCode == 0 && resultFile.exists()) {
                    // 100%
                    try {
                        execute(EditMessageText.builder().chatId(String.valueOf(chatId)).messageId(finalStatusMsgId)
                                .text(String.format(msg(update, "bg_processing"), "[██████████] 100%")).build());
                    } catch (Exception e) {}

                    execute(SendDocument.builder()
                            .chatId(String.valueOf(chatId))
                            .document(new InputFile(resultFile))
                            .caption(msg(update, "bg_caption"))
                            .build());

                    downloadedFile.delete();
                    resultFile.delete();
                    deleteMessage(chatId, menuMessageId);
                    deleteMessage(chatId, finalStatusMsgId);
                } else {
                    // ВІДПРАВЛЯЄМО ЛОГ ПОМИЛКИ В ЧАТ
                    String errorMsg = outputLog.toString();
                    if (errorMsg.length() > 300) errorMsg = errorMsg.substring(0, 300) + "..."; // Обрізаємо якщо довга

                    sendLongMessage(chatId, "❌ Error (Code " + exitCode + "):\n" + errorMsg);
                    deleteMessage(chatId, finalStatusMsgId);
                }

            } catch (Exception e) {
                isProcessing.set(false);
                e.printStackTrace();
                sendLongMessage(chatId, "❌ Java Error: " + e.getMessage());
                deleteMessage(chatId, finalStatusMsgId);
            }
        }).start();
    }

    private void handlePagination(CallbackQuery callbackQuery, String data, Update update) {
        long chatId = callbackQuery.getMessage().getChatId();
        int page = Integer.parseInt(data.substring(5));
        pageMap.put(chatId, page);

        List<DownloaderAPI.YouTubeSong> results = youtubeMap.get(chatId);
        int fromIndex = page * PAGE_SIZE;
        int toIndex = Math.min(fromIndex + PAGE_SIZE, results.size());
        List<DownloaderAPI.YouTubeSong> pageResults = results.subList(fromIndex, toIndex);

        List<List<InlineKeyboardButton>> rows = pageResults.stream()
                .map(song -> Collections.singletonList(
                        InlineKeyboardButton.builder()
                                .text("🎵 " + cleanTitle(song.title) + "\n👤 " + cleanTitle(song.author))
                                .callbackData("SONG_" + song.videoId)
                                .build()))
                .collect(Collectors.toList());

        List<InlineKeyboardButton> navRow = new ArrayList<>();
        if (page > 0) navRow.add(InlineKeyboardButton.builder().text("⬅️ Prev").callbackData("PAGE_" + (page - 1)).build());
        if (toIndex < results.size()) navRow.add(InlineKeyboardButton.builder().text("Next ➡️").callbackData("PAGE_" + (page + 1)).build());
        if (!navRow.isEmpty()) rows.add(navRow);

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        markup.setKeyboard(rows);

        try {
            execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(callbackQuery.getMessage().getMessageId())
                    .text(msg(update, "youtube_menu") + " (Page " + (page + 1) + "/" + ((results.size() + PAGE_SIZE - 1) / PAGE_SIZE) + ")")
                    .replyMarkup(markup)
                    .build());
        } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void handleSongSelection(CallbackQuery callbackQuery, String data, Update update) {
        long chatId = callbackQuery.getMessage().getChatId();
        String videoId = data.substring(5);
        DownloaderAPI.YouTubeSong selected = youtubeMap.get(chatId).stream()
                .filter(s -> s.videoId.equals(videoId)).findFirst().orElse(null);
        if (selected == null) { sendLongMessage(chatId, msg(update, "youtube_choice_error")); return; }

        answerCallback(callbackQuery.getId(), msg(update, "callback_downloading"));
        new Thread(() -> startYouTubeDownload(chatId, selected, update)).start();
    }

    private void startDownload(long chatId, String url, String ext, Update update, boolean isTwitter) {
        try {
            File outputFile = new File(downloadsDir, "download_" + UUID.randomUUID() + "." + ext);
            List<String> command = new ArrayList<>();
            command.add(DownloaderAPI.YT_DLP_PATH);
            command.add("-o");
            command.add(outputFile.getAbsolutePath());
            // Відео (mp4 з H.264/AAC, щоб Telegram його програвав), а не лише аудіо.
            // Раніше тут стояв -x mp3: файл ставав *.mp4.mp3 і бот його не знаходив.
            command.add("-f"); command.add("b[vcodec^=h264]/b[vcodec^=avc]/bv*[vcodec^=avc]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b");
            command.add("--merge-output-format"); command.add("mp4");
            command.add("--ffmpeg-location"); command.add(DownloaderAPI.FFMPEG_PATH);
            command.add("--no-playlist");
            command.add("--no-update");
            String safeUrl = InputValidator.validateUrl(url);
            if (safeUrl == null) { sendLongMessage(chatId, msg(update, "tiktok_error")); return; }
            command.add("--"); // everything after this is a URL, never an option
            command.add(safeUrl);
            // stderr у той самий потік: інакше помилки yt-dlp не видно, а повний буфер може підвісити процес
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            sendProgressMessage(chatId, process, update, outputFile);
        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, msg(update, "tiktok_error"));
        }
    }

    private void startYouTubeDownload(long chatId, DownloaderAPI.YouTubeSong song, Update update) {
        try {
            // '%' would be read by yt-dlp as an output-template field, so drop it too
            String safeTitle = cleanTitle(song.title).replaceAll("[\\\\/:*?\"<>|%\\p{Cntrl}]", "");
            String safeAuthor = cleanTitle(song.author).replaceAll("[\\\\/:*?\"<>|%\\p{Cntrl}]", "");
            File outputFile = new File(downloadsDir, safeTitle + " - " + safeAuthor + ".mp3");

            // Переписываем вызов через ProcessBuilder явно, чтобы иметь к нему доступ
            ProcessBuilder pb = new ProcessBuilder(
                    DownloaderAPI.YT_DLP_PATH,
                    // Клієнти YouTube обирає сам yt-dlp: ручні player-client/po-token швидко застарівають
                    "--no-update",
                    "-x", "--audio-format", "mp3",
                    "--embed-thumbnail", "--add-metadata",
                    "--ffmpeg-location", DownloaderAPI.FFMPEG_PATH,
                    "-o", outputFile.getAbsolutePath(),
                    "--",
                    "https://www.youtube.com/watch?v=" + song.videoId
            );

            // ВАЖНАЯ СТРОКА: Объединяем логи ошибок со стандартными логами
            pb.redirectErrorStream(true);

            Process process = pb.start();

            sendProgressMessage(chatId, process, update, outputFile);
        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, msg(update, "youtube_download_error"));
        }
    }

    private void sendProgressMessage(long chatId, Process process, Update update, File outputFile) {
        try {
            SendMessage initialMsg = SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(String.format(msg(update, "downloading"), "0%"))
                    .build();
            var sentMsg = execute(initialMsg);

            String lastPercent = "";
            long lastUpdateTime = 0;
            Pattern p = Pattern.compile("\\[download\\]\\s+([0-9]+\\.?[0-9]*)\\%");

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    // ВАЖНАЯ СТРОКА: Теперь мы видим всё, что делает yt-dlp
                    System.out.println("[YT-DLP LOG] " + line);

                    Matcher m = p.matcher(line);
                    if (m.find()) {
                        String percent = m.group(1).trim();
                        int percentage = (int) Math.floor(Double.parseDouble(percent));
                        if (!percent.equals(lastPercent) && (System.currentTimeMillis() - lastUpdateTime > 1500)) {
                            lastPercent = percent;
                            lastUpdateTime = System.currentTimeMillis();

                            int totalBars = 20;
                            int filledBars = (percentage * totalBars) / 100;
                            String bar = "█".repeat(filledBars) + "░".repeat(totalBars - filledBars);
                            String progressText = String.format(msg(update, "downloading"), "[" + bar + "] " + percentage + "%");

                            execute(EditMessageText.builder()
                                    .chatId(String.valueOf(chatId))
                                    .messageId(sentMsg.getMessageId())
                                    .text(progressText)
                                    .build());
                        }
                    }
                }
            }

            // Получаем финальный код завершения (0 = успех, все остальное = ошибка)
            int exitCode = process.waitFor();
            System.out.println("[YT-DLP LOG] Завершено с кодом: " + exitCode);

            File result = exitCode == 0 ? findDownloadedFile(outputFile) : null;
            if (result != null) {
                sendFile(chatId, result);
            } else {
                sendLongMessage(chatId, msg(update, "youtube_download_error"));
            }
            // Файл уже в Telegram (або завантаження не вдалось): прибираємо його і проміжні файли
            deleteQuietly(result);
            deleteDownloadLeftovers(outputFile);

            execute(new org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage(String.valueOf(chatId), sentMsg.getMessageId()));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    /**
     * yt-dlp may change the extension (merge, audio extraction), e.g. x.mp4 -> x.mp4.mp3 or x.mkv.
     * Returns the expected file, or the finished file with the same base name, or null.
     */
    private File findDownloadedFile(File expected) {
        if (expected.exists()) return expected;
        String name = expected.getName();
        String base = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        File[] candidates = expected.getParentFile().listFiles((dir, n) -> n.startsWith(base)
                && !n.endsWith(".part") && !n.endsWith(".ytdl") && !n.endsWith(".image")
                && !n.endsWith(".webp") && !n.endsWith(".jpg") && !n.endsWith(".png"));
        if (candidates == null || candidates.length == 0) return null;
        File best = candidates[0];
        for (File f : candidates) if (f.length() > best.length()) best = f;
        return best;
    }

    /** Removes the expected output and yt-dlp side files (thumbnail, .part) for this download. */
    private void deleteDownloadLeftovers(File expected) {
        deleteQuietly(expected);
        String name = expected.getName();
        String base = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        for (String suffix : List.of(".part", ".ytdl", ".webp", ".jpg", ".png", ".image", ".webm", ".m4a")) {
            deleteQuietly(new File(expected.getParentFile(), name + suffix));
            deleteQuietly(new File(expected.getParentFile(), base + suffix));
        }
    }

    /** Ліміт Bot API на завантаження файлу ботом (без Local Bot API Server). */
    private static final long TELEGRAM_UPLOAD_LIMIT = 50L * 1024 * 1024;

    /**
     * Надсилає файл з плеєром Telegram: mp4 як відео (з прев'ю і стрімінгом),
     * mp3/m4a як аудіо (назва й виконавець з ID3-тегів), решту як документ.
     * Якщо Telegram не прийняв відео/аудіо, повторює документом.
     */
    private void sendFile(long chatId, File file) {
        if (file.length() > TELEGRAM_UPLOAD_LIMIT) {
            sendLongMessage(chatId, String.format("⚠️ Файл завеликий для Telegram: %.1f МБ (ліміт 50 МБ).",
                    file.length() / 1048576.0));
            return;
        }
        String name = file.getName().toLowerCase(Locale.ROOT);
        try {
            if (name.endsWith(".mp4")) {
                execute(SendVideo.builder()
                        .chatId(String.valueOf(chatId))
                        .video(new InputFile(file))
                        .supportsStreaming(true)
                        .build());
                return;
            }
            if (name.endsWith(".mp3") || name.endsWith(".m4a")) {
                execute(SendAudio.builder()
                        .chatId(String.valueOf(chatId))
                        .audio(new InputFile(file))
                        .build());
                return;
            }
        } catch (TelegramApiException e) {
            System.err.println("Sending as media failed, retrying as document: " + e.getMessage());
        }
        try {
            execute(SendDocument.builder()
                    .chatId(String.valueOf(chatId))
                    .document(new InputFile(file)) // InputFile приймає java.io.File
                    .build());
        } catch (TelegramApiException e) {
            e.printStackTrace();
            sendLongMessage(chatId, msg(null, "file_error"));
        }
    }


    private void sendLongMessage(long chatId, String text) { sendLongMessage(chatId, text, null); }

    private void sendLongMessage(long chatId, String text, String parseMode) {
        int maxLength = 4096;
        for (int i = 0; i < text.length(); i += maxLength) {
            String part = text.substring(i, Math.min(text.length(), i + maxLength));
            SendMessage.SendMessageBuilder builder = SendMessage.builder().chatId(String.valueOf(chatId)).text(part);
            if (parseMode != null) builder.parseMode(parseMode);
            try { execute(builder.build()); } catch (TelegramApiException e) { e.printStackTrace(); }
        }
    }

    private void sendYouTubeMenu(long chatId, List<DownloaderAPI.YouTubeSong> results, Update update) {
        int page = pageMap.getOrDefault(chatId, 0);
        int fromIndex = page * PAGE_SIZE;
        int toIndex = Math.min(fromIndex + PAGE_SIZE, results.size());
        List<DownloaderAPI.YouTubeSong> pageResults = results.subList(fromIndex, toIndex);

        List<List<InlineKeyboardButton>> rows = pageResults.stream()
                .map(song -> Collections.singletonList(
                        InlineKeyboardButton.builder()
                                .text("🎵 " + (song.title.length() > 35 ? song.title.substring(0, 32) + "..." : song.title) + "\n👤 " + song.author)
                                .callbackData("SONG_" + song.videoId)
                                .build()))
                .collect(Collectors.toList());

        List<InlineKeyboardButton> navRow = new ArrayList<>();
        if (page > 0) navRow.add(InlineKeyboardButton.builder().text("⬅️ Prev").callbackData("PAGE_" + (page - 1)).build());
        if (toIndex < results.size()) navRow.add(InlineKeyboardButton.builder().text("Next ➡️").callbackData("PAGE_" + (page + 1)).build());
        if (!navRow.isEmpty()) rows.add(navRow);

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        markup.setKeyboard(rows);

        SendMessage message = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .messageThreadId(update.getMessage().getMessageThreadId())
                .text(msg(update, "youtube_menu") + " (Page " + (page + 1) + "/" + ((results.size() + PAGE_SIZE - 1) / PAGE_SIZE) + ")")
                .replyMarkup(markup)
                .build();
        try { execute(message); } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void answerCallback(String callbackId, String text) {
        try { execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId).text(text).build()); }
        catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private String cleanTitle(String text) {
        if (text == null) return "";
        return text.replaceAll("[\"“”]", "").replaceAll("\\s+", " ").trim();
    }

    // --- ДОПОМІЖНИЙ: Видалення повідомлень (щоб чистити меню) ---
    private void deleteMessage(long chatId, Integer messageId) {
        if (messageId == null) return;
        try {
            execute(new DeleteMessage(String.valueOf(chatId), messageId));
        } catch (TelegramApiException e) {
            // Ігноруємо, якщо повідомлення вже немає
        }
    }

    // --- ДОПОМІЖНИЙ: Скачування фото з Telegram ---
    private java.io.File downloadPhotoByFileId(String fileId) {
        try {
            GetFile getFile = new GetFile();
            getFile.setFileId(fileId);
            org.telegram.telegrambots.meta.api.objects.File fileObj = execute(getFile);

            java.io.File tempFile = new java.io.File(downloadsDir, "input_" + UUID.randomUUID() + ".jpg");
            return downloadFile(fileObj, tempFile);
        } catch (TelegramApiException e) {
            e.printStackTrace();
            return null;
        }
    }

    public static void main(String[] args) {
        try {
            TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
            MediaDownloaderBot bot = new MediaDownloaderBot();
            botsApi.registerBot(bot);

            // 1. Команди для ВСІХ користувачів (BotCommandScopeDefault)
            List<BotCommand> defaultCommands = new ArrayList<>();
            defaultCommands.add(new BotCommand("/start", "Start the bot"));
            if (Config.FEATURE_IMAGINE) defaultCommands.add(new BotCommand("/imagine", "Start generate img"));

            try {
                bot.execute(new SetMyCommands(defaultCommands, new org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeDefault(), null));
            } catch (TelegramApiException e) {
                e.printStackTrace();
            }

            // 2. Спеціальні команди ТІЛЬКИ для адмінів (ADMIN_IDS з конфігу)
            List<BotCommand> adminCommands = new ArrayList<>(defaultCommands);
            // Додаємо секретну команду
            adminCommands.add(new BotCommand("/join_thread", "Приєднати бота до вітки"));

            for (Long adminId : Config.ADMIN_IDS) {
                try {
                    // Використовуємо BotCommandScopeChat, щоб призначити меню конкретному ID
                    bot.execute(new SetMyCommands(adminCommands, new org.telegram.telegrambots.meta.api.objects.commands.scope.BotCommandScopeChat(String.valueOf(adminId)), null));
                } catch (TelegramApiException e) {
                    e.printStackTrace();
                }
            }
            if (Config.ADMIN_IDS.isEmpty()) System.err.println("ADMIN_IDS is empty: admin commands are disabled");

            System.out.println("Bot started ✅");
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }

    private void sendBackToGameButton(long userId, long groupChatId, int groupThreadId) {
        // Формуємо пряме посилання на топік у групі
        String chatIdStr = String.valueOf(groupChatId).replace("-100", "");
        String groupLink = "https://t.me/c/" + chatIdStr + "/" + groupThreadId;

        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("🔙 Повернутися до гри").url(groupLink).build()
                )).build();

        SendMessage msg = SendMessage.builder()
                .chatId(String.valueOf(userId))
                .text("✅ Авторизація успішна! Ви підписані на канал і я можу надсилати вам ролі. \n\nПовертайтеся в гру та тисніть 'Приєднатися' ще раз!")
                .replyMarkup(markup)
                .build();
        try { execute(msg); } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void sendAuthSubscriptionRequest(long userId, long groupChatId, int groupThreadId) {
        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("📢 Підписатися").url(CHANNEL_URL).build()
                ))
                .keyboardRow(Collections.singletonList(
                        // Спеціальний колбек для перевірки під час ігрової авторизації
                        InlineKeyboardButton.builder().text("✅ Я підписався").callbackData("CHECK_AUTH_" + groupChatId + "_" + groupThreadId).build()
                ))
                .build();

        SendMessage msg = SendMessage.builder()
                .chatId(String.valueOf(userId))
                .text("🔒 Для участі в грі необхідно підписатися на наш канал!")
                .replyMarkup(markup)
                .build();
        try { execute(msg); } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void updateRegistrationMessage(long chatId, MafiaSession session) {
        if (session.getRegistrationMessageId() == null) return;

        StringBuilder playersList = new StringBuilder();
        for (int i = 0; i < session.getPlayers().size(); i++) {
            playersList.append(i + 1).append(". ").append(session.getPlayers().get(i).getName()).append("\n");
        }

        InlineKeyboardMarkup markup = InlineKeyboardMarkup.builder()
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("✋ Приєднатися (" + session.getPlayers().size() + ")").callbackData("MAFIA_JOIN_" + session.getThreadId()).build()
                ))
                .keyboardRow(Collections.singletonList(
                        InlineKeyboardButton.builder().text("🚀 Почати гру достроково").callbackData("MAFIA_START_" + session.getThreadId()).build()
                ))
                .build();

        String text = String.format("🕵️‍♂️ *Гра МАФІЯ розпочинається!*\n\n⏳ *До початку:* %d сек.\n\n👥 *Гравці (%d):*\n%s",
                session.getTimeLeft(), session.getPlayers().size(), playersList.toString());

        try {
            execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(session.getRegistrationMessageId())
                    .text(text)
                    .parseMode("Markdown")
                    .replyMarkup(markup)
                    .build());
        } catch (TelegramApiException e) {
            // Ігноруємо помилку, якщо текст повідомлення не змінився з попередньої секунди
        }
    }

    private void startMafiaGame(long chatId, int threadId, String gameKey, MafiaSession session) {
        if (session.getPhase() != GamePhase.REGISTRATION) return;

        // Зупиняємо таймер реєстрації, якщо він ще працював
        session.stopTimer();

        // Змінюємо фазу гри на НІЧ
        session.setPhase(GamePhase.NIGHT);

        List<MafiaPlayer> players = session.getPlayers();

        // --- ПЕРЕМІШУЄМО ЧЕСТНО ЧЕРЕЗ SecureRandom ---
        Collections.shuffle(players, new java.security.SecureRandom());

        // Зберігаємо кількість гравців
        int totalPlayers = players.size();

        // Гнучкий розподіл ролей залежно від кількості гравців:
        // Мафія є завжди (перший у списку)
        players.get(0).setRole(MafiaRole.MAFIA);

        // Якщо гравців 4 або більше — додаємо Лікара
        if (totalPlayers >= 4) {
            players.get(1).setRole(MafiaRole.DOCTOR);
        }

        // Якщо гравців 5 або більше — додаємо Комісара
        if (totalPlayers >= 5) {
            players.get(2).setRole(MafiaRole.DETECTIVE);
        }

        // Усі решта — Мирні жителі
        for (int i = (totalPlayers >= 5 ? 3 : (totalPlayers >= 4 ? 2 : 1)); i < totalPlayers; i++) {
            players.get(i).setRole(MafiaRole.CIVILIAN);
        }

        // Оновлюємо повідомлення в гілці
        try {
            execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(session.getRegistrationMessageId())
                    .text("🕵️‍♂️ *Гра МАФІЯ почалася!*\n\nУсім гравцям надіслано їхні ролі в особисті повідомлення (ЛС).\n\n🌃 *Настала ніч.* Місто засинає...")
                    .parseMode("Markdown")
                    .build());
        } catch (TelegramApiException e) { e.printStackTrace(); }

        // Розкатуємо ролі в ЛС гравцям
        for (MafiaPlayer player : players) {
            playerActiveGames.put(player.getUserId(), gameKey);

            SendMessage roleMsg = SendMessage.builder()
                    .chatId(String.valueOf(player.getUserId()))
                    .text("🎭 Ваша роль у цій грі: *" + player.getRole().getEmojiName() + "*\n\nОчікуйте інструкцій. Нікому не кажіть свою роль!")
                    .parseMode("Markdown")
                    .build();

            try {
                execute(roleMsg);
            } catch (TelegramApiException e) {
                sendThreadMessage(chatId, threadId, "⚠️ Увага! Я не зміг надіслати роль гравцю " + player.getName() + ", бо він не запустив мене в особистих повідомленнях!");
            }
        }
    }
}
