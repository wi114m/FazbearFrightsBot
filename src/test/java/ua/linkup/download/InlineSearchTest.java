package ua.linkup.download;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.telegram.telegrambots.meta.api.methods.AnswerInlineQuery;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.inlinequery.InlineQuery;
import org.telegram.telegrambots.meta.api.objects.inlinequery.inputmessagecontent.InputTextMessageContent;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.InlineQueryResultArticle;
import org.telegram.telegrambots.meta.api.objects.inlinequery.result.cached.InlineQueryResultCachedAudio;
import ua.linkup.core.UserSettings;
import ua.linkup.storage.Database;
import ua.linkup.storage.FileCacheDao;
import ua.linkup.storage.SettingsDao;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class InlineSearchTest {

    @TempDir File dir;
    Database db;
    FileCacheDao cache;
    UserSettings settings;
    final AtomicBoolean noPower = new AtomicBoolean();
    final List<String> searched = new ArrayList<>();

    @BeforeEach
    void open() throws Exception {
        db = new Database(new File(dir, "bot.db").getPath());
        cache = new FileCacheDao(db);
        settings = new UserSettings(new SettingsDao(db));
    }

    @AfterEach
    void close() { db.close(); }

    InlineSearch inline() {
        return new InlineSearch(null, null, cache, settings, noPower::get, q -> {
            searched.add(q);
            List<YouTubeSong> songs = new ArrayList<>();
            songs.add(new YouTubeSong("Song \"One\"", "dQw4w9WgXcQ", "Artist", null, null));
            songs.add(new YouTubeSong("Two", "abcdefghijk", "B", null, null));
            songs.add(new YouTubeSong("Bad id", "x y", "C", null, null));
            for (int i = 0; i < 20; i++) songs.add(new YouTubeSong("More " + i, "id_more_" + i + "xx", "D", null, null));
            return songs;
        });
    }

    static InlineQuery query(String text) {
        InlineQuery q = new InlineQuery();
        q.setId("q1");
        q.setQuery(text);
        User u = new User(7L, "U", false);
        u.setLanguageCode("uk");
        q.setFrom(u);
        return q;
    }

    @Test
    void cachedTracksAreRealAudioOthersLinkToTheBot() {
        cache.put(DownloadService.songKey("dQw4w9WgXcQ", "mp3"), "AUDIO_FILE", "audio");
        AnswerInlineQuery answer = inline().build(query("  rick astley "));
        assertEquals(List.of("rick astley"), searched);
        assertEquals(InlineSearch.MAX_RESULTS, answer.getResults().size(), "a broken id is skipped, the rest is capped");

        InlineQueryResultCachedAudio first = (InlineQueryResultCachedAudio) answer.getResults().get(0);
        assertEquals("AUDIO_FILE", first.getAudioFileId());

        InlineQueryResultArticle second = (InlineQueryResultArticle) answer.getResults().get(1);
        assertEquals("Two", second.getTitle());
        assertEquals("🎵 Two — B", ((InputTextMessageContent) second.getInputMessageContent()).getMessageText());
        assertTrue(second.getReplyMarkup().getKeyboard().get(0).get(0).getUrl().endsWith("?start=song_abcdefghijk"));
        assertEquals("▶️ Слухати в боті", second.getReplyMarkup().getKeyboard().get(0).get(0).getText());
        assertTrue(answer.getIsPersonal());
    }

    @Test
    void theUsersAudioFormatPicksTheCachedFile() {
        cache.put(DownloadService.songKey("dQw4w9WgXcQ", "mp3"), "MP3", "audio");
        settings.setAudioFormat(7, "m4a");
        assertInstanceOf(InlineQueryResultArticle.class, inline().build(query("rick")).getResults().get(0));
        cache.put(DownloadService.songKey("dQw4w9WgXcQ", "m4a"), "M4A", "audio");
        assertEquals("M4A", ((InlineQueryResultCachedAudio) inline().build(query("rick")).getResults().get(0)).getAudioFileId());
    }

    @Test
    void shortQueriesAndPowerCutsDoNotSearch() {
        assertTrue(inline().build(query("a")).getResults().isEmpty());
        noPower.set(true);
        AnswerInlineQuery answer = inline().build(query("rick astley"));
        assertEquals(1, answer.getResults().size());
        assertTrue(((InlineQueryResultArticle) answer.getResults().get(0)).getTitle().startsWith("🔌"));
        assertTrue(searched.isEmpty());
    }

    @Test
    void m4aIsCachedApartFromMp3() {
        assertEquals("yt-mp3:abc", DownloadService.songKey("abc"));
        assertEquals("yt-m4a:abc", DownloadService.songKey("abc", "m4a"));
        assertEquals(DownloadService.songKey("dQw4w9WgXcQ", "m4a"), DownloadService.audioKey("https://youtu.be/dQw4w9WgXcQ", "m4a"));
        assertEquals("audio-m4a:soundcloud.com/a/b", DownloadService.audioKey("https://soundcloud.com/a/b", "m4a"));
        List<String> cmd = DownloadService.audioCommand("https://soundcloud.com/a/b", new File("w"), "m4a");
        assertEquals("ba[ext=m4a]/ba", cmd.get(cmd.indexOf("-f") + 1));
        assertEquals("m4a", cmd.get(cmd.indexOf("--audio-format") + 1));
    }
}
