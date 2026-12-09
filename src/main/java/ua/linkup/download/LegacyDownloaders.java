package ua.linkup.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import ua.linkup.core.Config;
import ua.linkup.security.InputValidator;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Older download paths that the bot no longer calls: the tikwm.com TikTok API (no watermark),
 * a direct Instagram download and a tagged YouTube mp3 download. Kept, not deleted, as
 * alternatives if yt-dlp breaks for a site.
 */
public final class LegacyDownloaders {

    private static final Logger log = LoggerFactory.getLogger(LegacyDownloaders.class);

    private static final Gson gson = new Gson();
    private static final HttpClient client = HttpClient.newHttpClient();
    private static final File downloadsDir = new File(Config.DOWNLOADS_DIR);
    private static final String YT_DLP_PATH = Config.YT_DLP_PATH;
    private static final String FFMPEG_PATH = Config.FFMPEG_PATH;

    private LegacyDownloaders() {}

    // ---------------- TikTok ----------------
    public static String getTikTokVideo(String videoUrl) {
        try {
            String requestBody = gson.toJson(new VideoRequest(videoUrl));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://www.tikwm.com/api/"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            JsonObject json = gson.fromJson(response.body(), JsonObject.class);
            if (!json.has("data") || !json.getAsJsonObject("data").has("play")) return null;
            String downloadUrl = json.getAsJsonObject("data").get("play").getAsString();
            return downloadFile(downloadUrl, "tiktok_" + UUID.randomUUID() + ".mp4");
        } catch (Exception e) {
            log.warn("Failed to fetch TikTok video: " + e.getMessage());
            return null;
        }
    }

    public static void downloadYouTubeSong(YouTubeSong song, File outputFile) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(YT_DLP_PATH);
        command.add("-x");
        command.add("--audio-format"); command.add("mp3");
        command.add("--embed-thumbnail");
        command.add("--add-metadata");
        command.add("--ffmpeg-location"); command.add(FFMPEG_PATH);
        command.add("-o"); command.add(outputFile.getAbsolutePath());

        if (song.thumbnail != null) {
            command.add("--thumbnail"); command.add(song.thumbnail);
        }
        command.add("--metadata"); command.add("title=" + song.title);
        command.add("--metadata"); command.add("artist=" + song.author);
        command.add("--metadata"); command.add("album=" + (song.album != null ? song.album : "Unknown"));

        command.add("--"); // everything after this is a URL, never an option
        command.add("https://www.youtube.com/watch?v=" + song.videoId);

        Process process = new ProcessBuilder(command).start();
        process.waitFor();
    }

    // ---------------- Instagram ----------------
    public static String downloadInstagram(String url) {
        url = InputValidator.validateUrl(url);
        if (url == null) return null;
        try {
            String fileName = "instagram_" + UUID.randomUUID() + ".mp4";
            List<String> command = new ArrayList<>();
            command.add(YT_DLP_PATH);

            // --- ДОДАНІ ПРАПОРЦІ ДЛЯ ОБХОДУ БЛОКУВАНЬ ---
            command.add("--impersonate");
            command.add("chrome");
            command.add("--check-formats");
            command.add("--rm-cache-dir");
            command.add("--force-ipv4");
            // --------------------------------------------

            command.add("-o"); command.add(new File(downloadsDir, fileName).getAbsolutePath());
            command.add("--ffmpeg-location"); command.add(FFMPEG_PATH);
            command.add("--");
            command.add(url);

            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();

            // Логування прогресу та помилок
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    log.info("[yt-dlp] " + line);
                }
            }

            int exitCode = process.waitFor();
            if (exitCode != 0) {
                log.warn("yt-dlp завершився з кодом: " + exitCode);
                return null;
            }

            File downloaded = new File(downloadsDir, fileName);
            return downloaded.exists() ? downloaded.getAbsolutePath() : null;
        } catch (Exception e) {
            log.warn("Failed to download Instagram media: " + e.getMessage());
            return null;
        }
    }

    // ---------------- File Downloader ----------------
    private static String downloadFile(String url, String fileName) {
        try {
            HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).build();
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            File file = new File(downloadsDir, fileName);
            try (OutputStream os = new FileOutputStream(file)) {
                response.body().transferTo(os);
            }
            return file.getAbsolutePath();
        } catch (Exception e) {
            log.warn("Failed to download file: " + e.getMessage());
            return null;
        }
    }

    private static class VideoRequest {
        String url;
        VideoRequest(String url) { this.url = url; }
    }
}
