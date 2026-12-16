package ua.linkup.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bot configuration. Values come from process environment variables first,
 * then from a .env file (path from ENV_FILE, default ./.env).
 * Nothing secret is hardcoded here: see .env.example for every key.
 */
public final class Config {

    private static final Map<String, String> fileValues = loadEnvFile();

    // --- Telegram ---
    public static final String BOT_TOKEN = required("BOT_TOKEN");
    public static final String BOT_USERNAME = required("BOT_USERNAME");
    public static final Set<Long> ADMIN_IDS = parseIds(get("ADMIN_IDS", ""));

    // --- YouTube Data API v3 (music search); search is disabled when empty ---
    public static final String YOUTUBE_API_KEY = get("YOUTUBE_API_KEY", "");

    // --- Mandatory channel subscription ---
    public static final boolean REQUIRE_SUBSCRIPTION = flag("REQUIRE_SUBSCRIPTION", true);
    public static final String CHANNEL_ID = get("CHANNEL_ID", "");
    public static final String CHANNEL_URL = get("CHANNEL_URL", "");

    // --- External tools (plain names are resolved through PATH) ---
    public static final String YT_DLP_PATH = get("YT_DLP_PATH", "yt-dlp");
    public static final String FFMPEG_PATH = get("FFMPEG_PATH", "ffmpeg");
    public static final String REMBG_PATH = get("REMBG_PATH", "rembg");
    /** gallery-dl: photo posts and galleries (TikTok photos, X pictures, Reddit, Pinterest) that yt-dlp cannot get. */
    public static final String GALLERY_DL_PATH = get("GALLERY_DL_PATH", "gallery-dl");
    public static final String PYTHON_PATH = get("PYTHON_PATH", isWindows() ? "python" : "python3");
    public static final String GEN_SCRIPT_PATH = get("GEN_SCRIPT_PATH", "scripts/gen.py");
    public static final String REALESRGAN_PATH = get("REALESRGAN_PATH", "");
    public static final String DOWNLOADS_DIR = get("DOWNLOADS_DIR", "downloads");
    /** Bot API endpoint; point it at a Local Bot API Server (2 GB uploads) when one runs. */
    public static final String TELEGRAM_API_URL = withSlash(get("TELEGRAM_API_URL", "https://api.telegram.org/"));

    /** SQLite file: users, download history, Telegram file_id cache. */
    public static final String DB_PATH = get("DB_PATH", "data/bot.db");
    /** Leftover files in DOWNLOADS_DIR older than this are removed by the hourly sweeper. */
    public static final long DOWNLOADS_MAX_AGE_HOURS = number("DOWNLOADS_MAX_AGE_HOURS", 6);
    // --- Limits for users ---
    /** Tracks longer than this are not downloaded as mp3 (they would not fit into 50 MB). */
    public static final long MAX_AUDIO_MINUTES = number("MAX_AUDIO_MINUTES", 40);
    /** Requests (links, searches, photo tools) a user may send per minute; admins are not limited. */
    public static final long RATE_LIMIT_PER_MINUTE = number("RATE_LIMIT_PER_MINUTE", 8);
    /** Heavy tasks one chat may have running or queued at once, so one person cannot fill the queue. */
    public static final long MAX_TASKS_PER_CHAT = number("MAX_TASKS_PER_CHAT", 3);

    // --- yt-dlp updates ---
    /** Update yt-dlp once a day (sites break its extractors often). */
    public static final boolean YTDLP_AUTO_UPDATE = flag("YTDLP_AUTO_UPDATE", true);
    /** Update command for a pip install, e.g. "/opt/linkup/venv/bin/pip install -U yt-dlp"; empty = "yt-dlp -U". */
    public static final String YTDLP_UPDATE_COMMAND = get("YTDLP_UPDATE_COMMAND", "");

    // --- Power outages ---
    /** auto = detect (Linux sysfs / Windows); mains or battery = pretend, for tests. */
    public static final String POWER_OVERRIDE = get("POWER_OVERRIDE", "auto");
    /** How often the power source is checked and the heartbeat written. */
    public static final long POWER_CHECK_SECONDS = number("POWER_CHECK_SECONDS", 30);
    /** A message older than this when it arrives was sent while the bot was unreachable. */
    public static final long STALE_MESSAGE_SECONDS = number("STALE_MESSAGE_SECONDS", 120);
    /** Time zone for the times shown to users (outage start/end). */
    public static final String TIMEZONE = get("TIMEZONE", "Europe/Kyiv");
    /** Tell ADMIN_IDS when the power goes out or comes back, at low battery and when the bot is back online. */
    public static final boolean POWER_ALERTS = flag("POWER_ALERTS", true);
    /** Battery levels (percent) that trigger a warning to admins while on battery. */
    public static final String POWER_WARN_PERCENT = get("POWER_WARN_PERCENT", "50,25,15");
    /** On battery at or below this level the server is powered off cleanly; 0 = never. */
    public static final long POWER_SHUTDOWN_PERCENT = number("POWER_SHUTDOWN_PERCENT", isWindows() ? 0 : 7);
    /** How the server is powered off (needs the polkit rule that install.sh adds). */
    public static final String POWER_SHUTDOWN_COMMAND = get("POWER_SHUTDOWN_COMMAND", "systemctl poweroff");
    /**
     * Sleep with an RTC alarm instead of powering off, so the server comes back by itself after
     * a power cut (linkup-sleep.service from install.sh). Empty = off: power off on low battery instead.
     */
    public static final String POWER_SLEEP_COMMAND = get("POWER_SLEEP_COMMAND",
            isWindows() ? "" : "systemctl start linkup-sleep.service");
    /** Without power and internet, sleep after this many minutes. */
    public static final long POWER_SLEEP_AFTER_MINUTES = number("POWER_SLEEP_AFTER_MINUTES", 3);
    /** Without power but with internet, keep serving down to this battery level, then sleep. */
    public static final long POWER_SLEEP_BATTERY_PERCENT = number("POWER_SLEEP_BATTERY_PERCENT", 20);
    /** While asleep without power, wake this often to check for power (linkup-sleep reads it too). */
    public static final long POWER_WAKE_MINUTES = number("POWER_WAKE_MINUTES", 10);

    // --- Heavy-task queue (yt-dlp, ffmpeg, rembg, Stable Diffusion) ---
    /** Heavy tasks running at once; 2 fits a 2-core / 4 GB server. */
    public static final long MAX_HEAVY_TASKS = number("MAX_HEAVY_TASKS", 2);
    /** Tasks that may wait in line; beyond this the user is told the bot is busy. */
    public static final long MAX_QUEUED_TASKS = number("MAX_QUEUED_TASKS", 20);
    /** A task running longer than this is stopped and its processes are killed. */
    public static final long TASK_TIMEOUT_MINUTES = number("TASK_TIMEOUT_MINUTES", 10);

    /** How long a positive channel-subscription check is trusted before asking Telegram again. */
    public static final long SUBSCRIPTION_CACHE_MINUTES = number("SUBSCRIPTION_CACHE_MINUTES", 10);

    // --- Feature flags ---
    /** Stable Diffusion is far too heavy for the home server: off unless enabled. */
    public static final boolean FEATURE_IMAGINE = flag("FEATURE_IMAGINE", false);
    /** Real-ESRGAN needs a working Vulkan driver: off unless enabled. */
    public static final boolean FEATURE_UPSCALE = flag("FEATURE_UPSCALE", false);
    public static final boolean FEATURE_REMOVE_BG = flag("FEATURE_REMOVE_BG", true);
    /** Video → GIF / video note / compress / mp3, voice → mp3 (ffmpeg, private chats only). */
    public static final boolean FEATURE_CONVERTERS = flag("FEATURE_CONVERTERS", true);
    /** Photo posts through gallery-dl (GALLERY_DL_PATH). */
    public static final boolean FEATURE_GALLERY = flag("FEATURE_GALLERY", true);

    private Config() {}

    private static String withSlash(String url) {
        return url.endsWith("/") ? url : url + "/";
    }

    public static boolean isAdmin(long userId) {
        return ADMIN_IDS.contains(userId);
    }

    public static boolean subscriptionCheckEnabled() {
        return REQUIRE_SUBSCRIPTION && !CHANNEL_ID.isBlank();
    }

    public static String get(String key, String def) {
        String v = System.getenv(key);
        if (v == null || v.isBlank()) v = fileValues.get(key);
        return (v == null || v.isBlank()) ? def : v.trim();
    }

    private static String required(String key) {
        String v = get(key, null);
        if (v == null) {
            throw new IllegalStateException("Missing required setting " + key
                    + ". Set it as an environment variable or in .env (see .env.example).");
        }
        return v;
    }

    private static boolean flag(String key, boolean def) {
        String v = get(key, null);
        if (v == null) return def;
        return v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("yes") || v.equalsIgnoreCase("on");
    }

    private static long number(String key, long def) {
        String v = get(key, null);
        if (v == null) return def;
        try {
            long n = Long.parseLong(v);
            if (n < 0) throw new NumberFormatException();
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalStateException(key + " must be a non-negative whole number, got: " + v);
        }
    }

    private static Set<Long> parseIds(String csv) {
        Set<Long> ids = new LinkedHashSet<>();
        for (String part : csv.split("[,;\\s]+")) {
            if (part.isBlank()) continue;
            try {
                ids.add(Long.parseLong(part.trim()));
            } catch (NumberFormatException e) {
                throw new IllegalStateException("ADMIN_IDS contains a non-numeric value: " + part);
            }
        }
        return Collections.unmodifiableSet(ids);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    /** Minimal .env parser: KEY=VALUE lines, # comments, optional quotes, optional "export ". */
    private static Map<String, String> loadEnvFile() {
        Map<String, String> values = new HashMap<>();
        String envPath = System.getenv("ENV_FILE");
        Path path = Paths.get(envPath != null && !envPath.isBlank() ? envPath : ".env");
        if (!Files.isRegularFile(path)) return values;
        try {
            List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
            for (String raw : lines) {
                String line = raw.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                if (line.startsWith("export ")) line = line.substring(7).strip();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String key = line.substring(0, eq).strip();
                String value = line.substring(eq + 1).strip();
                if (value.length() >= 2 && (value.startsWith("\"") && value.endsWith("\"")
                        || value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1);
                }
                values.put(key, value);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + path.toAbsolutePath() + ": " + e.getMessage(), e);
        }
        return values;
    }
}
