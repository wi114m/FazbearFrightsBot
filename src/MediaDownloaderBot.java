import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.io.*;
import java.net.URL;
import java.util.*;
import java.util.stream.Collectors;

public class MediaDownloaderBot extends TelegramLongPollingBot {

    private final Map<Long, List<DownloaderAPI.YouTubeSong>> youtubeMap = new HashMap<>();
    private final Map<Long, Boolean> chatMode = new HashMap<>();
    private final File downloadsDir = new File("downloads");

    private final Map<String, Map<String, String>> langMessages = new HashMap<>();

    public MediaDownloaderBot() {
        if (!downloadsDir.exists()) downloadsDir.mkdirs();

        Thread cleanupThread = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(30_000);
                    File[] files = downloadsDir.listFiles();
                    if (files != null) {
                        for (File file : files) {
                            if (!file.isDirectory()) file.delete();
                        }
                        System.out.println("Downloads folder cleared ✅");
                    }
                } catch (InterruptedException e) {
                    e.printStackTrace();
                    break;
                }
            }
        });
        cleanupThread.setDaemon(true);
        cleanupThread.start();

        initMessages();
    }

    private void initMessages() {
        // English
        Map<String, String> en = new HashMap<>();
        en.put("start", "*🎉 Welcome to MediaDownloader Bot!* 🎵\n\n" +
                "• Send a TikTok link and I will download it without a watermark!\n" +
                "• Write the name of the song or artist and I’ll find it on YouTube and send it to you!\n" +
                "• Type /chat to start the chat with GPT , or /chat to end the chat!\n\n" +
                "Support: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
        en.put("ai_enabled", "🤖 AI Chat enabled!");
        en.put("ai_disabled", "🛑 AI Chat disabled.");
        en.put("tiktok_wait", "⏳ Downloading TikTok video, please wait...");
        en.put("tiktok_error", "Oops, I have some problems. Please contact @Frusio 🥰");
        en.put("youtube_not_found", "Oops, I can’t find any songs. Maybe you typed something wrong? 🤔");
        en.put("youtube_download_error", "Oops, I had some trouble downloading your song. Please try again 🥰");
        en.put("youtube_choice_error", "Sorry, wrong choice! 😓");
        en.put("youtube_menu", "Choose the song you want to download:");
        en.put("callback_expired", "Sorry, the request has expired. Try searching again ⏰");
        en.put("callback_downloading", "Downloading started...");
        en.put("file_error", "Error sending file ❌");
        en.put("downloading", "⏳ Downloading: %s");
        en.put("twitter_image", "Bro… On Twitter you can already download images 😎");
        langMessages.put("en", en);

        // Ukrainian
        Map<String, String> uk = new HashMap<>();
        uk.put("start", "*🎉 Ласкаво просимо в MediaDownloader Bot!* 🎵\n\n" +
                "• Надішліть посилання TikTok, і я завантажу його без водяного знаку!\n" +
                "• Напишіть назву пісні або виконавця, і я знайду її на YouTube та надішлю!\n" +
                "• Введіть /chat, щоб почати чат з GPT, або /chat для завершення!\n\n" +
                "Підтримка: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
        uk.put("ai_enabled", "🤖 Чат з AI увімкнено!");
        uk.put("ai_disabled", "🛑 Чат з AI вимкнено.");
        uk.put("tiktok_wait", "⏳ Завантаження TikTok відео, будь ласка, зачекайте...");
        uk.put("tiktok_error", "Упс, виникли проблеми. Будь ласка, зв'яжіться з @Frusio 🥰");
        uk.put("youtube_not_found", "Упс, я не можу знайти пісні. Можливо, ви щось неправильно ввели? 🤔");
        uk.put("youtube_download_error", "Упс, виникли проблеми із завантаженням вашої пісні. Спробуйте ще раз 🥰");
        uk.put("youtube_choice_error", "Вибір неправильний! 😓");
        uk.put("youtube_menu", "Оберіть пісню, яку хочете завантажити:");
        uk.put("callback_expired", "Вибір застарів. Спробуйте пошукати ще ⏰");
        uk.put("callback_downloading", "Завантаження розпочато...");
        uk.put("file_error", "Помилка надсилання файлу ❌");
        uk.put("downloading", "⏳ Завантаження: %s");
        uk.put("twitter_image", "Бро… У Твіттері і так можна скачати картинку 😎");
        langMessages.put("uk", uk);

        // Russian
        Map<String, String> ru = new HashMap<>();
        ru.put("start", "*🎉 Добро пожаловать в MediaDownloader Bot!* 🎵\n\n" +
                "• Отправьте ссылку TikTok, и я загружу её без водяного знака!\n" +
                "• Напишите название песни или исполнителя, и я найду её на YouTube и пришлю вам!\n" +
                "• Введите /chat, чтобы начать чат с GPT, или /chat для завершения!\n\n" +
                "Поддержка: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)");
        ru.put("ai_enabled", "🤖 Чат с AI включён!");
        ru.put("ai_disabled", "🛑 Чат с AI отключён.");
        ru.put("tiktok_wait", "⏳ Загрузка TikTok видео, пожалуйста, подождите...");
        ru.put("tiktok_error", "Упс, возникли проблемы. Пожалуйста, свяжитесь с @Frusio 🥰");
        ru.put("youtube_not_found", "Упс, я не могу найти песни. Возможно, вы что-то ввели неправильно? 🤔");
        ru.put("youtube_download_error", "Упс, возникли проблемы с загрузкой вашей песни. Попробуйте ещё раз 🥰");
        ru.put("youtube_choice_error", "Неправильный выбор! 😓");
        ru.put("youtube_menu", "Выберите песню, которую хотите скачать:");
        ru.put("callback_expired", "Запрос устарел. Попробуйте поискать снова ⏰");
        ru.put("callback_downloading", "Загрузка началась...");
        ru.put("file_error", "Ошибка отправки файла ❌");
        ru.put("downloading", "⏳ Загрузка: %s");
        ru.put("twitter_image", "Бро… В Твиттере и так можно скачать картинку 😎");
        langMessages.put("ru", ru);
    }

    private String getLang(Update update) {
        if (update.hasMessage() && update.getMessage().getFrom() != null) {
            String code = update.getMessage().getFrom().getLanguageCode();
            if (code != null) {
                if (code.startsWith("uk")) return "uk";
                if (code.startsWith("ru")) return "ru";
            }
        }
        return "en";
    }

    private String msg(Update update, String key) {
        return langMessages.getOrDefault(getLang(update), langMessages.get("en")).getOrDefault(key, key);
    }

    @Override
    public String getBotUsername() { return "MediaDownloader3310Bot"; }

    @Override
    public String getBotToken() { return "YOUR_BOT_TOKEN"; }

    @Override
    public void onUpdateReceived(Update update) {
        long chatId = update.getMessage() != null ? update.getMessage().getChatId() : -1;

        if (update.hasMessage() && update.getMessage().hasText()) {
            String text = update.getMessage().getText().trim();

            if (text.equals("/start")) {
                sendLongMessage(chatId, msg(update, "start"), "Markdown");
                return;
            }

            if (text.equals("/chat")) {
                chatMode.put(chatId, !chatMode.getOrDefault(chatId, false));
                sendLongMessage(chatId, chatMode.get(chatId) ? msg(update, "ai_enabled") : msg(update, "ai_disabled"));
                return;
            }

            if (chatMode.getOrDefault(chatId, false)) {
                String reply = GroqAPI.askGroq(text, getLang(update));
                sendLongMessage(chatId, reply);
                return;
            }

            handleMessage(update);

        } else if (update.hasCallbackQuery()) {
            handleCallback(update.getCallbackQuery());
        }
    }

    private void handleMessage(Update update) {
        String text = update.getMessage().getText().trim();
        long chatId = update.getMessage().getChatId();

        try {
            if (text.contains("tiktok.com")) {
                new Thread(() -> startDownloadWithProgress(chatId, text, true, update, false)).start();
            }
            else if (text.contains("twitter.com") || text.contains("x.com")) {
                // Якщо це прямий файл зображення
                if (text.endsWith(".jpg") || text.endsWith(".jpeg") || text.endsWith(".png") || text.endsWith(".gif")) {
                    sendLongMessage(chatId, msg(update, "twitter_image"));
                } else {
                    new Thread(() -> startDownloadWithProgress(chatId, text, false, update, true)).start();
                }
            }
            else if (text.contains("reddit.com") || text.contains("redd.it")) {
                // Для Reddit використовуємо окремий метод, який завантажує відео / картинки
                new Thread(() -> startDownloadReddit(chatId, text, update)).start();
            }
            else {
                List<DownloaderAPI.YouTubeSong> results = DownloaderAPI.searchYouTube(text);
                if (results.isEmpty()) {
                    sendLongMessage(chatId, msg(update, "youtube_not_found"));
                } else {
                    youtubeMap.put(chatId, results);
                    sendYouTubeMenu(chatId, results, update);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, msg(update, "tiktok_error"));
        }
    }

    private void startDownloadReddit(long chatId, String url, Update update) {
        try {
            String ext = ".mp4"; // Reddit відео за замовчуванням
            File outputFile = new File(downloadsDir, "reddit_" + UUID.randomUUID() + ext);

            List<String> command = new ArrayList<>();
            command.add(DownloaderAPI.YT_DLP_PATH);
            command.add("-o");
            command.add(outputFile.getAbsolutePath());
            command.add(url);

            ProcessBuilder pb = new ProcessBuilder(command);
            Process process = pb.start();

            sendProgressMessage(chatId, process, update);
            process.waitFor();

            if (outputFile.exists()) sendFile(chatId, outputFile);
            else sendLongMessage(chatId, "❌ Failed to download Reddit content");

        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, "❌ Error downloading Reddit content");
        }
    }

    private void handleCallback(CallbackQuery callbackQuery) {
        long chatId = callbackQuery.getMessage().getChatId();
        String videoId = callbackQuery.getData();
        Update update = new Update();
        update.setMessage(callbackQuery.getMessage());

        if (videoId == null || !youtubeMap.containsKey(chatId)) {
            answerCallback(callbackQuery.getId(), msg(update, "callback_expired"));
            return;
        }

        answerCallback(callbackQuery.getId(), msg(update, "callback_downloading"));

        new Thread(() -> {
            try {
                DownloaderAPI.YouTubeSong selected = youtubeMap.get(chatId).stream()
                        .filter(s -> s.videoId.equals(videoId))
                        .findFirst()
                        .orElse(null);

                if (selected == null) {
                    sendLongMessage(chatId, msg(update, "youtube_choice_error"));
                    return;
                }

                String safeTitle = selected.title.replaceAll("[\\\\/:*?\"<>|]", "");
                String safeAuthor = selected.author.replaceAll("[\\\\/:*?\"<>|]", "");
                File outputFile = new File(downloadsDir, safeTitle + " - " + safeAuthor + ".mp3");

                ProcessBuilder pb = new ProcessBuilder(
                        DownloaderAPI.YT_DLP_PATH,
                        "-x", "--audio-format", "mp3",
                        "--embed-thumbnail",
                        "--add-metadata",
                        "--ffmpeg-location", DownloaderAPI.FFMPEG_PATH,
                        "-o", outputFile.getAbsolutePath(),
                        "https://www.youtube.com/watch?v=" + selected.videoId
                );

                Process process = pb.start();
                sendProgressMessage(chatId, process, update);
                process.waitFor();

                if (outputFile.exists()) sendFile(chatId, outputFile);
                else sendLongMessage(chatId, msg(update, "youtube_download_error"));

                youtubeMap.remove(chatId);

            } catch (Exception e) {
                e.printStackTrace();
                sendLongMessage(chatId, msg(update, "youtube_download_error"));
            }
        }).start();
    }

    private void startDownloadWithProgress(long chatId, String url, boolean isTikTok, Update update) {
        startDownloadWithProgress(chatId, url, isTikTok, update, false);
    }

    private void startDownloadWithProgress(long chatId, String url, boolean isTikTok, Update update, boolean isTwitter) {
        try {
            // Якщо це картинка Twitter — просто відправляємо повідомлення
            if (isTwitter && (url.contains(".jpg") || url.contains(".jpeg") || url.contains(".png") || url.contains(".gif"))) {
                sendLongMessage(chatId, msg(update, "twitter_image"));
                return; // не продовжуємо завантаження
            }

            // Визначаємо тип файлу
            String ext;
            if (isTikTok || isTwitter) {
                ext = ".mp4"; // відео за замовчуванням для TikTok і Twitter відео
            } else {
                ext = ".mp3"; // YouTube аудіо
            }

            File outputFile = new File(downloadsDir, "download_" + UUID.randomUUID() + ext);

            List<String> command = new ArrayList<>();
            command.add(DownloaderAPI.YT_DLP_PATH);
            command.add("-o");
            command.add(outputFile.getAbsolutePath());

            if (!isTikTok && !isTwitter) {
                command.add("-x");
                command.add("--audio-format");
                command.add("mp3");
                command.add("--embed-thumbnail");
                command.add("--add-metadata");
                command.add("--ffmpeg-location");
                command.add(DownloaderAPI.FFMPEG_PATH);
            }

            // Додаємо URL
            command.add(url);

            ProcessBuilder pb = new ProcessBuilder(command);
            Process process = pb.start();

            sendProgressMessage(chatId, process, update);
            process.waitFor();

            if (outputFile.exists()) sendFile(chatId, outputFile);
            else sendLongMessage(chatId, msg(update, isTikTok || isTwitter ? "tiktok_error" : "youtube_download_error"));

        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, msg(update, isTikTok || isTwitter ? "tiktok_error" : "youtube_download_error"));
        }
    }

    private void sendFile(long chatId, File file) {
        try {
            SendDocument doc = new SendDocument(String.valueOf(chatId), new InputFile(file));
            execute(doc);
        } catch (TelegramApiException e) {
            e.printStackTrace();
            sendLongMessage(chatId, "Error sending file ❌");
        }
    }

    private void sendYouTubeMenu(long chatId, List<DownloaderAPI.YouTubeSong> results, Update update) {
        List<List<org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton>> rows = results.stream()
                .map(song -> Collections.singletonList(
                        org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton.builder()
                                .text(song.title.length() > 40 ? song.title.substring(0, 37) + "..." : song.title)
                                .callbackData(song.videoId)
                                .build()))
                .collect(Collectors.toList());

        SendMessage message = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .text(msg(update, "youtube_menu"))
                .replyMarkup(new org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup(rows))
                .build();

        try { execute(message); } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void answerCallback(String callbackId, String text) {
        try { execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId).text(text).build()); }
        catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void sendProgressMessage(long chatId, Process process, Update update) {
        try {
            SendMessage msg = SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(String.format(msg(update, "downloading"), "0%"))
                    .build();

            var sentMsg = execute(msg);
            String lastPercent = "0%";

            BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
            String line;
            while ((line = reader.readLine()) != null) {
                System.out.println(line);
                if (line.contains("%")) {
                    int start = line.indexOf("[download]");
                    int end = line.indexOf('%');
                    if (start >= 0 && end > start) {
                        String percent = line.substring(start + 10, end + 1).trim();
                        if (!percent.equals(lastPercent)) {  // тільки якщо змінився
                            lastPercent = percent;
                            execute(EditMessageText.builder()
                                    .chatId(String.valueOf(chatId))
                                    .messageId(sentMsg.getMessageId())
                                    .text(String.format(msg(update, "downloading"), percent))
                                    .build());
                        }
                    }
                }
            }

            execute(DeleteMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(sentMsg.getMessageId())
                    .build());

        } catch (Exception e) { e.printStackTrace(); }
    }

    private void sendLongMessage(long chatId, String text) { sendLongMessage(chatId, text, null); }

    private void sendLongMessage(long chatId, String text, String parseMode) {
        int maxLength = 4096;
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + maxLength, text.length());
            String part = text.substring(start, end);

            SendMessage.SendMessageBuilder builder = SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(part);

            if (parseMode != null) builder.parseMode(parseMode);

            try { execute(builder.build()); } catch (TelegramApiException e) { e.printStackTrace(); }
            start = end;
        }
    }

    public static void main(String[] args) {
        try {
            TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
            MediaDownloaderBot bot = new MediaDownloaderBot();
            botsApi.registerBot(bot);

            List<BotCommand> commands = new ArrayList<>();
            commands.add(new BotCommand("/start", "Start the bot"));
            commands.add(new BotCommand("/chat", "Toggle AI chat mode"));

            try { bot.execute(new SetMyCommands(commands, null, null)); } catch (TelegramApiException e) { e.printStackTrace(); }

            System.out.println("Bot started ✅");
        } catch (TelegramApiException e) { e.printStackTrace(); }
    }
}

