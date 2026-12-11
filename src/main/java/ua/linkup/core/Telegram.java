package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.bots.DefaultAbsSender;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.GetFile;
import org.telegram.telegrambots.meta.api.methods.send.SendAnimation;
import org.telegram.telegrambots.meta.api.methods.send.SendAudio;
import org.telegram.telegrambots.meta.api.methods.send.SendDocument;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendVideo;
import org.telegram.telegrambots.meta.api.methods.send.SendVideoNote;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.DeleteMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageMedia;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.methods.send.SendMediaGroup;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.media.InputMedia;
import org.telegram.telegrambots.meta.api.objects.media.InputMediaPhoto;
import org.telegram.telegrambots.meta.api.objects.media.InputMediaVideo;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Thin wrapper over the bot's Telegram client with the send/edit/delete helpers
 * every module uses. Methods named *Quietly swallow API errors on purpose
 * (message already deleted, text unchanged, ...).
 */
public class Telegram {

    private static final Logger log = LoggerFactory.getLogger(Telegram.class);

    /** Bot API upload limit for bots (without a Local Bot API Server). */
    public static final long UPLOAD_LIMIT = 50L * 1024 * 1024;
    private static final int MAX_TEXT = 4096;

    private final DefaultAbsSender bot;

    public Telegram(DefaultAbsSender bot) {
        this.bot = bot;
    }

    /** The underlying client, for calls this class has no helper for. */
    public DefaultAbsSender bot() {
        return bot;
    }

    public void send(long chatId, String text) {
        send(chatId, text, null);
    }

    /** Sends text, split into 4096-character parts. */
    public void send(long chatId, String text, String parseMode) {
        for (int i = 0; i < text.length(); i += MAX_TEXT) {
            String part = text.substring(i, Math.min(text.length(), i + MAX_TEXT));
            SendMessage.SendMessageBuilder builder = SendMessage.builder().chatId(String.valueOf(chatId)).text(part);
            if (parseMode != null) builder.parseMode(parseMode);
            try { bot.execute(builder.build()); } catch (TelegramApiException e) { log.error("Unexpected error", e); }
        }
    }

    /** Sends text with buttons; returns the sent message or null on failure. */
    public Message sendWithMarkup(long chatId, String text, InlineKeyboardMarkup markup) {
        try {
            return bot.execute(SendMessage.builder().chatId(String.valueOf(chatId)).text(text).replyMarkup(markup).build());
        } catch (TelegramApiException e) {
            log.error("Unexpected error", e);
            return null;
        }
    }

    /** Sends text and returns its message id (for later edits), or null on failure. */
    public Integer sendForId(long chatId, String text) {
        try {
            return bot.execute(SendMessage.builder().chatId(String.valueOf(chatId)).text(text).build()).getMessageId();
        } catch (TelegramApiException e) {
            log.error("Unexpected error", e);
            return null;
        }
    }

    public void sendToThread(long chatId, Integer threadId, String text) {
        try {
            bot.execute(SendMessage.builder().chatId(String.valueOf(chatId)).messageThreadId(threadId).text(text).build());
        } catch (TelegramApiException e) {
            log.error("Unexpected error", e);
        }
    }

    public void editQuietly(long chatId, Integer messageId, String text) {
        if (messageId == null) return;
        try {
            bot.execute(EditMessageText.builder().chatId(String.valueOf(chatId)).messageId(messageId).text(text).build());
        } catch (Exception ignored) {
            // unchanged text or message gone
        }
    }

    public void deleteQuietly(long chatId, Integer messageId) {
        if (messageId == null) return;
        try {
            bot.execute(new DeleteMessage(String.valueOf(chatId), messageId));
        } catch (TelegramApiException ignored) {
            // already deleted
        }
    }

    public void answerCallback(String callbackId, String text) {
        try { bot.execute(AnswerCallbackQuery.builder().callbackQueryId(callbackId).text(text).build()); }
        catch (TelegramApiException e) { log.error("Unexpected error", e); }
    }

    /**
     * Sends a file with a Telegram player: mp4 as video (preview, streaming),
     * mp3/m4a as audio (title and artist from ID3 tags), anything else as a document.
     * If Telegram rejects the media upload, retries as a document.
     */
    /** What Telegram stored for a sent file: reuse fileId to send it again without uploading. */
    public record SentFile(String fileId, String kind) {}

    /**
     * Sends a file with a Telegram player: mp4 as video (preview, streaming),
     * mp3/m4a as audio (title and artist from ID3 tags), anything else as a document.
     * If Telegram rejects the media upload, retries as a document.
     * Returns the stored file, or null if nothing was sent.
     */
    public SentFile sendFile(long chatId, File file, String lang) {
        return sendFile(chatId, file, lang, null);
    }

    /** Like {@link #sendFile(long, File, String)}, with buttons under the file (may be null). */
    public SentFile sendFile(long chatId, File file, String lang, InlineKeyboardMarkup markup) {
        if (file.length() > UPLOAD_LIMIT) {
            send(chatId, Messages.get(lang, "file_too_big"));
            return null;
        }
        String name = file.getName().toLowerCase(Locale.ROOT);
        try {
            if (name.endsWith(".mp4")) {
                Message m = bot.execute(SendVideo.builder().chatId(String.valueOf(chatId)).video(new InputFile(file))
                        .supportsStreaming(true).replyMarkup(markup).build());
                return m != null && m.hasVideo() ? new SentFile(m.getVideo().getFileId(), "video") : null;
            }
            if (isPicture(name) && file.length() <= PHOTO_LIMIT) {
                Message m = bot.execute(SendPhoto.builder().chatId(String.valueOf(chatId)).photo(new InputFile(file))
                        .replyMarkup(markup).build());
                return m != null && m.hasPhoto() ? new SentFile(largestPhoto(m), "photo") : null;
            }
            if (name.endsWith(".mp3") || name.endsWith(".m4a")) {
                Message m = bot.execute(SendAudio.builder().chatId(String.valueOf(chatId)).audio(new InputFile(file))
                        .replyMarkup(markup).build());
                return m != null && m.hasAudio() ? new SentFile(m.getAudio().getFileId(), "audio") : null;
            }
        } catch (TelegramApiException e) {
            log.warn("Sending as media failed, retrying as document: {}", e.getMessage());
        }
        return sendDocument(chatId, file, null, lang);
    }

    /**
     * Puts another video into a message the bot sent (a quality button under it was pressed),
     * so the chat keeps one video instead of a new one per quality. Null if Telegram refused.
     */
    public SentFile replaceVideo(long chatId, int messageId, File file, InlineKeyboardMarkup markup) {
        if (file.length() > UPLOAD_LIMIT) return null;
        InputMediaVideo media = new InputMediaVideo();
        media.setMedia(file, file.getName());
        media.setSupportsStreaming(true);
        return editMedia(chatId, messageId, media, markup);
    }

    /** Like {@link #replaceVideo}, with a video Telegram already has. */
    public boolean replaceCachedVideo(long chatId, int messageId, String fileId, InlineKeyboardMarkup markup) {
        InputMediaVideo media = new InputMediaVideo();
        media.setMedia(fileId);
        media.setSupportsStreaming(true);
        return editMedia(chatId, messageId, media, markup) != null;
    }

    private SentFile editMedia(long chatId, int messageId, InputMediaVideo media, InlineKeyboardMarkup markup) {
        try {
            java.io.Serializable result = bot.execute(EditMessageMedia.builder().chatId(String.valueOf(chatId))
                    .messageId(messageId).media(media).replyMarkup(markup).build());
            if (result instanceof Message m && m.hasVideo()) return new SentFile(m.getVideo().getFileId(), "video");
        } catch (TelegramApiException e) {
            log.warn("Replacing the video failed, sending a new one: {}", e.getMessage());
        }
        return null;
    }

    /** Sends a file Telegram already has, by file_id: instant, no upload. False if Telegram refused it. */
    public boolean sendCached(long chatId, String fileId, String kind, InlineKeyboardMarkup markup) {
        if ("album".equals(kind)) return sendCachedAlbum(chatId, fileId);
        String chat = String.valueOf(chatId);
        InputFile input = new InputFile(fileId);
        try {
            switch (kind) {
                case "video" -> bot.execute(SendVideo.builder().chatId(chat).video(input)
                        .supportsStreaming(true).replyMarkup(markup).build());
                case "audio" -> bot.execute(SendAudio.builder().chatId(chat).audio(input).replyMarkup(markup).build());
                case "animation" -> bot.execute(SendAnimation.builder().chatId(chat).animation(input).replyMarkup(markup).build());
                case "video_note" -> bot.execute(SendVideoNote.builder().chatId(chat).videoNote(input).replyMarkup(markup).build());
                case "photo" -> bot.execute(SendPhoto.builder().chatId(chat).photo(input).build());
                default -> bot.execute(SendDocument.builder().chatId(chat).document(input).replyMarkup(markup).build());
            }
            return true;
        } catch (TelegramApiException e) {
            log.warn("Cached file_id was refused, downloading again: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Sends videos and pictures as albums of up to 10. The returned file id lists every item
     * as "kind:fileId,..." with kind "album", so {@link #sendCached} can send it again.
     */
    public SentFile sendAlbum(long chatId, List<File> files, String lang) {
        List<String> ids = new ArrayList<>();
        // Albums hold photos and videos; sounds (a TikTok post's music) and oversized photos go after them alone
        List<File> fitting = files.stream().filter(f -> f.length() <= UPLOAD_LIMIT && groupable(f)).toList();
        List<File> alone = files.stream().filter(f -> f.length() <= UPLOAD_LIMIT && !groupable(f)).toList();
        for (int i = 0; i < fitting.size(); i += 10) {
            List<File> chunk = fitting.subList(i, Math.min(fitting.size(), i + 10));
            if (chunk.size() == 1) {
                SentFile one = sendFile(chatId, chunk.get(0), lang);
                if (one != null) ids.add(one.kind() + ":" + one.fileId());
                continue;
            }
            List<InputMedia> media = new ArrayList<>();
            for (File f : chunk) {
                InputMedia m = isPicture(f.getName()) ? new InputMediaPhoto() : new InputMediaVideo();
                m.setMedia(f, f.getName());
                media.add(m);
            }
            try {
                for (Message m : bot.execute(SendMediaGroup.builder().chatId(String.valueOf(chatId)).medias(media).build())) {
                    if (m.hasVideo()) ids.add("video:" + m.getVideo().getFileId());
                    else if (m.hasPhoto()) ids.add("photo:" + largestPhoto(m));
                }
            } catch (TelegramApiException e) {
                log.warn("Sending an album failed: {}", e.getMessage());
            }
        }
        for (File f : alone) {
            SentFile one = sendFile(chatId, f, lang);
            if (one != null) ids.add(one.kind() + ":" + one.fileId());
        }
        if (fitting.size() + alone.size() < files.size()) send(chatId, Messages.get(lang, "file_too_big"));
        return ids.isEmpty() ? null : new SentFile(String.join(",", ids), "album");
    }

    private boolean sendCachedAlbum(long chatId, String list) {
        String[] all = list.split(",");
        String[] items = Arrays.stream(all).filter(i -> i.startsWith("photo:") || i.startsWith("video:")).toArray(String[]::new);
        String[] alone = Arrays.stream(all).filter(i -> !i.startsWith("photo:") && !i.startsWith("video:")).toArray(String[]::new);
        try {
            for (int i = 0; i < items.length; i += 10) {
                String[] chunk = Arrays.copyOfRange(items, i, Math.min(items.length, i + 10));
                if (chunk.length == 1) {
                    String[] kindId = chunk[0].split(":", 2);
                    if (!sendCached(chatId, kindId[1], kindId[0], null)) return false;
                    continue;
                }
                List<InputMedia> media = new ArrayList<>();
                for (String item : chunk) {
                    String[] kindId = item.split(":", 2);
                    InputMedia m = "photo".equals(kindId[0]) ? new InputMediaPhoto() : new InputMediaVideo();
                    m.setMedia(kindId[1]);
                    media.add(m);
                }
                bot.execute(SendMediaGroup.builder().chatId(String.valueOf(chatId)).medias(media).build());
            }
            for (String item : alone) {
                String[] kindId = item.split(":", 2);
                if (!sendCached(chatId, kindId[1], kindId[0], null)) return false;
            }
            return true;
        } catch (Exception e) {
            log.warn("Cached album was refused, downloading again: {}", e.getMessage());
            return false;
        }
    }

    /** Telegram's limit for files sent as photos. */
    private static final long PHOTO_LIMIT = 10L * 1024 * 1024;

    private static boolean groupable(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return isPicture(n) ? f.length() <= PHOTO_LIMIT : n.matches(".*\\.(mp4|mov|webm|mkv)");
    }

    private static boolean isPicture(String name) {
        return name.toLowerCase(Locale.ROOT).matches(".*\\.(jpe?g|png|webp)");
    }

    private static String largestPhoto(Message m) {
        return m.getPhoto().stream()
                .max(java.util.Comparator.comparingInt(p -> p.getWidth() * p.getHeight()))
                .orElseThrow().getFileId();
    }

    public SentFile sendDocument(long chatId, File file, String caption, String lang) {
        try {
            SendDocument.SendDocumentBuilder b = SendDocument.builder().chatId(String.valueOf(chatId)).document(new InputFile(file));
            if (caption != null) b.caption(caption);
            Message m = bot.execute(b.build());
            return m != null && m.hasDocument() ? new SentFile(m.getDocument().getFileId(), "document") : null;
        } catch (TelegramApiException e) {
            log.error("Sending document failed", e);
            send(chatId, Messages.get(lang, "file_error"));
            return null;
        }
    }

    /** Downloads a photo sent to the bot into dir; returns the file or null. */
    public File downloadPhoto(String fileId, File dir) {
        return downloadFile(fileId, new File(dir, "input_" + UUID.randomUUID() + ".jpg"));
    }

    /** Downloads any file sent to the bot (Bot API: up to 20 MB) into target; returns it or null. */
    public File downloadFile(String fileId, File target) {
        try {
            GetFile getFile = new GetFile();
            getFile.setFileId(fileId);
            org.telegram.telegrambots.meta.api.objects.File fileObj = bot.execute(getFile);
            return bot.downloadFile(fileObj, target);
        } catch (TelegramApiException e) {
            log.error("Downloading a file from Telegram failed", e);
            return null;
        }
    }

    /** Sends a silent mp4 as an animation (Telegram's GIF). */
    public SentFile sendAnimation(long chatId, File file) {
        try {
            Message m = bot.execute(SendAnimation.builder().chatId(String.valueOf(chatId)).animation(new InputFile(file)).build());
            return m != null && m.hasAnimation() ? new SentFile(m.getAnimation().getFileId(), "animation") : null;
        } catch (TelegramApiException e) {
            log.error("Sending animation failed", e);
            return null;
        }
    }

    /** Sends a square mp4 as a video note (кружечок). */
    public SentFile sendVideoNote(long chatId, File file, int length) {
        try {
            Message m = bot.execute(SendVideoNote.builder().chatId(String.valueOf(chatId)).videoNote(new InputFile(file))
                    .length(length).build());
            return m != null && m.hasVideoNote() ? new SentFile(m.getVideoNote().getFileId(), "video_note") : null;
        } catch (TelegramApiException e) {
            log.error("Sending video note failed", e);
            return null;
        }
    }
}
