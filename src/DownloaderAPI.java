import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class DownloaderAPI {

    private static final Gson gson = new Gson();
    private static final HttpClient client = HttpClient.newHttpClient();
    private static final File downloadsDir = new File("downloads");

    // Глобальні шляхи до yt-dlp та ffmpeg (можна змінювати через environment variables)
    public static final String YT_DLP_PATH = System.getenv().getOrDefault("YT_DLP_PATH", "yt-dlp.exe");
    public static final String FFMPEG_PATH = new File("ffmpeg-2025-08-20-git-4d7c609be3-essentials_build/bin/ffmpeg.exe").getAbsolutePath();

    static {
        if (!downloadsDir.exists()) downloadsDir.mkdirs();
    }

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
            System.err.println("Failed to fetch TikTok video: " + e.getMessage());
            return null;
        }
    }

    // ---------------- YouTube ----------------
    public static class YouTubeSong {
        public String title;
        public String videoId;
        public String author;

        public YouTubeSong(String title, String videoId, String author) {
            this.title = title;
            this.videoId = videoId;
            this.author = author;
        }
    }

    public static List<YouTubeSong> searchYouTube(String query) {
        List<YouTubeSong> results = new ArrayList<>();
        try {
            String apiUrl = "https://youtube.googleapis.com/youtube/v3/search?part=snippet&type=video&q=" +
                    java.net.URLEncoder.encode(query, StandardCharsets.UTF_8) +
                    "&maxResults=5&key=YOUR_GOOGLE_API_KEY";

            HttpRequest request = HttpRequest.newBuilder().uri(URI.create(apiUrl)).GET().build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            JsonObject json = gson.fromJson(response.body(), JsonObject.class);

            if (json.has("items")) {
                var items = json.getAsJsonArray("items");
                for (var itemEl : items) {
                    JsonObject item = itemEl.getAsJsonObject();
                    JsonObject idObj = item.has("id") ? item.getAsJsonObject("id") : null;
                    JsonObject snipObj = item.has("snippet") ? item.getAsJsonObject("snippet") : null;
                    if (idObj == null || snipObj == null) continue;

                    JsonElement vidIdEl = idObj.has("videoId") ? idObj.get("videoId") : null;
                    JsonElement titleEl = snipObj.has("title") ? snipObj.get("title") : null;
                    JsonElement channelEl = snipObj.has("channelTitle") ? snipObj.get("channelTitle") : null;
                    if (vidIdEl == null || titleEl == null) continue;

                    String author = channelEl != null ? channelEl.getAsString() : "Unknown";
                    results.add(new YouTubeSong(titleEl.getAsString(), vidIdEl.getAsString(), author));
                }
            }
        } catch (Exception e) {
            System.err.println("Failed YouTube search: " + e.getMessage());
        }
        return results;
    }

    public static String downloadYouTubeAudio(YouTubeSong song) {
        try {
            String safeTitle = song.title.replaceAll("[\\\\/:*?\"<>|]", "");
            String safeAuthor = song.author.replaceAll("[\\\\/:*?\"<>|]", "");
            File outputFile = new File(downloadsDir, safeTitle + " - " + safeAuthor + "_" + UUID.randomUUID() + ".mp3");

            ProcessBuilder pb = new ProcessBuilder(
                    YT_DLP_PATH,
                    "-x", "--audio-format", "mp3",
                    "--embed-thumbnail",
                    "--add-metadata",
                    "--ffmpeg-location", FFMPEG_PATH,
                    "-o", outputFile.getAbsolutePath(),
                    "https://www.youtube.com/watch?v=" + song.videoId
            );

            pb.inheritIO();
            Process process = pb.start();
            process.waitFor();

            return outputFile.exists() ? outputFile.getAbsolutePath() : null;

        } catch (Exception e) {
            System.err.println("Failed to download YouTube audio: " + e.getMessage());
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
            System.err.println("Failed to download file: " + e.getMessage());
            return null;
        }
    }

    private static class VideoRequest {
        String url;
        VideoRequest(String url) { this.url = url; }
    }
}
