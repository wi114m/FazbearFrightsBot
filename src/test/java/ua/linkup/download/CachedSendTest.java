package ua.linkup.download;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import ua.linkup.core.FakeTelegram;
import ua.linkup.storage.Database;
import ua.linkup.storage.DownloadDao;
import ua.linkup.storage.FileCacheDao;

import java.io.File;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CachedSendTest {

    static class CachingTelegram extends FakeTelegram {
        boolean accept = true;
        String lastFileId;
        @Override public boolean sendCached(long chatId, String fileId, String kind, InlineKeyboardMarkup markup) {
            lastFileId = fileId;
            return accept;
        }
    }

    @Test
    void sendsKnownFileWithoutDownloadingAndForgetsRefusedOnes(@TempDir File dir) throws Exception {
        try (Database db = new Database(new File(dir, "bot.db").getPath())) {
            CachingTelegram tg = new CachingTelegram();
            FileCacheDao cache = new FileCacheDao(db);
            DownloadDao history = new DownloadDao(db);
            DownloadService downloads = new DownloadService(tg, dir, history, cache);
            String url = "https://www.tiktok.com/@u/video/1?lang=uk";

            assertFalse(downloads.sendCached(DownloadService.videoKey(url), 1, 1, "tiktok", url, null));

            cache.put(DownloadService.videoKey("https://tiktok.com/@u/video/1"), "FILE_A", "video");
            assertTrue(downloads.sendCached(DownloadService.videoKey(url), 1, 1, "tiktok", url, null));
            assertEquals("FILE_A", tg.lastFileId);
            assertEquals(Map.of("tiktok:cache", 1), history.countBySource(0));

            tg.accept = false; // Telegram no longer knows the file_id
            assertFalse(downloads.sendCached(DownloadService.videoKey(url), 1, 1, "tiktok", url, null));
            assertNull(cache.get(DownloadService.videoKey(url)), "a refused file_id is dropped");
        }
    }
}
