package ua.linkup.core;

import org.junit.jupiter.api.Test;
import org.telegram.telegrambots.meta.api.objects.User;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class MessagesTest {

    private static User user(String languageCode) {
        User u = new User();
        u.setLanguageCode(languageCode);
        return u;
    }

    @Test
    void picksSupportedLanguageOrEnglish() {
        assertEquals("uk", Messages.langOf(user("uk")));
        assertEquals("uk", Messages.langOf(user("uk-UA")));
        assertEquals("de", Messages.langOf(user("de")));
        assertEquals("en", Messages.langOf(user("fr")));
        assertEquals("en", Messages.langOf(user(null)));
        assertEquals("en", Messages.langOf(null));
    }

    @Test
    void readsUtf8Texts() {
        assertEquals("Оберіть пісню:", Messages.get("uk", "youtube_menu"));
    }

    @Test
    void unknownKeyIsShownAsIs() {
        assertEquals("no_such_key", Messages.get("uk", "no_such_key"));
    }

    /** Every text exists in every language with the same placeholders: nobody gets English by accident. */
    @Test
    void everyLanguageHasEveryTextWithTheSamePlaceholders() throws Exception {
        Properties en = load("en");
        for (String lang : new String[]{"uk", "de", "es"}) {
            Properties p = load(lang);
            assertEquals(en.stringPropertyNames(), p.stringPropertyNames(), lang);
            for (String key : en.stringPropertyNames()) {
                assertEquals(placeholders(en.getProperty(key)), placeholders(p.getProperty(key)), lang + " " + key);
            }
        }
        for (String key : en.stringPropertyNames()) {
            assertFalse(en.getProperty(key).matches("(?s).*[\\u0400-\\u04FF].*"), "Ukrainian in English: " + key);
        }
    }

    private static java.util.List<String> placeholders(String text) {
        java.util.List<String> found = new java.util.ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("%[sd%]").matcher(text);
        while (m.find()) found.add(m.group());
        return found;
    }

    private Properties load(String lang) throws Exception {
        Properties p = new Properties();
        try (var in = getClass().getClassLoader().getResourceAsStream("i18n/messages_" + lang + ".properties")) {
            assertNotNull(in, lang);
            p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        return p;
    }

    @Test
    void formatsArguments() {
        assertEquals("⏳ Завантаження: 50%", Messages.format("uk", "downloading", "50%"));
    }

    @Test
    void everyLanguageHasTheStartText() throws Exception {
        for (String lang : new String[]{"en", "uk", "de", "es"}) {
            Properties p = new Properties();
            try (var in = getClass().getClassLoader().getResourceAsStream("i18n/messages_" + lang + ".properties")) {
                assertNotNull(in, lang);
                p.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            assertTrue(p.getProperty("start").contains("Fazbear"), lang);
        }
    }
}
