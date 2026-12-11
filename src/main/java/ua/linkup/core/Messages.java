package ua.linkup.core;

import org.telegram.telegrambots.meta.api.objects.User;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/**
 * UI texts from src/main/resources/i18n/messages_{lang}.properties (UTF-8).
 * A key missing in a language falls back to English, then to the key itself.
 */
public final class Messages {

    public static final String DEFAULT_LANG = "en";
    public static final List<String> SUPPORTED = List.of("en", "uk", "de", "es");
    /** Language a user picked in /settings (null = follow the Telegram app). */
    private static volatile java.util.function.LongFunction<String> chosen = id -> null;
    private static final Map<String, Properties> bundles = new ConcurrentHashMap<>();

    private Messages() {}

    /** Language for a Telegram user: their client language if supported, otherwise English. */
    public static void useChosenLanguage(java.util.function.LongFunction<String> lookup) {
        chosen = lookup;
    }

    public static String langOf(User user) {
        if (user != null && user.getId() != null) {
            String picked = chosen.apply(user.getId());
            if (picked != null && SUPPORTED.contains(picked)) return picked;
        }
        if (user == null || user.getLanguageCode() == null) return DEFAULT_LANG;
        String code = user.getLanguageCode().toLowerCase();
        for (String lang : SUPPORTED) {
            if (code.startsWith(lang)) return lang;
        }
        return DEFAULT_LANG;
    }

    public static String get(String lang, String key) {
        String value = bundle(lang).getProperty(key);
        if (value == null && !DEFAULT_LANG.equals(lang)) value = bundle(DEFAULT_LANG).getProperty(key);
        return value != null ? value : key;
    }

    /** get() + String.format with the given arguments. */
    public static String format(String lang, String key, Object... args) {
        return String.format(get(lang, key), args);
    }

    private static Properties bundle(String lang) {
        return bundles.computeIfAbsent(lang == null ? DEFAULT_LANG : lang, Messages::load);
    }

    private static Properties load(String lang) {
        Properties props = new Properties();
        String path = "i18n/messages_" + lang + ".properties";
        try (InputStream in = Messages.class.getClassLoader().getResourceAsStream(path)) {
            if (in != null) props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + path, e);
        }
        return props;
    }
}
