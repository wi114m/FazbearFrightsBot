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
    void missingKeyFallsBackToEnglishThenKey() {
        // de has no bg_caption
        assertEquals(Messages.get("en", "bg_caption"), Messages.get("de", "bg_caption"));
        assertEquals("no_such_key", Messages.get("uk", "no_such_key"));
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
