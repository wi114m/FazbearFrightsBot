package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * /settings: one message that is edited in place. Main screen shows the current choices;
 * each row opens a list where the current option is ticked. Callback data: SET_M (main),
 * SET_L / SET_L_uk (language), SET_Q / SET_Q_480 (video quality), SET_A / SET_A_m4a (audio format).
 */
public class SettingsMenu {

    private static final Logger log = LoggerFactory.getLogger(SettingsMenu.class);

    static final String PREFIX = "SET_";
    static final String AUTO = "auto";
    static final Map<String, String> LANGUAGE_NAMES = Map.of(
            "uk", "🇺🇦 Українська", "en", "🇬🇧 English", "de", "🇩🇪 Deutsch", "es", "🇪🇸 Español");
    private static final List<String> LANGUAGE_ORDER = List.of("uk", "en", "de", "es");

    private final Telegram tg;
    private final UserSettings settings;
    private final java.util.function.LongConsumer languageChanged;

    public SettingsMenu(Telegram tg, UserSettings settings) {
        this(tg, settings, id -> { });
    }

    /** languageChanged: called with the user id after a language is picked (to translate the command menu). */
    public SettingsMenu(Telegram tg, UserSettings settings, java.util.function.LongConsumer languageChanged) {
        this.tg = tg;
        this.settings = settings;
        this.languageChanged = languageChanged;
    }

    public void show(long chatId, long userId, String lang) {
        tg.sendWithMarkup(chatId, summary(userId, lang), mainButtons(lang));
    }

    /** True if the callback is a settings button; then it is handled here. */
    public boolean handleCallback(CallbackQuery callback) {
        String data = callback.getData();
        if (data == null || !data.startsWith(PREFIX)) return false;
        long userId = callback.getFrom().getId();
        String[] parts = data.substring(PREFIX.length()).split("_", 2);
        String section = parts[0];
        String value = parts.length > 1 ? parts[1] : null;

        if (value != null) {
            switch (section) {
                case "L" -> {
                    settings.setLang(userId, AUTO.equals(value) ? null : value);
                    languageChanged.accept(userId);
                }
                case "Q" -> settings.setQuality(userId, value.matches("\\d{3,4}") ? Integer.valueOf(value) : null);
                case "A" -> settings.setAudioFormat(userId, value);
                default -> { }
            }
        }
        // After a language change the menu answers in the new language
        String lang = Messages.langOf(callback.getFrom());
        tg.answerCallback(callback.getId(), value != null ? Messages.get(lang, "settings_saved") : null);

        String text;
        InlineKeyboardMarkup buttons;
        if (value == null && section.equals("L")) {
            text = Messages.get(lang, "settings_lang");
            buttons = languageButtons(userId, lang);
        } else if (value == null && section.equals("Q")) {
            text = Messages.get(lang, "settings_quality_help");
            buttons = qualityButtons(userId, lang);
        } else if (value == null && section.equals("A")) {
            text = Messages.get(lang, "settings_audio_help");
            buttons = audioButtons(userId, lang);
        } else {
            text = summary(userId, lang);
            buttons = mainButtons(lang);
        }
        edit(callback, text, buttons);
        return true;
    }

    String summary(long userId, String lang) {
        String chosenLang = settings.lang(userId);
        Integer quality = settings.quality(userId);
        return Messages.format(lang, "settings_title",
                chosenLang == null ? Messages.get(lang, "settings_auto") : LANGUAGE_NAMES.get(chosenLang),
                (quality != null ? quality : UserSettings.DEFAULT_QUALITY) + "p",
                settings.audioFormat(userId));
    }

    private InlineKeyboardMarkup mainButtons(String lang) {
        return InlineKeyboardMarkup.builder()
                .keyboardRow(List.of(button(Messages.get(lang, "settings_lang"), PREFIX + "L")))
                .keyboardRow(List.of(button(Messages.get(lang, "settings_quality"), PREFIX + "Q")))
                .keyboardRow(List.of(button(Messages.get(lang, "settings_audio"), PREFIX + "A")))
                .build();
    }

    private InlineKeyboardMarkup languageButtons(long userId, String lang) {
        String chosen = settings.lang(userId);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        rows.add(List.of(button(tick(chosen == null) + Messages.get(lang, "settings_auto"), PREFIX + "L_" + AUTO)));
        List<InlineKeyboardButton> row = new ArrayList<>();
        for (String code : LANGUAGE_ORDER) {
            row.add(button(tick(code.equals(chosen)) + LANGUAGE_NAMES.get(code), PREFIX + "L_" + code));
            if (row.size() == 2) { rows.add(row); row = new ArrayList<>(); }
        }
        rows.add(List.of(back(lang)));
        return new InlineKeyboardMarkup(rows);
    }

    private InlineKeyboardMarkup qualityButtons(long userId, String lang) {
        Integer q = settings.quality(userId);
        int chosen = q != null ? q : UserSettings.DEFAULT_QUALITY;
        List<InlineKeyboardButton> row = new ArrayList<>();
        for (int quality : UserSettings.QUALITIES) {
            row.add(button(tick(quality == chosen) + quality + "p", PREFIX + "Q_" + quality));
        }
        return new InlineKeyboardMarkup(List.of(row, List.of(back(lang))));
    }

    private InlineKeyboardMarkup audioButtons(long userId, String lang) {
        String chosen = settings.audioFormat(userId);
        List<List<InlineKeyboardButton>> rows = new ArrayList<>();
        for (String format : UserSettings.AUDIO_FORMATS) {
            rows.add(List.of(button(tick(format.equals(chosen)) + Messages.get(lang, "settings_audio_" + format),
                    PREFIX + "A_" + format)));
        }
        rows.add(List.of(back(lang)));
        return new InlineKeyboardMarkup(rows);
    }

    private static String tick(boolean chosen) {
        return chosen ? "✅ " : "";
    }

    private static InlineKeyboardButton back(String lang) {
        return button(Messages.get(lang, "settings_back"), PREFIX + "M");
    }

    private static InlineKeyboardButton button(String text, String data) {
        return InlineKeyboardButton.builder().text(text).callbackData(data).build();
    }

    private void edit(CallbackQuery callback, String text, InlineKeyboardMarkup buttons) {
        try {
            tg.bot().execute(EditMessageText.builder()
                    .chatId(String.valueOf(callback.getMessage().getChatId()))
                    .messageId(callback.getMessage().getMessageId())
                    .text(text).replyMarkup(buttons).build());
        } catch (Exception e) {
            log.debug("Settings menu not edited: {}", e.getMessage()); // e.g. the same choice clicked twice
        }
    }
}
