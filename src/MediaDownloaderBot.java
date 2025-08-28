import org.telegram.telegrambots.bots.TelegramLongPollingBot;
import org.telegram.telegrambots.meta.TelegramBotsApi;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.commands.SetMyCommands;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.commands.BotCommand;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.updatesreceivers.DefaultBotSession;

import java.io.File;
import java.util.*;
import java.util.stream.Collectors;

public class MediaDownloaderBot extends TelegramLongPollingBot {

    private final Map<Long, List<DownloaderAPI.YouTubeSong>> youtubeMap = new HashMap<>();
    private final Map<Long, Boolean> chatMode = new HashMap<>();
    private final File downloadsDir = new File("downloads");

    public MediaDownloaderBot() {
        // Створюємо папку downloads, якщо не існує
        if (!downloadsDir.exists()) downloadsDir.mkdirs();

        // Фоновий потік для очищення папки downloads кожні 30 секунд
        Thread cleanupThread = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(30_000);
                    File[] files = downloadsDir.listFiles();
                    if (files != null && files.length > 0) {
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
    }

    @Override
    public String getBotUsername() {
        return "MediaDownloader3310Bot";
    }

    @Override
    public String getBotToken() {
        String token = System.getenv("TELEGRAM_BOT_TOKEN");
        if (token == null) throw new RuntimeException("Bot token not set!");
        return token;
    }

    @Override
    public void onUpdateReceived(Update update) {
        long chatId = update.getMessage() != null ? update.getMessage().getChatId() : -1;

        if (update.hasMessage() && update.getMessage().hasText()) {
            String text = update.getMessage().getText().trim();

            if (text.equals("/start")) {
                sendStartMessage(chatId);
                return;
            }

            if (text.equals("/chat")) {
                chatMode.put(chatId, !chatMode.getOrDefault(chatId, false));
                sendLongMessage(chatId, chatMode.get(chatId) ? "🤖 AI Chat enabled!" : "🛑 AI Chat disabled.");
                return;
            }

            if (chatMode.getOrDefault(chatId, false)) {
                String reply = GroqAPI.askGroq(text);
                sendLongMessage(chatId, reply);
                return;
            }

            handleMessage(update);

        } else if (update.hasCallbackQuery()) {
            handleCallback(update.getCallbackQuery());
        }
    }

    private void sendStartMessage(long chatId) {
        String startText = "*🎉 Welcome to MediaDownloader Bot!* 🎵\n\n" +
                "What do you have to do?\n" +
                "• Send a TikTok link and I will download it without a watermark!\n" +
                "• Write the name of the song or artist and I’ll find it on YouTube and send it to you!\n" +
                "• Type /chat to start the chat with GPT , or /chat to end the chat!\n\n" +
                "Support: [Support Channel](https://t.me/+eA56FegfsnI1NjAy)";

        sendLongMessage(chatId, startText, "Markdown");
    }

    private void sendLongMessage(long chatId, String text) {
        sendLongMessage(chatId, text, null);
    }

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

            try {
                execute(builder.build());
            } catch (TelegramApiException e) {
                e.printStackTrace();
            }

            start = end;
        }
    }

    private void handleMessage(Update update) {
        String text = update.getMessage().getText().trim();
        long chatId = update.getMessage().getChatId();

        try {
            if (text.contains("tiktok.com")) {
                sendLongMessage(chatId, "⏳ Downloading TikTok video, please wait...");
                String filePath = DownloaderAPI.getTikTokVideo(text);
                if (filePath != null) sendFile(chatId, new File(filePath));
                else sendLongMessage(chatId, "Oops, I have some problems. Please contact @Frusio 🥰");
            } else {
                List<DownloaderAPI.YouTubeSong> results = DownloaderAPI.searchYouTube(text);
                if (results.isEmpty()) sendLongMessage(chatId, "Oops, I can’t find any songs. Maybe you typed something wrong? 🤔");
                else {
                    youtubeMap.put(chatId, results);
                    sendYouTubeMenu(chatId, results);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
            sendLongMessage(chatId, "Oops, I have some problems. Please contact @Frusio 🥰");
        }
    }

    private void handleCallback(CallbackQuery callbackQuery) {
        long chatId = callbackQuery.getMessage().getChatId();
        String videoId = callbackQuery.getData();

        if (videoId == null || !youtubeMap.containsKey(chatId)) {
            answerCallback(callbackQuery.getId(), "Sorry, the request has expired. Try searching again ⏰");
            return;
        }

        answerCallback(callbackQuery.getId(), "Downloading started...");

        new Thread(() -> {
            try {
                DownloaderAPI.YouTubeSong selected = youtubeMap.get(chatId).stream()
                        .filter(s -> s.videoId.equals(videoId))
                        .findFirst()
                        .orElse(null);

                if (selected == null) {
                    sendLongMessage(chatId, "Sorry, wrong choice! 😓");
                    return;
                }

                String filePath = DownloaderAPI.downloadYouTubeAudio(selected);
                if (filePath != null) sendFile(chatId, new File(filePath));
                else sendLongMessage(chatId, "Oops, I had some trouble downloading your song. Please try again 🥰");

                youtubeMap.remove(chatId);

            } catch (Exception e) {
                e.printStackTrace();
                sendLongMessage(chatId, "Oops, an error occurred while downloading. Please try again 🥰");
            }
        }).start();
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

    private void sendYouTubeMenu(long chatId, List<DownloaderAPI.YouTubeSong> results) {
        List<List<org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton>> rows = results.stream()
                .map(song -> Collections.singletonList(
                        org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton.builder()
                                .text(song.title.length() > 40 ? song.title.substring(0, 37) + "..." : song.title)
                                .callbackData(song.videoId)
                                .build()))
                .collect(Collectors.toList());

        SendMessage message = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .text("Choose the song you want to download:")
                .replyMarkup(new org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup(rows))
                .build();

        try { execute(message); } catch (TelegramApiException e) { e.printStackTrace(); }
    }

    private void answerCallback(String callbackId, String text) {
        try { execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId).text(text).build()); }
        catch (TelegramApiException e) { e.printStackTrace(); }
    }

    public static void main(String[] args) {
        try {
            TelegramBotsApi botsApi = new TelegramBotsApi(DefaultBotSession.class);
            MediaDownloaderBot bot = new MediaDownloaderBot();
            botsApi.registerBot(bot);

            List<BotCommand> commands = new ArrayList<>();
            commands.add(new BotCommand("/start", "Start the bot"));
            commands.add(new BotCommand("/chat", "Toggle AI chat mode"));

            try {
                bot.execute(new SetMyCommands(commands, null, null));
            } catch (TelegramApiException e) {
                e.printStackTrace();
            }

            System.out.println("Bot started ✅");
        } catch (TelegramApiException e) {
            e.printStackTrace();
        }
    }
}
