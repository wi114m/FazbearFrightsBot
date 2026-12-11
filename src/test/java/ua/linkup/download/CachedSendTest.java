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
        Integer replacedMessage;
        @Override public boolean sendCached(long chatId, String fileId, String kind, InlineKeyboardMarkup markup) {
            lastFileId = fileId;
            return accept;
        }
        @Override public boolean replaceCachedVideo(long chatId, int messageId, String fileId, InlineKeyboardMarkup markup) {
            lastFileId = fileId;
            replacedMessage = messageId;
            return accept;
        }
    }

    @Test
    void anotherQualityGoesIntoThePressedMessage(@TempDir File dir) throws Exception {
        try (Database db = new Database(new File(dir, "bot.db").getPath())) {
            CachingTelegram tg = new CachingTelegram();
            FileCacheDao cache = new FileCacheDao(db);
            DownloadService downloads = new DownloadService(tg, dir, new DownloadDao(db), cache);
            String url = "https://www.tiktok.com/@u/video/1";
            cache.put(DownloadService.videoKey(url, 480), "FILE_480", "video");

            assertTrue(downloads.sendCached(DownloadService.videoKey(url, 480), 1, 1, "tiktok", url, null, 42));
            assertEquals(42, tg.replacedMessage);
            assertEquals("FILE_480", tg.lastFileId);

            tg.replacedMessage = null;
            assertTrue(downloads.sendCached(DownloadService.videoKey(url, 480), 1, 1, "tiktok", url, null, null));
            assertNull(tg.replacedMessage, "a new link is a new message");
        }
    }

    @Test
    void videoButtonsTickTheCurrentQualityAndOfferGif() {
        LinkHandler links = new LinkHandler(new FakeTelegram(), null, null, java.util.List.of());
        InlineKeyboardMarkup buttons = links.videoButtons("https://tiktok.com/@u/video/1", "en", 480);
        var first = buttons.getKeyboard().get(0);
        assertEquals("🎵 Audio only", first.get(0).getText());
        assertEquals("🎞 GIF", first.get(1).getText());
        assertEquals(ua.linkup.media.Converter.GIF_FROM_MESSAGE, first.get(1).getCallbackData());
        var qualities = buttons.getKeyboard().get(1).stream().map(b -> b.getText()).toList();
        assertEquals(java.util.List.of("360p", "✅ 480p", "720p", "1080p"), qualities);
        assertEquals("✅ 720p", links.videoButtons("https://tiktok.com/@u/video/1", "en", null).getKeyboard().get(1).get(2).getText());

        org.telegram.telegrambots.meta.api.objects.Message video = new org.telegram.telegrambots.meta.api.objects.Message();
        video.setReplyMarkup(buttons);
        String ticked = buttons.getKeyboard().get(1).get(1).getCallbackData();
        String other = buttons.getKeyboard().get(1).get(3).getCallbackData();
        assertTrue(LinkHandler.isTicked(video, ticked));
        assertFalse(LinkHandler.isTicked(video, other));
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
