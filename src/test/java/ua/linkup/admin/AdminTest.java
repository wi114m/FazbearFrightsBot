package ua.linkup.admin;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import ua.linkup.core.FakeTelegram;
import ua.linkup.storage.Database;
import ua.linkup.storage.DownloadDao;
import ua.linkup.storage.UserDao;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AdminTest {

    @TempDir File dir;
    Database db;
    UserDao users;

    static class RecordingTelegram extends FakeTelegram {
        final List<String> edits = new ArrayList<>();
        @Override public Message sendWithMarkup(long chatId, String text, InlineKeyboardMarkup markup) { sent.add(text); return null; }
        @Override public void editQuietly(long chatId, Integer messageId, String text) { edits.add(text); }
    }

    @BeforeEach
    void open() throws Exception {
        db = new Database(new File(dir, "bot.db").getPath());
        users = new UserDao(db);
    }

    @AfterEach
    void close() { db.close(); }

    @Test
    void parsesCommandsWithBotNameAndMultilineArguments() {
        assertEquals("/ban", AdminCommands.command("/ban@LinkUpBot 123"));
        assertEquals("/stats", AdminCommands.command("/STATS"));
        assertEquals("123", AdminCommands.argument("/ban 123"));
        assertEquals("Привіт!\nДругий рядок", AdminCommands.argument("/broadcast Привіт!\nДругий рядок"));
        assertEquals("line", AdminCommands.argument("/broadcast\nline"));
        assertEquals("", AdminCommands.argument("/broadcast"));
    }

    @Test
    void banFlagsAndBroadcastRecipients() {
        users.touch(1, "ann", "Ann", "uk");
        users.touch(2, "bob", "Bob", "en");
        users.touch(3, null, "Cat", "en");
        assertEquals(2L, users.findIdByUsername("@BOB"));
        assertTrue(users.setBanned(2, true));
        assertFalse(users.setBanned(99, true), "unknown users cannot be banned");
        users.markBlocked(3);
        assertEquals(List.of(1L), users.broadcastRecipients());
        assertEquals(1, users.countBanned());
        assertEquals(1, users.countBlocked());

        users.touch(3, null, "Cat", "en"); // wrote again: unblocked the bot
        assertEquals(List.of(1L, 3L), users.broadcastRecipients());
        assertEquals("Bob (@bob) [2]", users.describe(2));
    }

    @Test
    void broadcastNeedsConfirmationFromTheSameAdmin() {
        users.touch(1, "ann", "Ann", "uk");
        RecordingTelegram tg = new RecordingTelegram();
        List<Runnable> started = new ArrayList<>();
        Broadcast b = new Broadcast(tg, users, started::add);

        b.prepare(42, 42, "Новина");
        assertTrue(tg.sent.get(0).contains("1 користувачів") && tg.sent.get(0).endsWith("Новина"), tg.sent.toString());

        // another admin's click does nothing for this text
        assertTrue(b.handleCallback(click(43, Broadcast.YES)));
        assertTrue(started.isEmpty());

        assertTrue(b.handleCallback(click(42, Broadcast.NO)));
        assertEquals("❌ Розсилку скасовано.", tg.edits.get(0));
        assertTrue(b.handleCallback(click(42, Broadcast.YES)));
        assertTrue(started.isEmpty(), "a cancelled broadcast cannot be sent");

        b.prepare(42, 42, "Новина 2");
        assertTrue(b.handleCallback(click(42, Broadcast.YES)));
        assertEquals(1, started.size());
    }

    static CallbackQuery click(long userId, String data) {
        CallbackQuery cb = new CallbackQuery();
        cb.setId("cb");
        cb.setData(data);
        cb.setFrom(new User(userId, "Admin", false));
        Message m = new Message();
        m.setChat(new org.telegram.telegrambots.meta.api.objects.Chat(userId, "private"));
        m.setMessageId(7);
        cb.setMessage(m);
        return cb;
    }

    @Test
    void statsShowUsersAndTopSources() {
        users.touch(1, "ann", "Ann", "uk");
        users.touch(2, "bob", "Bob", "en");
        DownloadDao d = new DownloadDao(db);
        d.record(1L, 1, "tiktok", "u", true, 2L * 1048576, 1000);
        d.record(2L, 2, "tiktok:cache", "u", true, null, 0);
        d.record(2L, 2, "youtube-music", "u", true, 1048576L, 1000);
        d.record(2L, 2, "reddit", "u", false, null, 1000);
        String report = new StatsReport(users, d).render();
        assertTrue(report.contains("👥 Користувачі: 2"), report);
        assertTrue(report.contains("3 ✅, 1 ❌, з кешу 1, 3.0 МБ"), report);
        assertTrue(report.contains("1. tiktok — 2"), report);
    }

    @Test
    void ytDlpUpdateOutputIsSummarised() {
        assertEquals("вже остання версія", YtDlpUpdater.summarize("Current version: stable@2026.12.06\nyt-dlp is up to date (stable@2026.12.06)\n"));
        assertEquals("Updated yt-dlp to stable@2026.12.10", YtDlpUpdater.summarize("Current version: x\nUpdated yt-dlp to stable@2026.12.10\n"));
        assertTrue(YtDlpUpdater.summarize("ERROR: You installed yt-dlp with pip or using the wheel from PyPi; Use that to update")
                .startsWith("ERROR"));
        assertEquals("Successfully installed yt-dlp-2026.12.10", YtDlpUpdater.summarize("Collecting yt-dlp\nSuccessfully installed yt-dlp-2026.12.10"));
    }

    @Test
    void durationsReadWell() {
        assertEquals("5 хв", ServerStatus.duration(5 * 60_000));
        assertEquals("2 год 3 хв", ServerStatus.duration((2 * 60 + 3) * 60_000));
        assertEquals("3 д 4 год", ServerStatus.duration(((3 * 24) + 4) * 3_600_000L));
    }
}
