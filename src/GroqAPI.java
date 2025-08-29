import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public class GroqAPI {
    private static final Gson gson = new Gson();
    private static final HttpClient client = HttpClient.newHttpClient();

    // ⚠️ Сюди встав свій ключ з https://console.groq.com/
    private static final String API_KEY = "YOUR_GROQ_API_KEY";
    private static final String ENDPOINT = "https://api.groq.com/openai/v1/chat/completions";

    /**
     * @param userMessage текст користувача
     * @param lang        "en", "uk" або "ru"
     */
    public static String askGroq(String userMessage, String lang) {
        try {
            JsonObject requestBody = new JsonObject();
            requestBody.addProperty("model", "openai/gpt-oss-20b");

            // Локалізоване системне повідомлення для AI
            String systemPrompt;
            switch (lang) {
                case "uk":
                    systemPrompt = "Ви корисний асистент, відповідайте українською мовою.";
                    break;
                case "ru":
                    systemPrompt = "Вы полезный ассистент, отвечайте на русском языке.";
                    break;
                default:
                    systemPrompt = "You are a helpful assistant. Answer in English.";
            }

            requestBody.add("messages", gson.toJsonTree(List.of(
                    Map.of("role", "system", "content", systemPrompt),
                    Map.of("role", "user", "content", userMessage)
            )));

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(ENDPOINT))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + API_KEY)
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            JsonObject json = gson.fromJson(response.body(), JsonObject.class);

            if (json.has("choices")) {
                return json.getAsJsonArray("choices")
                        .get(0).getAsJsonObject()
                        .getAsJsonObject("message")
                        .get("content").getAsString();
            } else {
                return "⚠️ Error from Groq API: " + response.body();
            }
        } catch (Exception e) {
            e.printStackTrace();
            return "⚠️ Failed to connect to Groq API: " + e.getMessage();
        }
    }
}
