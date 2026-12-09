package ua.linkup.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StorageTest {

    @Test
    void createsSchemaAndStoresData(@TempDir File dir) throws Exception {
        String path = new File(dir, "nested/bot.db").getPath();
        try (Database db = new Database(path)) {
            UserDao users = new UserDao(db);
            users.touch(1, "void", "Void", "uk");
            users.touch(1, "void2", "Void", "en"); // update, not a second row
            users.touch(2, null, "Ann", "en");
            assertEquals(2, users.count());
            assertFalse(users.isBanned(1));

            DownloadDao downloads = new DownloadDao(db);
            downloads.record(1L, 1, "tiktok", "https://tiktok.com/x", true, 1000L, 5000);
            downloads.record(1L, 1, "tiktok", "https://tiktok.com/y", true, 1000L, 5000);
            downloads.record(2L, 2, "youtube-music", "https://youtube.com/watch?v=a", true, 5L, 100);
            downloads.record(null, 2, "reddit", "https://redd.it/z", false, null, 100);
            Map<String, Integer> bySource = downloads.countBySource(0);
            assertEquals(Map.of("tiktok", 2, "youtube-music", 1), bySource);
            assertEquals("tiktok", bySource.keySet().iterator().next());

            FileCacheDao cache = new FileCacheDao(db);
            assertNull(cache.get("yt-mp3:abc"));
            cache.put("yt-mp3:abc", "FILE1", "audio");
            cache.put("yt-mp3:abc", "FILE2", "audio");
            assertEquals(new FileCacheDao.CachedFile("FILE2", "audio"), cache.get("yt-mp3:abc"));
            cache.remove("yt-mp3:abc");
            assertNull(cache.get("yt-mp3:abc"));
        }

        // Re-opening an existing database keeps the data and does not re-run the migration
        try (Database db = new Database(path)) {
            assertEquals(2, new UserDao(db).count());
        }
    }

    @Test
    void upgradesADatabaseFromAnOlderVersion(@TempDir File dir) throws Exception {
        String path = new File(dir, "old.db").getPath();
        // a version-1 database as the bot created it before
        try (var c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + path); var st = c.createStatement()) {
            st.execute("CREATE TABLE users (id INTEGER PRIMARY KEY, username TEXT, first_name TEXT, lang TEXT, "
                    + "first_seen INTEGER NOT NULL, last_seen INTEGER NOT NULL, banned INTEGER NOT NULL DEFAULT 0)");
            st.execute("CREATE TABLE downloads (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER, chat_id INTEGER NOT NULL, "
                    + "source TEXT NOT NULL, url TEXT, ok INTEGER NOT NULL, bytes INTEGER, duration_ms INTEGER, created_at INTEGER NOT NULL)");
            st.execute("CREATE TABLE file_cache (cache_key TEXT PRIMARY KEY, file_id TEXT NOT NULL, kind TEXT NOT NULL, "
                    + "created_at INTEGER NOT NULL, hits INTEGER NOT NULL DEFAULT 0)");
            st.execute("INSERT INTO users VALUES (5, 'old', 'Old', 'uk', 1, 1, 0)");
            st.execute("PRAGMA user_version = 1");
        }
        try (Database db = new Database(path)) {
            UserDao users = new UserDao(db);
            users.markBlocked(5);
            assertEquals(1, users.countBlocked());
            assertNull(new PowerDao(db).findOpen(), "power tables exist");
        }
    }
}
