package ua.linkup.media;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import ua.linkup.core.Config;
import ua.linkup.core.DownloadsCleaner;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;
import ua.linkup.storage.FileCacheDao;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Converters for media sent to the bot in a private chat:
 * video → GIF / video note / smaller video / mp3, video note → video / mp3, voice → mp3.
 * The user picks from buttons; work runs in the heavy queue; results are cached by
 * Telegram's file_unique_id, so converting the same file again is instant.
 */
public class Converter {

    private static final Logger log = LoggerFactory.getLogger(Converter.class);

    static final String PREFIX = "CONV_";
    /** A GIF of the video the button is under (the bot's own download): no token needed. */
    public static final String GIF_FROM_MESSAGE = PREFIX + "GIF_m";
    /** Bots may download files up to 20 MB from Telegram. */
    static final long DOWNLOAD_LIMIT = 20L * 1024 * 1024;
    private static final int MAX_REMEMBERED = 2000;

    enum Op { GIF, NOTE, COMPRESS, MP3, VIDEO }

    /** A file the user sent: what it is and how to fetch it again. */
    record Source(String fileId, String uniqueId, Long size, String kind) {}

    private final Telegram tg;
    private final Tasks tasks;
    private final File downloadsDir;
    private final FileCacheDao cache;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Source> sources = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Source> eldest) {
                    return size() > MAX_REMEMBERED;
                }
            });

    public Converter(Telegram tg, Tasks tasks, File downloadsDir, FileCacheDao cache) {
        this.tg = tg;
        this.tasks = tasks;
        this.downloadsDir = downloadsDir;
        this.cache = cache;
    }

    /**
     * If the message is a video, video note or voice in a private chat, shows the converter
     * buttons and returns true. Groups are skipped: every video posted there would get a menu.
     */
    public boolean offer(Message m, String lang) {
        if (!Config.FEATURE_CONVERTERS || m.getChat() == null || !m.getChat().isUserChat()) return false;
        Source source = sourceOf(m);
        if (source == null) return false;
        if (source.size() != null && source.size() > DOWNLOAD_LIMIT) {
            tg.send(m.getChatId(), Messages.get(lang, "convert_too_big"));
            return true;
        }
        String token = Long.toString(random.nextLong() & Long.MAX_VALUE, 36);
        sources.put(token, source);

        List<Op> ops = switch (source.kind()) {
            case "video" -> List.of(Op.GIF, Op.NOTE, Op.COMPRESS, Op.MP3);
            case "note" -> List.of(Op.VIDEO, Op.MP3);
            default -> List.of(Op.MP3); // voice
        };
        var markup = InlineKeyboardMarkup.builder();
        List<InlineKeyboardButton> row = new ArrayList<>();
        for (Op op : ops) {
            row.add(InlineKeyboardButton.builder().text(Messages.get(lang, "btn_conv_" + op.name().toLowerCase(Locale.ROOT)))
                    .callbackData(PREFIX + op.name() + "_" + token).build());
            if (row.size() == 2) { markup.keyboardRow(row); row = new ArrayList<>(); }
        }
        if (!row.isEmpty()) markup.keyboardRow(row);
        tg.sendWithMarkup(m.getChatId(), Messages.get(lang, "convert_menu_" + source.kind()), markup.build());
        return true;
    }

    static Source sourceOf(Message m) {
        if (m.hasVideo()) {
            var v = m.getVideo();
            return new Source(v.getFileId(), v.getFileUniqueId(), v.getFileSize(), "video");
        }
        if (m.hasVideoNote()) {
            var v = m.getVideoNote();
            return new Source(v.getFileId(), v.getFileUniqueId(), v.getFileSize() == null ? null : v.getFileSize().longValue(), "note");
        }
        if (m.hasVoice()) {
            var v = m.getVoice();
            return new Source(v.getFileId(), v.getFileUniqueId(), v.getFileSize(), "voice");
        }
        if (m.hasDocument() && m.getDocument().getMimeType() != null && m.getDocument().getMimeType().startsWith("video/")) {
            var d = m.getDocument();
            return new Source(d.getFileId(), d.getFileUniqueId(), d.getFileSize(), "video");
        }
        return null;
    }

    /** True if the callback is a converter button; then it is handled here. */
    public boolean handleCallback(CallbackQuery callback, String lang) {
        String data = callback.getData();
        if (data == null || !data.startsWith(PREFIX)) return false;
        String[] parts = data.substring(PREFIX.length()).split("_", 2);
        Op op;
        try {
            op = Op.valueOf(parts[0]);
        } catch (IllegalArgumentException e) {
            return true;
        }
        boolean fromMessage = data.equals(GIF_FROM_MESSAGE);
        Source source = fromMessage ? sourceOf(callback.getMessage())
                : parts.length > 1 ? sources.get(parts[1]) : null;
        long chatId = callback.getMessage().getChatId();
        if (source == null) {
            tg.answerCallback(callback.getId(), Messages.get(lang, "callback_expired"));
            return true;
        }
        if (fromMessage && source.size() != null && source.size() > DOWNLOAD_LIMIT) {
            tg.answerCallback(callback.getId(), Messages.get(lang, "gif_too_big"));
            return true;
        }
        tg.answerCallback(callback.getId(), Messages.get(lang, "convert_started"));

        String key = "conv:" + op.name().toLowerCase(Locale.ROOT) + ":" + source.uniqueId();
        FileCacheDao.CachedFile cached = cache != null ? cache.get(key) : null;
        if (cached != null && tg.sendCached(chatId, cached.fileId(), cached.kind(), null)) return true;
        if (cached != null) cache.remove(key);

        tasks.heavy("convert-" + op.name().toLowerCase(Locale.ROOT), chatId, lang, () -> convert(op, source, key, chatId, lang));
        return true;
    }

    private void convert(Op op, Source source, String cacheKey, long chatId, String lang) {
        File workDir = new File(downloadsDir, "conv_" + UUID.randomUUID());
        workDir.mkdirs();
        Integer statusId = tg.sendForId(chatId, Messages.get(lang, "convert_working"));
        try {
            File input = tg.downloadFile(source.fileId(), new File(workDir, source.kind().equals("voice") ? "input.ogg" : "input.mp4"));
            if (input == null) {
                tg.send(chatId, Messages.get(lang, "convert_failed"));
                return;
            }
            Telegram.SentFile sent;
            switch (op) {
                case VIDEO -> sent = tg.sendFile(chatId, input, lang); // a video note is already an mp4
                case GIF -> sent = run(FfmpegCommands.gif(input, new File(workDir, "animation.mp4")), workDir, "animation.mp4")
                        .map(tg::sendAnimation, chatId);
                case NOTE -> sent = run(FfmpegCommands.videoNote(input, new File(workDir, "note.mp4")), workDir, "note.mp4")
                        .map((c, f) -> tg.sendVideoNote(c, f, FfmpegCommands.NOTE_SIZE), chatId);
                case MP3 -> sent = run(FfmpegCommands.mp3(input, new File(workDir, "audio.mp3")), workDir, "audio.mp3")
                        .map((c, f) -> tg.sendFile(c, f, lang), chatId);
                case COMPRESS -> sent = compress(input, workDir, chatId, lang);
                default -> sent = null;
            }
            if (sent != null && cache != null) cache.put(cacheKey, sent.fileId(), sent.kind());
            // compress explains itself; VIDEO is a plain send that reports its own error
            if (sent == null && op != Op.COMPRESS && op != Op.VIDEO) tg.send(chatId, Messages.get(lang, "convert_failed"));
        } catch (Exception e) {
            log.error("Conversion {} failed", op, e);
            tg.send(chatId, Messages.get(lang, "convert_failed"));
        } finally {
            File[] files = workDir.listFiles();
            if (files != null) for (File f : files) DownloadsCleaner.deleteQuietly(f);
            DownloadsCleaner.deleteQuietly(workDir);
            tg.deleteQuietly(chatId, statusId);
        }
    }

    private Telegram.SentFile compress(File input, File workDir, long chatId, String lang) throws Exception {
        Result r = run(FfmpegCommands.compress(input, new File(workDir, "small.mp4")), workDir, "small.mp4");
        if (r.file() == null) { tg.send(chatId, Messages.get(lang, "convert_failed")); return null; }
        if (r.file().length() >= input.length() * 0.9) {
            tg.send(chatId, Messages.get(lang, "already_small"));
            return null;
        }
        Telegram.SentFile sent = tg.sendFile(chatId, r.file(), lang);
        if (sent != null) {
            tg.send(chatId, Messages.format(lang, "compressed", mb(input.length()), mb(r.file().length())));
        }
        return sent;
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    /** ffmpeg's output file, or null when it failed. */
    private record Result(File file) {
        interface Sender { Telegram.SentFile send(long chatId, File file); }
        Telegram.SentFile map(Sender sender, long chatId) { return file == null ? null : sender.send(chatId, file); }
    }

    private Result run(List<String> command, File workDir, String outName) throws Exception {
        Process p = Tasks.start(new ProcessBuilder(command).redirectErrorStream(true));
        Deque<String> tail = new ArrayDeque<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (tail.size() == 5) tail.pollFirst();
                tail.addLast(line);
            }
        }
        int exit = p.waitFor();
        File out = new File(workDir, outName);
        if (exit != 0 || !out.isFile() || out.length() == 0) {
            log.warn("ffmpeg failed (exit {}): {}", exit, String.join(" | ", tail));
            return new Result(null);
        }
        return new Result(out);
    }
}
