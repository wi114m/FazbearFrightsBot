package ua.linkup.download;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DownloadRoutingTest {

    private static String providerFor(String url) {
        return YtDlpVideoProvider.defaults().stream()
                .filter(p -> p.supports(url)).map(DownloadProvider::name).findFirst().orElse(null);
    }

    @Test
    void routesLinksToProviders() {
        assertEquals("tiktok", providerFor("https://vt.tiktok.com/ZSbtLWm7E/"));
        assertEquals("instagram", providerFor("https://www.instagram.com/reel/abc/"));
        assertEquals("twitter", providerFor("https://x.com/u/status/1"));
        assertEquals("reddit", providerFor("https://redd.it/abc"));
        assertEquals("pinterest", providerFor("https://pin.it/abc"));
        assertEquals("youtube", providerFor("https://www.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertEquals("youtube", providerFor("https://youtu.be/dQw4w9WgXcQ?si=abc"));
        assertEquals("youtube", providerFor("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD1"));
        assertEquals("youtube-shorts", providerFor("https://youtube.com/shorts/dQw4w9WgXcQ"));
        assertEquals("soundcloud", providerFor("https://soundcloud.com/artist/track"));
        assertEquals("twitch", providerFor("https://clips.twitch.tv/FunnyClip"));
        assertEquals("twitch", providerFor("https://www.twitch.tv/streamer/clip/FunnyClip"));
        assertNull(providerFor("https://www.twitch.tv/streamer"), "live streams are not downloaded");
        assertNull(providerFor("https://vimeo.com/123"), "vimeo needs a login now");
        assertEquals("facebook", providerFor("https://fb.watch/abc/"));
        assertNull(providerFor("https://www.youtube.com/@channel"), "a channel page is not a video");
        assertNull(providerFor("https://box.com/x"));
    }

    @Test
    void commandEndsWithSeparatorThenUrl() {
        List<String> cmd = new YtDlpVideoProvider("t", "tiktok.com").command("https://tiktok.com/x", new File("work"), null);
        assertEquals("--", cmd.get(cmd.size() - 2));
        assertEquals("https://tiktok.com/x", cmd.get(cmd.size() - 1));
        assertFalse(cmd.contains("-x"), "links download as video, not mp3");
        assertTrue(cmd.contains("--max-filesize") && cmd.contains("!is_live"), cmd.toString());
    }

    @Test
    void audioCommandIsMp3WithLimits() {
        List<String> cmd = DownloadService.audioCommand("https://soundcloud.com/a/b", new File("work"));
        assertEquals("--", cmd.get(cmd.size() - 2));
        assertTrue(cmd.contains("-x") && cmd.contains("mp3") && cmd.contains("--no-playlist"), cmd.toString());
        assertTrue(cmd.stream().anyMatch(a -> a.startsWith("!is_live & duration <? ")), cmd.toString());
    }

    @Test
    void youtubeIds() {
        assertEquals("dQw4w9WgXcQ", Links.youtubeId("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=10"));
        assertEquals("dQw4w9WgXcQ", Links.youtubeId("https://m.youtube.com/watch?feature=share&v=dQw4w9WgXcQ"));
        assertEquals("dQw4w9WgXcQ", Links.youtubeId("https://youtu.be/dQw4w9WgXcQ"));
        assertEquals("dQw4w9WgXcQ", Links.youtubeId("https://www.youtube.com/live/dQw4w9WgXcQ?si=x"));
        assertTrue(Links.isYoutubeShort("https://www.youtube.com/shorts/dQw4w9WgXcQ"));
        assertFalse(Links.isYoutubeShort("https://youtu.be/dQw4w9WgXcQ"));
        assertNull(Links.youtubeId("https://www.youtube.com/watch?v=short"));
        assertNull(Links.youtubeId("https://notyoutube.com/watch?v=dQw4w9WgXcQ"));
    }

    @Test
    void cacheKeysIgnoreTrackingButKeepContent() {
        assertEquals(DownloadService.videoKey("https://www.tiktok.com/@u/video/123?is_from_webapp=1&sender=x"),
                DownloadService.videoKey("https://tiktok.com/@u/video/123/"));
        assertEquals("video:instagram.com/reel/abc", DownloadService.videoKey("https://www.instagram.com/reel/abc/?igsh=xyz"));
        assertEquals("video:facebook.com/watch?v=42", DownloadService.videoKey("https://m.facebook.com/watch?v=42&ref=share"));
        // a YouTube link and the same track from search share one cached mp3
        assertEquals(DownloadService.songKey("dQw4w9WgXcQ"),
                DownloadService.audioKey("https://youtu.be/dQw4w9WgXcQ?si=abc"));
        assertNotEquals(DownloadService.videoKey("https://tiktok.com/@u/video/1"),
                DownloadService.audioKey("https://tiktok.com/@u/video/1"));
    }

    @Test
    void largestFileSkipsTempFiles(@TempDir File dir) throws Exception {
        Files.writeString(new File(dir, "Song - Artist.mp3").toPath(), "x".repeat(10));
        Files.writeString(new File(dir, "Song - Artist.webp").toPath(), "x".repeat(100));
        Files.writeString(new File(dir, "Song - Artist.mp3.part").toPath(), "x".repeat(100));
        assertEquals("Song - Artist.mp3", DownloadService.largestFile(dir).getName());
    }

    @Test
    void findsFileWhoseExtensionYtDlpChanged(@TempDir File dir) throws Exception {
        File expected = new File(dir, "download_1.mp4");
        Files.writeString(new File(dir, "download_1.mp4.mp3").toPath(), "audio");
        Files.writeString(new File(dir, "download_1.webp").toPath(), "thumb");
        assertEquals("download_1.mp4.mp3", DownloadService.findDownloadedFile(expected).getName());
    }

    @Test
    void noFileMeansNull(@TempDir File dir) {
        assertNull(DownloadService.findDownloadedFile(new File(dir, "download_2.mp4")));
    }
}
