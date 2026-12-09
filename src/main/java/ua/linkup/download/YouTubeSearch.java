package ua.linkup.download;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.linkup.core.Config;
import ua.linkup.security.InputValidator;

import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;


/** Music search on YouTube: yt-dlp first, YouTube Data API v3 as fallback. */
public final class YouTubeSearch {

    private static final Logger log = LoggerFactory.getLogger(YouTubeSearch.class);

    private static final Gson gson = new Gson();
    private static final HttpClient client = HttpClient.newHttpClient();
    private static final String YT_DLP_PATH = Config.YT_DLP_PATH;

    private YouTubeSearch() {}

    private static final int SEARCH_LIMIT = 10;
    private static final int SEARCH_TIMEOUT_SECONDS = 30;
    private static final java.util.regex.Pattern VIDEO_ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{11}");

    /**
     * Music search. yt-dlp first: no API key and no daily quota (the Data API allows only
     * ~100 searches a day per key). Falls back to the Data API if yt-dlp finds nothing or fails.
     */
    public static List<YouTubeSong> search(String query) {
        query = InputValidator.sanitizeSearch(query);
        if (query == null) return new ArrayList<>();

        List<YouTubeSong> results = searchWithYtDlp(query);
        if (!results.isEmpty()) return results;

        if (Config.YOUTUBE_API_KEY.isEmpty()) return results;
        log.warn("yt-dlp search returned nothing, falling back to YouTube Data API");
        return searchWithApi(query);
    }

    private static List<YouTubeSong> searchWithYtDlp(String query) {
        List<YouTubeSong> results = new ArrayList<>();
        Process process = null;
        try {
            // Беремо із запасом: короткі відео (<60 с) відсіюємо так само, як в API-пошуку
            List<String> command = List.of(
                    YT_DLP_PATH, "--no-update", "--flat-playlist", "--no-warnings", "-j",
                    "--", "ytsearch15:" + query + " audio");
            process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            Process p = process;
            java.util.concurrent.CompletableFuture
                    .delayedExecutor(SEARCH_TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                    .execute(() -> { if (p.isAlive()) p.destroyForcibly(); });

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null && results.size() < SEARCH_LIMIT) {
                    if (!line.startsWith("{")) continue;
                    JsonObject item = gson.fromJson(line, JsonObject.class);
                    String videoId = str(item, "id");
                    if (videoId == null || !VIDEO_ID.matcher(videoId).matches()) continue;
                    if (item.has("duration") && !item.get("duration").isJsonNull()
                            && item.get("duration").getAsDouble() < 60) continue; // шортси
                    String title = str(item, "title");
                    if (title == null) continue;
                    String author = str(item, "channel");
                    if (author == null) author = str(item, "uploader");
                    if (author == null) author = "Unknown";
                    String thumbnail = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";
                    results.add(new YouTubeSong(title, videoId, author, thumbnail, "Unknown"));
                }
            }
            if (process.isAlive()) process.destroy();
        } catch (Exception e) {
            log.warn("yt-dlp search failed: " + e.getMessage());
            if (process != null) process.destroyForcibly();
        }
        return results;
    }

    private static String str(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : null;
    }

    private static List<YouTubeSong> searchWithApi(String query) {
        List<YouTubeSong> results = new ArrayList<>();
        String apiKey = Config.YOUTUBE_API_KEY;

        try {
            // ЕТАП 1: Шукаємо відео (тільки ID)
            String refinedQuery = query + " audio"; // Додаємо уточнення
            String searchUrl = "https://youtube.googleapis.com/youtube/v3/search" +
                    "?part=id" +
                    "&type=video" +
                    "&q=" + java.net.URLEncoder.encode(refinedQuery, StandardCharsets.UTF_8) +
                    "&maxResults=15" +
                    "&key=" + apiKey;

            HttpRequest searchRequest = HttpRequest.newBuilder().uri(URI.create(searchUrl)).GET().build();
            HttpResponse<String> searchResponse = client.send(searchRequest, HttpResponse.BodyHandlers.ofString());

            // --- ДІАГНОСТИКА ПОМИЛОК ---
            if (searchResponse.statusCode() != 200) {
                log.warn("YouTube Search Error: " + searchResponse.statusCode());
                log.warn("Error Body: " + searchResponse.body()); // <-- ЦЕ ПОКАЖЕ ТОЧНУ ПРИЧИНУ
                return results;
            }
            // ----------------------------

            JsonObject searchJson = gson.fromJson(searchResponse.body(), JsonObject.class);
            if (!searchJson.has("items")) return results;

            List<String> videoIds = new ArrayList<>();
            for (JsonElement item : searchJson.getAsJsonArray("items")) {
                JsonObject idObj = item.getAsJsonObject().getAsJsonObject("id");
                if (idObj != null && idObj.has("videoId")) {
                    videoIds.add(idObj.get("videoId").getAsString());
                }
            }

            if (videoIds.isEmpty()) return results;

            // ЕТАП 2: Отримуємо деталі (Тривалість + Інфо)
            String idsParam = String.join(",", videoIds);
            String detailsUrl = "https://youtube.googleapis.com/youtube/v3/videos" +
                    "?part=snippet,contentDetails" +
                    "&id=" + idsParam +
                    "&key=" + apiKey;

            HttpRequest detailsRequest = HttpRequest.newBuilder().uri(URI.create(detailsUrl)).GET().build();
            HttpResponse<String> detailsResponse = client.send(detailsRequest, HttpResponse.BodyHandlers.ofString());

            if (detailsResponse.statusCode() != 200) {
                log.warn("YouTube Details Error: " + detailsResponse.statusCode());
                return results;
            }

            JsonObject detailsJson = gson.fromJson(detailsResponse.body(), JsonObject.class);

            if (detailsJson.has("items")) {
                for (JsonElement itemEl : detailsJson.getAsJsonArray("items")) {
                    JsonObject item = itemEl.getAsJsonObject();
                    JsonObject snippet = item.getAsJsonObject("snippet");
                    JsonObject contentDetails = item.getAsJsonObject("contentDetails");

                    // ФІЛЬТР ШОРТСІВ ( < 60 секунд)
                    if (contentDetails != null && contentDetails.has("duration")) {
                        String isoDuration = contentDetails.get("duration").getAsString();
                        try {
                            Duration duration = Duration.parse(isoDuration);
                            if (duration.getSeconds() < 60) continue; // Пропускаємо короткі
                        } catch (Exception e) { continue; }
                    }

                    String videoId = item.get("id").getAsString();
                    String titleRaw = snippet.get("title").getAsString();
                    String author = snippet.get("channelTitle").getAsString();

                    String title = titleRaw
                            .replace("&quot;", "\"")
                            .replace("&#39;", "'")
                            .replace("&amp;", "&");

                    String thumbnail = null;
                    if (snippet.has("thumbnails")) {
                        JsonObject thumbs = snippet.getAsJsonObject("thumbnails");
                        if (thumbs.has("high")) thumbnail = thumbs.getAsJsonObject("high").get("url").getAsString();
                        else if (thumbs.has("default")) thumbnail = thumbs.getAsJsonObject("default").get("url").getAsString();
                    }

                    results.add(new YouTubeSong(title, videoId, author, thumbnail, "Unknown"));
                }
            }

        } catch (Exception e) {
            log.error("Unexpected error", e);
        }

        return results.size() > 10 ? results.subList(0, 10) : results;
    }
}
