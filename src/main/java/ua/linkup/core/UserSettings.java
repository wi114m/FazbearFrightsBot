package ua.linkup.core;

import ua.linkup.storage.SettingsDao;
import ua.linkup.storage.SettingsDao.Prefs;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user choices from /settings: interface language, default video quality and audio format.
 * Read on every update, so they are cached in memory.
 */
public class UserSettings {

    /** Video heights a user can pick; DEFAULT_QUALITY is what everyone gets otherwise. */
    public static final List<Integer> QUALITIES = List.of(360, 480, 720, 1080);
    public static final int DEFAULT_QUALITY = 720;
    public static final List<String> AUDIO_FORMATS = List.of("mp3", "m4a");
    public static final String DEFAULT_AUDIO = "mp3";

    private final SettingsDao dao;
    private final Map<Long, Prefs> cache = new ConcurrentHashMap<>();

    public UserSettings(SettingsDao dao) {
        this.dao = dao;
    }

    public Prefs get(long userId) {
        return cache.computeIfAbsent(userId, dao::get);
    }

    /** Chosen language, or null to follow the Telegram app's language. */
    public String lang(long userId) { return get(userId).lang(); }

    /** Max video height, or null for the default (720p). */
    public Integer quality(long userId) { return get(userId).quality(); }

    public String audioFormat(long userId) {
        String f = get(userId).audioFormat();
        return f != null ? f : DEFAULT_AUDIO;
    }

    public void setLang(long userId, String lang) {
        String value = lang == null || !Messages.SUPPORTED.contains(lang) ? null : lang;
        save(userId, new Prefs(value, get(userId).quality(), get(userId).audioFormat()));
    }

    public void setQuality(long userId, Integer quality) {
        // The default is stored as null, so it shares the cache with everyone else's downloads
        Integer value = quality == null || quality == DEFAULT_QUALITY || !QUALITIES.contains(quality) ? null : quality;
        save(userId, new Prefs(get(userId).lang(), value, get(userId).audioFormat()));
    }

    public void setAudioFormat(long userId, String format) {
        String value = format == null || format.equals(DEFAULT_AUDIO) || !AUDIO_FORMATS.contains(format) ? null : format;
        save(userId, new Prefs(get(userId).lang(), get(userId).quality(), value));
    }

    private void save(long userId, Prefs prefs) {
        dao.put(userId, prefs);
        cache.put(userId, prefs);
    }
}
