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
        assertNull(providerFor("https://www.youtube.com/watch?v=abc"));
        assertNull(providerFor("https://box.com/x"));
    }

    @Test
    void commandEndsWithSeparatorThenUrl() {
        List<String> cmd = new YtDlpVideoProvider("t", "tiktok.com").command("https://tiktok.com/x", new File("out.mp4"));
        assertEquals("--", cmd.get(cmd.size() - 2));
        assertEquals("https://tiktok.com/x", cmd.get(cmd.size() - 1));
        assertFalse(cmd.contains("-x"), "links download as video, not mp3");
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
