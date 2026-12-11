package ua.linkup.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import ua.linkup.storage.Database;
import ua.linkup.storage.SettingsDao;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {

    @TempDir File dir;
    Database db;

    @BeforeEach
    void open() throws Exception { db = new Database(new File(dir, "bot.db").getPath()); }

    @AfterEach
    void close() {
        Messages.useChosenLanguage(id -> null);
        db.close();
    }

    static User user(long id, String telegramLang) {
        User u = new User(id, "U", false);
        u.setLanguageCode(telegramLang);
        return u;
    }

    @Test
    void choicesAreStoredAndDefaultsStayNull() {
        UserSettings s = new UserSettings(new SettingsDao(db));
        assertNull(s.lang(1));
        assertNull(s.quality(1));
        assertEquals("mp3", s.audioFormat(1));

        s.setLang(1, "de");
        s.setQuality(1, 480);
        s.setAudioFormat(1, "m4a");
        UserSettings reread = new UserSettings(new SettingsDao(db));
        assertEquals("de", reread.lang(1));
        assertEquals(480, reread.quality(1));
        assertEquals("m4a", reread.audioFormat(1));

        // 720p and mp3 are the defaults: stored as null so the cache is shared with everyone
        s.setQuality(1, 720);
        s.setAudioFormat(1, "mp3");
        s.setLang(1, "xx");
        assertEquals(SettingsDao.Prefs.DEFAULT, new SettingsDao(db).get(1));
        s.setQuality(1, 999);
        assertNull(s.quality(1), "unknown qualities are ignored");
    }

    @Test
    void chosenLanguageWinsOverTheTelegramApp() {
        UserSettings s = new UserSettings(new SettingsDao(db));
        Messages.useChosenLanguage(s::lang);
        assertEquals("uk", Messages.langOf(user(5, "uk")));
        s.setLang(5, "es");
        assertEquals("es", Messages.langOf(user(5, "uk")));
        assertEquals("en", Messages.langOf(user(6, "fr")), "others are untouched");
        s.setLang(5, null);
        assertEquals("uk", Messages.langOf(user(5, "uk")));
    }

    static class MenuTelegram extends FakeTelegram {
        final List<InlineKeyboardMarkup> menus = new ArrayList<>();
        @Override public Message sendWithMarkup(long chatId, String text, InlineKeyboardMarkup markup) {
            sent.add(text);
            menus.add(markup);
            return null;
        }
    }

    static CallbackQuery click(long userId, String data) {
        CallbackQuery cb = new CallbackQuery();
        cb.setId("cb");
        cb.setData(data);
        cb.setFrom(user(userId, "en"));
        Message m = new Message();
        m.setChat(new Chat(userId, "private"));
        m.setMessageId(3);
        cb.setMessage(m);
        return cb;
    }

    @Test
    void menuSavesChoicesAndAnswersInTheNewLanguage() {
        UserSettings s = new UserSettings(new SettingsDao(db));
        Messages.useChosenLanguage(s::lang);
        MenuTelegram tg = new MenuTelegram();
        SettingsMenu menu = new SettingsMenu(tg, s);

        menu.show(9, 9, "en");
        assertEquals("⚙️ Settings\n\n🌐 Language: Same as Telegram\n🎬 Video quality: 720p\n🎵 Audio format: mp3", tg.sent.get(0));
        assertEquals(3, tg.menus.get(0).getKeyboard().size());

        assertTrue(menu.handleCallback(click(9, "SET_Q_1080")));
        assertTrue(menu.handleCallback(click(9, "SET_A_m4a")));
        assertTrue(menu.handleCallback(click(9, "SET_L_uk")));
        assertEquals("✅ Збережено", tg.callbacks.get(tg.callbacks.size() - 1), "the popup is already in Ukrainian");
        assertEquals(1080, s.quality(9));
        assertEquals("m4a", s.audioFormat(9));
        assertTrue(menu.summary(9, "uk").contains("🇺🇦 Українська") && menu.summary(9, "uk").contains("1080p"));

        assertFalse(menu.handleCallback(click(9, "SONG_x")), "other buttons are not ours");
    }
}
