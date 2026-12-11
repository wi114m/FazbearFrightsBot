package ua.linkup.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import ua.linkup.core.Config;
import ua.linkup.core.DownloadsCleaner;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;
import ua.linkup.security.InputValidator;
import ua.linkup.storage.DownloadDao;
import ua.linkup.storage.FileCacheDao;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs yt-dlp downloads with a progress bar, sends the result and cleans up.
 * Every sent file's Telegram file_id is cached, so the same link or track is sent again
 * instantly without downloading ({@link #sendCached}).
 */
public class DownloadService {

    private static final Logger log = LoggerFactory.getLogger(DownloadService.class);

    private static final Pattern PROGRESS = Pattern.compile("\\[download\\]\\s+([0-9]+\\.?[0-9]*)\\%");

    private final Telegram tg;
    private final File downloadsDir;
    private final DownloadDao history;
    private final FileCacheDao fileCache;

    public DownloadService(Telegram tg, File downloadsDir, DownloadDao history, FileCacheDao fileCache) {
        this.tg = tg;
        this.downloadsDir = downloadsDir;
        this.history = history;
        this.fileCache = fileCache;
    }

    // --- cache keys: one per result, so video and audio of the same link are cached apart ---

    public static String videoKey(String url) { return "video:" + Links.normalize(url); }

    /** Each quality is cached apart; null = the default quality. */
    public static String videoKey(String url, Integer maxHeight) {
        return maxHeight == null ? videoKey(url) : "video:" + maxHeight + "p:" + Links.normalize(url);
    }

    /** Height a too-big video is tried again at. */
    static final int FALLBACK_HEIGHT = 480;

    public static String audioKey(String url) { return audioKey(url, "mp3"); }

    /** mp3 keeps the original keys; other formats are cached apart. */
    public static String audioKey(String url, String format) {
        String yt = Links.youtubeId(url);
        if (yt != null) return songKey(yt, format);
        return ("mp3".equals(format) ? "audio:" : "audio-" + format + ":") + Links.normalize(url);
    }

    /** Same key for a YouTube link and for the same track picked from search. */
    public static String songKey(String videoId) { return songKey(videoId, "mp3"); }

    public static String songKey(String videoId, String format) { return "yt-" + format + ":" + videoId; }

    /**
     * Sends the cached file for key, if any. Returns true if it was sent; a stale file_id is
     * dropped from the cache and false is returned, so the caller downloads it again.
     */
    public boolean sendCached(String key, long userId, long chatId, String source, String url, InlineKeyboardMarkup markup) {
        return sendCached(key, userId, chatId, source, url, markup, null);
    }

    /** replaceId: a video message of the bot to put the cached video into, instead of sending a new one. */
    public boolean sendCached(String key, long userId, long chatId, String source, String url, InlineKeyboardMarkup markup,
                              Integer replaceId) {
        if (fileCache == null) return false;
        FileCacheDao.CachedFile cached = fileCache.get(key);
        if (cached == null) return false;
        boolean replaced = replaceId != null && "video".equals(cached.kind())
                && tg.replaceCachedVideo(chatId, replaceId, cached.fileId(), markup);
        if (replaced || tg.sendCached(chatId, cached.fileId(), cached.kind(), markup)) {
            if (history != null) history.record(userId, chatId, source + ":cache", url, true, null, 0);
            log.info("Sent {} from cache", key);
            return true;
        }
        fileCache.remove(key);
        return false;
    }

    /** Downloads a video link in the default quality. markup goes under the video. Blocking. */
    public void downloadVideo(DownloadProvider provider, long userId, long chatId, String url, String lang,
                              InlineKeyboardMarkup markup) {
        downloadVideo(provider, userId, chatId, url, lang, markup, null);
    }

    /**
     * Downloads a video link no higher than maxHeight (null = best that fits into 50 MB).
     * If the default quality is too big, tries again at 480p. Several videos of one post come as an album.
     */
    public void downloadVideo(DownloadProvider provider, long userId, long chatId, String url, String lang,
                              InlineKeyboardMarkup markup, Integer maxHeight) {
        downloadVideo(provider, userId, chatId, url, lang, markup, maxHeight, null);
    }

    /** replaceId: the bot's video message whose quality button was pressed; the new video goes into it. */
    public void downloadVideo(DownloadProvider provider, long userId, long chatId, String url, String lang,
                              InlineKeyboardMarkup markup, Integer maxHeight, Integer replaceId) {
        String safeUrl = InputValidator.validateUrl(url);
        if (safeUrl == null) { tg.send(chatId, Messages.get(lang, "tiktok_error")); return; }
        boolean pictures = GalleryDl.handles(provider);
        if (pictures && GalleryDl.picturesOnly(safeUrl)) {
            runGallery(provider, userId, chatId, safeUrl, lang);
            return;
        }
        // If yt-dlp finds no video, the post may be pictures: then gallery-dl tries quietly first
        Outcome outcome = runVideo(provider, userId, chatId, safeUrl, lang, markup, maxHeight, maxHeight == null, pictures, replaceId);
        if (outcome == Outcome.TOO_BIG) {
            tg.send(chatId, Messages.format(lang, "video_retry_smaller", FALLBACK_HEIGHT));
            runVideo(provider, userId, chatId, safeUrl, lang, markup, FALLBACK_HEIGHT, false, false, replaceId);
        } else if (outcome == Outcome.FAILED && pictures) {
            runGallery(provider, userId, chatId, safeUrl, lang);
        }
    }

    private Outcome runVideo(DownloadProvider provider, long userId, long chatId, String url, String lang,
                             InlineKeyboardMarkup markup, Integer maxHeight, boolean quietIfTooBig, boolean quietIfFailed,
                             Integer replaceId) {
        File workDir = new File(downloadsDir, "video_" + UUID.randomUUID());
        workDir.mkdirs();
        return run(new Job(userId, chatId, lang, provider.name(), url, videoKey(url, maxHeight), markup, workDir,
                false, quietIfTooBig, quietIfFailed, replaceId), provider.command(url, workDir, maxHeight));
    }

    /** Pictures (and a TikTok post's music) through gallery-dl, sent as albums. */
    private void runGallery(DownloadProvider provider, long userId, long chatId, String url, String lang) {
        File workDir = new File(downloadsDir, "video_" + UUID.randomUUID());
        workDir.mkdirs();
        run(new Job(userId, chatId, lang, provider.name(), url, videoKey(url), null, workDir, false, false, false, null),
                GalleryDl.command(url, workDir));
    }

    /** Downloads the sound of any supported link as mp3 (cover and tags included). Blocking. */
    public void downloadAudio(String source, long userId, long chatId, String url, String lang) {
        downloadAudio(source, userId, chatId, url, lang, "mp3");
    }

    /** format: "mp3" (plays everywhere) or "m4a" (YouTube's own AAC, no re-encoding). Blocking. */
    public void downloadAudio(String source, long userId, long chatId, String url, String lang, String format) {
        String safeUrl = InputValidator.validateUrl(url);
        if (safeUrl == null) { tg.send(chatId, Messages.get(lang, "tiktok_error")); return; }
        // A folder per download: yt-dlp names the file after the track, and nothing else lands there
        File workDir = new File(downloadsDir, "audio_" + UUID.randomUUID());
        workDir.mkdirs();
        run(new Job(userId, chatId, lang, source, safeUrl, audioKey(safeUrl, format), null, workDir, true, false, false, null),
                audioCommand(safeUrl, workDir, format));
    }

    /** Downloads a YouTube track picked from search. Blocking. */
    public void downloadSong(YouTubeSong song, long userId, long chatId, String lang) {
        downloadSong(song, userId, chatId, lang, "mp3");
    }

    public void downloadSong(YouTubeSong song, long userId, long chatId, String lang, String format) {
        downloadAudio("youtube-music", userId, chatId, Links.youtubeWatchUrl(song.videoId), lang, format);
    }

    /** yt-dlp command for "mp3 into workDir, named 'Title - Artist.mp3'". */
    static List<String> audioCommand(String url, File workDir) {
        return audioCommand(url, workDir, "mp3");
    }

    static List<String> audioCommand(String url, File workDir, String format) {
        boolean m4a = "m4a".equals(format);
        List<String> command = new ArrayList<>();
        command.add(Config.YT_DLP_PATH);
        // Клієнти YouTube обирає сам yt-dlp: ручні player-client/po-token швидко застарівають
        command.add("--no-update");
        command.add("--no-playlist");
        // No live streams, and nothing so long that the mp3 would not fit into 50 MB
        command.add("--match-filter"); command.add("!is_live & duration <? " + Config.MAX_AUDIO_MINUTES * 60);
        if (m4a) { command.add("-f"); command.add("ba[ext=m4a]/ba"); } // AAC as is, no re-encoding
        command.add("-x"); command.add("--audio-format"); command.add(m4a ? "m4a" : "mp3");
        command.add("--embed-thumbnail"); command.add("--add-metadata");
        command.add("--ffmpeg-location"); command.add(Config.FFMPEG_PATH);
        command.add("-o"); command.add(new File(workDir, "%(title).80s - %(uploader).40s.%(ext)s").getAbsolutePath());
        command.add("--");
        command.add(url);
        return command;
    }

    /**
     * One download into its own workDir. cacheKey names the result in file_cache.
     * quietIfTooBig: the caller retries in a lower quality, so "too big" is not told to the user.
     */
    private record Job(long userId, long chatId, String lang, String source, String url, String cacheKey,
                       InlineKeyboardMarkup markup, File workDir, boolean audio, boolean quietIfTooBig,
                       boolean quietIfFailed, Integer replaceId) {}

    /** SENT; TOO_BIG or FAILED: nothing was sent (the user was told, unless the job is quiet about it). */
    enum Outcome { SENT, TOO_BIG, FAILED }

    private Outcome run(Job job, List<String> command) {
        long chatId = job.chatId();
        String lang = job.lang();
        long startedAt = System.currentTimeMillis();
        Integer progressId = null;
        try {
            // stderr у той самий потік: інакше помилки yt-dlp не видно, а повний буфер може підвісити процес
            Process process = Tasks.start(new ProcessBuilder(command).redirectErrorStream(true));
            Message sentMsg = tg.bot().execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(Messages.format(lang, "downloading", "0%"))
                    .build());
            progressId = sentMsg.getMessageId();

            boolean tooBig = false, filtered = false;
            String lastPercent = "";
            long lastUpdateTime = 0;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.debug("[yt-dlp] {}", line);
                    if (line.contains("larger than max-filesize")) tooBig = true;
                    if (line.contains("does not pass filter")) filtered = true;

                    Matcher m = PROGRESS.matcher(line);
                    if (m.find()) {
                        String percent = m.group(1).trim();
                        int percentage = (int) Math.floor(Double.parseDouble(percent));
                        if (!percent.equals(lastPercent) && (System.currentTimeMillis() - lastUpdateTime > 1500)) {
                            lastPercent = percent;
                            lastUpdateTime = System.currentTimeMillis();

                            int totalBars = 20;
                            int filledBars = Math.min(totalBars, (percentage * totalBars) / 100);
                            String bar = "█".repeat(filledBars) + "░".repeat(totalBars - filledBars);
                            tg.bot().execute(EditMessageText.builder()
                                    .chatId(String.valueOf(chatId))
                                    .messageId(progressId)
                                    .text(Messages.format(lang, "downloading", "[" + bar + "] " + percentage + "%"))
                                    .build());
                        }
                    }
                }
            }

            int exitCode = process.waitFor();
            log.info("{} ({}) finished with exit code {}", new File(command.get(0)).getName(), job.source(), exitCode);

            // A carousel may be partly downloaded (one item too big): send what is there
            List<File> results = job.audio()
                    ? (exitCode == 0 && largestFile(job.workDir()) != null ? List.of(largestFile(job.workDir())) : List.of())
                    : mediaFiles(job.workDir());
            File result = results.isEmpty() ? null : results.get(0);
            Long bytes = results.isEmpty() ? null : results.stream().mapToLong(File::length).sum();
            Telegram.SentFile sent = results.isEmpty() ? null
                    : results.size() == 1 ? sendOne(job, result)
                    : tg.sendAlbum(chatId, results, lang);
            if (history != null) {
                history.record(job.userId(), chatId, job.source(), job.url(), sent != null, bytes,
                        System.currentTimeMillis() - startedAt);
            }
            if (sent != null && fileCache != null) fileCache.put(job.cacheKey(), sent.fileId(), sent.kind());
            if (result == null) {
                if (tooBig && job.quietIfTooBig()) return Outcome.TOO_BIG;
                if (!tooBig && !filtered && job.quietIfFailed()) return Outcome.FAILED;
                if (tooBig) tg.send(chatId, Messages.get(lang, "file_too_big"));
                else if (filtered) tg.send(chatId, Messages.format(lang, "too_long", Config.MAX_AUDIO_MINUTES));
                else tg.send(chatId, Messages.get(lang, "youtube_download_error"));
                return tooBig ? Outcome.TOO_BIG : Outcome.FAILED;
            }
        } catch (Exception e) {
            log.error("Download failed ({}): {}", job.source(), e.getMessage());
            if (job.quietIfFailed()) return Outcome.FAILED;
            tg.send(chatId, Messages.get(lang, "youtube_download_error"));
            return Outcome.FAILED;
        } finally {
            // Файли вже в Telegram (або завантаження не вдалось): прибираємо всю папку
            deleteDir(job.workDir());
            tg.deleteQuietly(chatId, progressId);
        }
        return Outcome.SENT;
    }

    /** A single file: into the pressed video message if there is one, otherwise as a new message. */
    private Telegram.SentFile sendOne(Job job, File file) {
        if (job.replaceId() != null && file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".mp4")) {
            Telegram.SentFile replaced = tg.replaceVideo(job.chatId(), job.replaceId(), file, job.markup());
            if (replaced != null) return replaced;
        }
        return tg.sendFile(job.chatId(), file, job.lang(), job.markup());
    }

    /** Finished videos, pictures and sounds in a download folder, in download order. */
    static List<File> mediaFiles(File dir) {
        File[] files = dir.listFiles(f -> f.isFile() && f.length() > 0
                && f.getName().toLowerCase(java.util.Locale.ROOT).matches(".*\\.(mp4|mov|webm|mkv|jpe?g|png|webp|mp3|m4a)")
                && !f.getName().contains(".temp.") && !f.getName().contains(".part"));
        if (files == null) return List.of();
        java.util.Arrays.sort(files, java.util.Comparator.comparing(File::getName));
        return List.of(files);
    }

    /** The finished file in a download folder (largest, skipping yt-dlp temp files), or null. */
    static File largestFile(File dir) {
        File[] files = dir.listFiles(f -> f.isFile() && !isTemp(f.getName()));
        if (files == null || files.length == 0) return null;
        File best = files[0];
        for (File f : files) if (f.length() > best.length()) best = f;
        return best;
    }

    private static boolean isTemp(String n) {
        return n.endsWith(".part") || n.endsWith(".ytdl") || n.endsWith(".webp") || n.endsWith(".jpg")
                || n.endsWith(".png") || n.endsWith(".image") || n.contains(".temp.");
    }

    private static void deleteDir(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) DownloadsCleaner.deleteQuietly(f);
        DownloadsCleaner.deleteQuietly(dir);
    }

    /**
     * yt-dlp may change the extension (merge, audio extraction), e.g. x.mp4 -> x.mp4.mp3 or x.mkv.
     * Returns the expected file, or the finished file with the same base name, or null.
     */
    static File findDownloadedFile(File expected) {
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
}
