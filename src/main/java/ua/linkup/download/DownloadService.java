package ua.linkup.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.Message;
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
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs yt-dlp downloads with a progress bar, sends the result and cleans up. */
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

    /** Downloads a link with the given provider. Blocking: call from a background task. */
    public void downloadLink(DownloadProvider provider, long userId, long chatId, String url, String lang) {
        try {
            String safeUrl = InputValidator.validateUrl(url);
            if (safeUrl == null) { tg.send(chatId, Messages.get(lang, "tiktok_error")); return; }
            File outputFile = new File(downloadsDir, "download_" + UUID.randomUUID() + "." + provider.extension());
            // stderr у той самий потік: інакше помилки yt-dlp не видно, а повний буфер може підвісити процес
            Process process = Tasks.start(new ProcessBuilder(provider.command(safeUrl, outputFile)).redirectErrorStream(true));
            runWithProgress(new Job(userId, chatId, provider.name(), safeUrl, safeUrl), process, lang, outputFile);
        } catch (Exception e) {
            log.error("Unexpected error", e);
            tg.send(chatId, Messages.get(lang, "tiktok_error"));
        }
    }

    /** Downloads a YouTube track as mp3 with cover and tags. Blocking. */
    public void downloadSong(YouTubeSong song, long userId, long chatId, String lang) {
        try {
            // '%' would be read by yt-dlp as an output-template field, so drop it too
            String safeTitle = MusicHandler.cleanTitle(song.title).replaceAll("[\\\\/:*?\"<>|%\\p{Cntrl}]", "");
            String safeAuthor = MusicHandler.cleanTitle(song.author).replaceAll("[\\\\/:*?\"<>|%\\p{Cntrl}]", "");
            File outputFile = new File(downloadsDir, safeTitle + " - " + safeAuthor + ".mp3");

            ProcessBuilder pb = new ProcessBuilder(
                    Config.YT_DLP_PATH,
                    // Клієнти YouTube обирає сам yt-dlp: ручні player-client/po-token швидко застарівають
                    "--no-update",
                    "-x", "--audio-format", "mp3",
                    "--embed-thumbnail", "--add-metadata",
                    "--ffmpeg-location", Config.FFMPEG_PATH,
                    "-o", outputFile.getAbsolutePath(),
                    "--",
                    "https://www.youtube.com/watch?v=" + song.videoId
            );
            pb.redirectErrorStream(true);
            String songUrl = "https://www.youtube.com/watch?v=" + song.videoId;
            runWithProgress(new Job(userId, chatId, "youtube-music", songUrl, "yt-mp3:" + song.videoId), Tasks.start(pb), lang, outputFile);
        } catch (Exception e) {
            log.error("Unexpected error", e);
            tg.send(chatId, Messages.get(lang, "youtube_download_error"));
        }
    }

    /** Who asked for a download and how to record it; cacheKey identifies the result for file_cache. */
    private record Job(long userId, long chatId, String source, String url, String cacheKey) {}

    private void runWithProgress(Job job, Process process, String lang, File outputFile) {
        long chatId = job.chatId();
        long startedAt = System.currentTimeMillis();
        try {
            Message sentMsg = tg.bot().execute(SendMessage.builder()
                    .chatId(String.valueOf(chatId))
                    .text(Messages.format(lang, "downloading", "0%"))
                    .build());

            String lastPercent = "";
            long lastUpdateTime = 0;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.debug("[yt-dlp] {}", line);

                    Matcher m = PROGRESS.matcher(line);
                    if (m.find()) {
                        String percent = m.group(1).trim();
                        int percentage = (int) Math.floor(Double.parseDouble(percent));
                        if (!percent.equals(lastPercent) && (System.currentTimeMillis() - lastUpdateTime > 1500)) {
                            lastPercent = percent;
                            lastUpdateTime = System.currentTimeMillis();

                            int totalBars = 20;
                            int filledBars = (percentage * totalBars) / 100;
                            String bar = "█".repeat(filledBars) + "░".repeat(totalBars - filledBars);
                            tg.bot().execute(EditMessageText.builder()
                                    .chatId(String.valueOf(chatId))
                                    .messageId(sentMsg.getMessageId())
                                    .text(Messages.format(lang, "downloading", "[" + bar + "] " + percentage + "%"))
                                    .build());
                        }
                    }
                }
            }

            int exitCode = process.waitFor();
            log.info("yt-dlp finished with exit code {}", exitCode);

            File result = exitCode == 0 ? findDownloadedFile(outputFile) : null;
            Long bytes = result != null ? result.length() : null;
            Telegram.SentFile sent = result != null ? tg.sendFile(chatId, result, lang) : null;
            if (history != null) {
                history.record(job.userId(), chatId, job.source(), job.url(), sent != null, bytes,
                        System.currentTimeMillis() - startedAt);
            }
            if (sent != null && fileCache != null) fileCache.put(job.cacheKey(), sent.fileId(), sent.kind());
            if (result == null) {
                tg.send(chatId, Messages.get(lang, "youtube_download_error"));
            }
            // Файл уже в Telegram (або завантаження не вдалось): прибираємо його і проміжні файли
            DownloadsCleaner.deleteQuietly(result);
            DownloadsCleaner.deleteDownloadLeftovers(outputFile);

            tg.deleteQuietly(chatId, sentMsg.getMessageId());
        } catch (Exception e) {
            log.error("Unexpected error", e);
        }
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
