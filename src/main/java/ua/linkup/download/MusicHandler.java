package ua.linkup.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Music search by text: results menu with pages, song selection, mp3 download. */
public class MusicHandler {

    private static final Logger log = LoggerFactory.getLogger(MusicHandler.class);

    private static final int PAGE_SIZE = 5;

    private final Telegram tg;
    private final DownloadService downloads;
    private final Tasks tasks;
    private final Map<Long, List<YouTubeSong>> results = new ConcurrentHashMap<>();
    private final Map<Long, Integer> pages = new ConcurrentHashMap<>();

    private final ua.linkup.core.UserSettings settings;

    public MusicHandler(Telegram tg, DownloadService downloads, Tasks tasks) {
        this(tg, downloads, tasks, null);
    }

    public MusicHandler(Telegram tg, DownloadService downloads, Tasks tasks, ua.linkup.core.UserSettings settings) {
        this.settings = settings;
        this.tg = tg;
        this.downloads = downloads;
        this.tasks = tasks;
    }

    public static String cleanTitle(String text) {
        if (text == null) return "";
        return text.replaceAll("[\"“”]", "").replaceAll("\\s+", " ").trim();
    }

    public void search(String query, long userId, long chatId, Integer threadId, String lang) {
        List<YouTubeSong> found = YouTubeSearch.search(query);
        if (found.isEmpty()) {
            tg.send(chatId, Messages.get(lang, "youtube_not_found"));
        } else if (found.size() <= 2) {
            results.put(chatId, found);
            queueSong(found.get(0), userId, chatId, lang);
        } else {
            results.put(chatId, found);
            sendMenu(chatId, threadId, found, lang);
        }
    }

    /** True if the callback is a music button (PAGE_n / SONG_id); then it is handled here. */
    public boolean handleCallback(CallbackQuery callback, String lang) {
        String data = callback.getData();
        if (data == null || !(data.startsWith("PAGE_") || data.startsWith("SONG_"))) return false;
        long chatId = callback.getMessage().getChatId();

        if (!results.containsKey(chatId)) {
            tg.answerCallback(callback.getId(), Messages.get(lang, "callback_expired"));
            tg.deleteQuietly(chatId, callback.getMessage().getMessageId());
            return true;
        }
        if (data.startsWith("PAGE_")) showPage(callback, Integer.parseInt(data.substring(5)), lang);
        else selectSong(callback, data.substring(5), lang);
        return true;
    }

    private void sendMenu(long chatId, Integer threadId, List<YouTubeSong> found, String lang) {
        int page = pages.getOrDefault(chatId, 0);
        InlineKeyboardMarkup markup = pageMarkup(found, page,
                song -> "🎵 " + (song.title.length() > 35 ? song.title.substring(0, 32) + "..." : song.title) + "\n👤 " + song.author);
        SendMessage message = SendMessage.builder()
                .chatId(String.valueOf(chatId))
                .messageThreadId(threadId)
                .text(pageTitle(found, page, lang))
                .replyMarkup(markup)
                .build();
        try { tg.bot().execute(message); } catch (TelegramApiException e) { log.error("Unexpected error", e); }
    }

    private void showPage(CallbackQuery callback, int page, String lang) {
        long chatId = callback.getMessage().getChatId();
        pages.put(chatId, page);
        List<YouTubeSong> found = results.get(chatId);
        InlineKeyboardMarkup markup = pageMarkup(found, page,
                song -> "🎵 " + cleanTitle(song.title) + "\n👤 " + cleanTitle(song.author));
        try {
            tg.bot().execute(EditMessageText.builder()
                    .chatId(String.valueOf(chatId))
                    .messageId(callback.getMessage().getMessageId())
                    .text(pageTitle(found, page, lang))
                    .replyMarkup(markup)
                    .build());
        } catch (TelegramApiException e) { log.error("Unexpected error", e); }
    }

    private void selectSong(CallbackQuery callback, String videoId, String lang) {
        long chatId = callback.getMessage().getChatId();
        YouTubeSong selected = results.get(chatId).stream()
                .filter(s -> s.videoId.equals(videoId)).findFirst().orElse(null);
        if (selected == null) { tg.send(chatId, Messages.get(lang, "youtube_choice_error")); return; }

        tg.answerCallback(callback.getId(), Messages.get(lang, "callback_downloading"));
        queueSong(selected, callback.getFrom().getId(), chatId, lang);
    }

    /** Sends the track from the file_id cache if someone downloaded it before, otherwise queues it. */
    private void queueSong(YouTubeSong song, long userId, long chatId, String lang) {
        String url = Links.youtubeWatchUrl(song.videoId);
        String format = settings != null ? settings.audioFormat(userId) : "mp3";
        if (downloads.sendCached(DownloadService.songKey(song.videoId, format), userId, chatId, "youtube-music", url, null)) return;
        tasks.heavy("song", chatId, lang, () -> downloads.downloadSong(song, userId, chatId, lang, format));
    }

    /** A track by its YouTube id (the "Listen in the bot" button of inline mode). */
    public void sendSong(String videoId, long userId, long chatId, String lang) {
        if (videoId == null || !videoId.matches("[\\w-]{6,20}")) {
            tg.send(chatId, Messages.get(lang, "youtube_choice_error"));
            return;
        }
        queueSong(new YouTubeSong("", videoId, "", null, null), userId, chatId, lang);
    }

    private static String pageTitle(List<YouTubeSong> found, int page, String lang) {
        return Messages.get(lang, "youtube_menu") + " (Page " + (page + 1) + "/" + ((found.size() + PAGE_SIZE - 1) / PAGE_SIZE) + ")";
    }

    private static InlineKeyboardMarkup pageMarkup(List<YouTubeSong> found, int page, Function<YouTubeSong, String> label) {
        int fromIndex = page * PAGE_SIZE;
        int toIndex = Math.min(fromIndex + PAGE_SIZE, found.size());
        List<List<InlineKeyboardButton>> rows = found.subList(fromIndex, toIndex).stream()
                .map(song -> Collections.singletonList(InlineKeyboardButton.builder()
                        .text(label.apply(song))
                        .callbackData("SONG_" + song.videoId)
                        .build()))
                .collect(Collectors.toList());

        List<InlineKeyboardButton> navRow = new ArrayList<>();
        if (page > 0) navRow.add(InlineKeyboardButton.builder().text("⬅️ Prev").callbackData("PAGE_" + (page - 1)).build());
        if (toIndex < found.size()) navRow.add(InlineKeyboardButton.builder().text("Next ➡️").callbackData("PAGE_" + (page + 1)).build());
        if (!navRow.isEmpty()) rows.add(navRow);

        InlineKeyboardMarkup markup = new InlineKeyboardMarkup();
        markup.setKeyboard(rows);
        return markup;
    }
}
