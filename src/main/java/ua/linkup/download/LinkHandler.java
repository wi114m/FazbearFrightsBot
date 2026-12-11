package ua.linkup.download;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;
import ua.linkup.core.Config;
import ua.linkup.core.Messages;
import ua.linkup.core.Tasks;
import ua.linkup.core.Telegram;
import ua.linkup.media.Converter;
import ua.linkup.security.InputValidator;

import java.security.SecureRandom;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Links in messages: picks the provider, sends a cached copy if the link was downloaded
 * before, otherwise queues the download. Videos get a "🎵 Audio only" button.
 */
public class LinkHandler {

    static final String AUDIO_PREFIX = "AUDIO_";
    /** "VQ_720_token": the same link again, no higher than 720p. */
    static final String QUALITY_PREFIX = "VQ_";
    static final int[] QUALITIES = {360, 480, 720, 1080};
    /** 720p is what a link gives without a choice; it shares its cache key (no height) with that. */
    static final int DEFAULT_QUALITY = 720;
    static final String TICK = "✅ ";
    /** Remembered links behind "audio only" buttons; older buttons answer "expired". */
    private static final int MAX_AUDIO_BUTTONS = 5000;

    private final Telegram tg;
    private final Tasks tasks;
    private final DownloadService downloads;
    private final List<DownloadProvider> providers;
    private final ua.linkup.core.UserSettings settings;
    private final SecureRandom random = new SecureRandom();
    /** Callback data is limited to 64 bytes, so the button carries a short token, not the URL. */
    private final Map<String, String> audioLinks = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_AUDIO_BUTTONS;
                }
            });

    public LinkHandler(Telegram tg, Tasks tasks, DownloadService downloads, List<DownloadProvider> providers) {
        this(tg, tasks, downloads, providers, null);
    }

    public LinkHandler(Telegram tg, Tasks tasks, DownloadService downloads, List<DownloadProvider> providers,
                       ua.linkup.core.UserSettings settings) {
        this.settings = settings;
        this.tg = tg;
        this.tasks = tasks;
        this.downloads = downloads;
        this.providers = providers;
    }

    /**
     * Handles a message that contains a supported link (or an explicit http link we do not support).
     * Returns false if the text has no link: then it is a song search.
     */
    public boolean handle(String text, long userId, long chatId, String lang) {
        String url = InputValidator.extractUrl(text);
        if (url == null) return false;
        DownloadProvider provider = providers.stream().filter(p -> p.supports(url)).findFirst().orElse(null);
        if (provider == null) {
            // "vm.tiktok.com/x"-style text without http may still be a song title: search then
            if (!InputValidator.containsHttpUrl(text)) return false;
            tg.send(chatId, Messages.get(lang, "unsupported_link"));
            return true;
        }
        if (provider.name().equals("twitter") && url.matches(".*\\.(jpg|jpeg|png|gif|webp)(\\?.*)?$")) {
            tg.send(chatId, Messages.get(lang, "twitter_image"));
            return true;
        }

        if (provider.audio()) {
            queueAudio(provider.name(), userId, chatId, url, lang);
            return true;
        }
        queueVideo(provider, userId, chatId, url, lang, settings != null ? settings.quality(userId) : null, null);
        return true;
    }

    /** replaceId: the video message whose quality button was pressed (the new quality goes into it), or null. */
    private void queueVideo(DownloadProvider provider, long userId, long chatId, String url, String lang, Integer maxHeight,
                            Integer replaceId) {
        InlineKeyboardMarkup buttons = videoButtons(url, lang, maxHeight);
        if (downloads.sendCached(DownloadService.videoKey(url, maxHeight), userId, chatId, provider.name(), url, buttons, replaceId)) return;
        tasks.heavy(provider.name(), chatId, lang,
                () -> downloads.downloadVideo(provider, userId, chatId, url, lang, buttons, maxHeight, replaceId));
    }

    /** "VQ_720_abc" -> {720, "abc"}, or null. */
    static Object[] parseQuality(String data) {
        if (data == null || !data.startsWith(QUALITY_PREFIX)) return null;
        String[] parts = data.substring(QUALITY_PREFIX.length()).split("_", 2);
        if (parts.length != 2 || !parts[0].matches("\\d{3,4}")) return null;
        return new Object[]{Integer.parseInt(parts[0]), parts[1]};
    }

    /** True if the callback is an "audio only" button; then it is handled here. */
    public boolean handleCallback(CallbackQuery callback, String lang) {
        String data = callback.getData();
        Object[] quality = parseQuality(data);
        if (quality != null) {
            String url = audioLinks.get((String) quality[1]);
            DownloadProvider provider = url == null ? null
                    : providers.stream().filter(p -> p.supports(url)).findFirst().orElse(null);
            if (provider == null) {
                tg.answerCallback(callback.getId(), Messages.get(lang, "callback_expired"));
                return true;
            }
            int height = (Integer) quality[0];
            Message video = callback.getMessage();
            if (isTicked(video, data)) {
                tg.answerCallback(callback.getId(), Messages.format(lang, "quality_same", height));
                return true;
            }
            tg.answerCallback(callback.getId(), Messages.get(lang, "callback_downloading"));
            queueVideo(provider, callback.getFrom().getId(), video.getChatId(), url, lang,
                    height == DEFAULT_QUALITY ? null : height, video.hasVideo() ? video.getMessageId() : null);
            return true;
        }
        if (data == null || !data.startsWith(AUDIO_PREFIX)) return false;
        String url = audioLinks.get(data.substring(AUDIO_PREFIX.length()));
        long chatId = callback.getMessage().getChatId();
        if (url == null) {
            tg.answerCallback(callback.getId(), Messages.get(lang, "callback_expired"));
            return true;
        }
        tg.answerCallback(callback.getId(), Messages.get(lang, "callback_downloading"));
        queueAudio("audio", callback.getFrom().getId(), chatId, url, lang);
        return true;
    }

    private void queueAudio(String source, long userId, long chatId, String url, String lang) {
        String format = settings != null ? settings.audioFormat(userId) : "mp3";
        if (downloads.sendCached(DownloadService.audioKey(url, format), userId, chatId, source, url, null)) return;
        tasks.heavy(source, chatId, lang, () -> downloads.downloadAudio(source, userId, chatId, url, lang, format));
    }

    /** True if the pressed button is the ticked one: the video already is in that quality. */
    static boolean isTicked(Message message, String data) {
        if (message == null || message.getReplyMarkup() == null) return false;
        return message.getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .anyMatch(b -> data.equals(b.getCallbackData()) && b.getText() != null && b.getText().startsWith(TICK));
    }

    /** "🎵 Audio only", "🎞 GIF" and a row of qualities under a video; the current quality is ticked. */
    InlineKeyboardMarkup videoButtons(String url, String lang, Integer maxHeight) {
        String token = Long.toString(random.nextLong() & Long.MAX_VALUE, 36);
        audioLinks.put(token, url);
        int current = maxHeight != null ? maxHeight : DEFAULT_QUALITY;
        List<InlineKeyboardButton> qualities = new java.util.ArrayList<>();
        for (int q : QUALITIES) {
            qualities.add(InlineKeyboardButton.builder().text((q == current ? TICK : "") + q + "p")
                    .callbackData(QUALITY_PREFIX + q + "_" + token).build());
        }
        List<InlineKeyboardButton> first = new java.util.ArrayList<>();
        first.add(InlineKeyboardButton.builder().text(Messages.get(lang, "btn_audio_only")).callbackData(AUDIO_PREFIX + token).build());
        if (Config.FEATURE_CONVERTERS) {
            first.add(InlineKeyboardButton.builder().text(Messages.get(lang, "btn_conv_gif"))
                    .callbackData(Converter.GIF_FROM_MESSAGE).build());
        }
        return InlineKeyboardMarkup.builder().keyboardRow(first).keyboardRow(qualities).build();
    }
}
