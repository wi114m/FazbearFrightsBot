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

    public static String audioKey(String url) {
        String yt = Links.youtubeId(url);
        return yt != null ? songKey(yt) : "audio:" + Links.normalize(url);
    }

    /** Same key for a YouTube link and for the same track picked from search. */
    public static String songKey(String videoId) { return "yt-mp3:" + videoId; }

    /**
     * Sends the cached file for key, if any. Returns true if it was sent; a stale file_id is
     * dropped from the cache and false is returned, so the caller downloads it again.
     */
    public boolean sendCached(String key, long userId, long chatId, String source, String url, InlineKeyboardMarkup markup) {
        if (fileCache == null) return false;
        FileCacheDao.CachedFile cached = fileCache.get(key);
        if (cached == null) return false;
        if (tg.sendCached(chatId, cached.fileId(), cached.kind(), markup)) {
            if (history != null) history.record(userId, chatId, source + ":cache", url, true, null, 0);
            log.info("Sent {} from cache", key);
            return true;
        }
        fileCache.remove(key);
        return false;
    }

    /** Downloads a video link with the given provider. markup goes under the video. Blocking. */
    public void downloadVideo(DownloadProvider provider, long userId, long chatId, String url, String lang,
                              InlineKeyboardMarkup markup) {
        String safeUrl = InputValidator.validateUrl(url);
        if (safeUrl == null) { tg.send(chatId, Messages.get(lang, "tiktok_error")); return; }
        File output = new File(downloadsDir, "download_" + UUID.randomUUID() + ".mp4");
        run(new Job(userId, chatId, lang, provider.name(), safeUrl, videoKey(safeUrl), markup, output, null),
                provider.command(safeUrl, output));
    }

    /** Downloads the sound of any supported link as mp3 (cover and tags included). Blocking. */
    public void downloadAudio(String source, long userId, long chatId, String url, String lang) {
        String safeUrl = InputValidator.validateUrl(url);
        if (safeUrl == null) { tg.send(chatId, Messages.get(lang, "tiktok_error")); return; }
        // A folder per download: yt-dlp names the file after the track, and nothing else lands there
        File workDir = new File(downloadsDir, "audio_" + UUID.randomUUID());
        workDir.mkdirs();
        run(new Job(userId, chatId, lang, source, safeUrl, audioKey(safeUrl), null, null, workDir),
                audioCommand(safeUrl, workDir));
    }

    /** Downloads a YouTube track picked from search. Blocking. */
    public void downloadSong(YouTubeSong song, long userId, long chatId, String lang) {
        downloadAudio("youtube-music", userId, chatId, Links.youtubeWatchUrl(song.videoId), lang);
    }

    /** yt-dlp command for "mp3 into workDir, named 'Title - Artist.mp3'". */
    static List<String> audioCommand(String url, File workDir) {
        List<String> command = new ArrayList<>();
        command.add(Config.YT_DLP_PATH);
        // Клієнти YouTube обирає сам yt-dlp: ручні player-client/po-token швидко застарівають
        command.add("--no-update");
        command.add("--no-playlist");
        // No live streams, and nothing so long that the mp3 would not fit into 50 MB
        command.add("--match-filter"); command.add("!is_live & duration <? " + Config.MAX_AUDIO_MINUTES * 60);
        command.add("-x"); command.add("--audio-format"); command.add("mp3");
        command.add("--embed-thumbnail"); command.add("--add-metadata");
        command.add("--ffmpeg-location"); command.add(Config.FFMPEG_PATH);
        command.add("-o"); command.add(new File(workDir, "%(title).80s - %(uploader).40s.%(ext)s").getAbsolutePath());
        command.add("--");
        command.add(url);
        return command;
    }

    /**
     * One download. output is the expected video file; for audio, workDir holds the result.
     * cacheKey names the result in file_cache.
     */
    private record Job(long userId, long chatId, String lang, String source, String url, String cacheKey,
                       InlineKeyboardMarkup markup, File output, File workDir) {}

    private void run(Job job, List<String> command) {
        long chatId = job.chatId();
        String lang = job.lang();
        long startedAt = System.currentTimeMillis();
        Integer progressId = null;
        File result = null;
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
            log.info("yt-dlp ({}) finished with exit code {}", job.source(), exitCode);

            if (exitCode == 0) {
                result = job.workDir() != null ? largestFile(job.workDir()) : findDownloadedFile(job.output());
            }
            Long bytes = result != null ? result.length() : null;
            Telegram.SentFile sent = result != null ? tg.sendFile(chatId, result, lang, job.markup()) : null;
            if (history != null) {
                history.record(job.userId(), chatId, job.source(), job.url(), sent != null, bytes,
                        System.currentTimeMillis() - startedAt);
            }
            if (sent != null && fileCache != null) fileCache.put(job.cacheKey(), sent.fileId(), sent.kind());
            if (result == null) {
                if (tooBig) tg.send(chatId, Messages.get(lang, "file_too_big"));
                else if (filtered) tg.send(chatId, Messages.format(lang, "too_long", Config.MAX_AUDIO_MINUTES));
                else tg.send(chatId, Messages.get(lang, "youtube_download_error"));
            }
        } catch (Exception e) {
            log.error("Download failed ({})", job.source(), e);
            tg.send(chatId, Messages.get(lang, "youtube_download_error"));
        } finally {
            // Файл уже в Telegram (або завантаження не вдалось): прибираємо його і проміжні файли
            if (job.workDir() != null) {
                deleteDir(job.workDir());
            } else {
                DownloadsCleaner.deleteQuietly(result);
                DownloadsCleaner.deleteDownloadLeftovers(job.output());
            }
            tg.deleteQuietly(chatId, progressId);
        }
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
