package ua.linkup.download;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VideoOptionsTest {

    @Test
    void qualityLimitsTheHeightAndDefaultsTo720() {
        assertTrue(YtDlpVideoProvider.videoFormat(null).startsWith("bv*[height<=720][vcodec~='^(avc|h264)']+ba[ext=m4a]/"));
        assertTrue(YtDlpVideoProvider.videoFormat(360).contains("b[height<=360][ext=mp4]"));
        assertTrue(YtDlpVideoProvider.videoFormat(1080).endsWith("/w"), "something is better than nothing");

        List<String> cmd = new YtDlpVideoProvider("t", "tiktok.com").command("https://tiktok.com/x", new File("work"), 480);
        assertEquals(YtDlpVideoProvider.videoFormat(480), cmd.get(cmd.indexOf("-f") + 1));
        assertTrue(cmd.get(cmd.indexOf("-o") + 1).endsWith("%(autonumber)02d.%(ext)s"));
    }

    @Test
    void onlyCarouselSitesDownloadWholePosts() {
        DownloadProvider instagram = YtDlpVideoProvider.defaults().stream().filter(p -> p.name().equals("instagram")).findFirst().orElseThrow();
        DownloadProvider tiktok = YtDlpVideoProvider.defaults().stream().filter(p -> p.name().equals("tiktok")).findFirst().orElseThrow();
        List<String> post = instagram.command("https://instagram.com/p/x", new File("w"), null);
        assertTrue(post.contains("--yes-playlist") && post.contains("1:" + YtDlpVideoProvider.MAX_ALBUM), post.toString());
        assertTrue(tiktok.command("https://tiktok.com/x", new File("w"), null).contains("--no-playlist"));
        assertTrue(instagram.supports("https://www.instagram.com/p/abc/"));
    }

    @Test
    void eachQualityIsCachedApart() {
        String url = "https://www.tiktok.com/@u/video/1?lang=en";
        assertEquals(DownloadService.videoKey(url), DownloadService.videoKey(url, null));
        assertEquals("video:480p:tiktok.com/@u/video/1", DownloadService.videoKey(url, 480));
        assertNotEquals(DownloadService.videoKey(url, 360), DownloadService.videoKey(url, 1080));
    }

    @Test
    void qualityButtonsCarryHeightAndToken() {
        assertArrayEquals(new Object[]{720, "ab_c"}, LinkHandler.parseQuality("VQ_720_ab_c"));
        assertNull(LinkHandler.parseQuality("VQ_x_abc"));
        assertNull(LinkHandler.parseQuality("AUDIO_abc"));
        for (int q : LinkHandler.QUALITIES) {
            assertTrue((LinkHandler.QUALITY_PREFIX + q + "_" + Long.toString(Long.MAX_VALUE, 36)).length() <= 64, "callback data limit");
        }
    }

    @Test
    void pictureLinksGoToGalleryDl() {
        assertTrue(GalleryDl.picturesOnly("https://www.tiktok.com/@chillezy/photo/7240568259186019630"));
        assertFalse(GalleryDl.picturesOnly("https://www.tiktok.com/@u/video/1"));
        assertFalse(GalleryDl.picturesOnly("https://example.com/photo/1"));
        DownloadProvider twitter = YtDlpVideoProvider.defaults().stream().filter(p -> p.name().equals("twitter")).findFirst().orElseThrow();
        DownloadProvider soundcloud = YtDlpVideoProvider.defaults().stream().filter(p -> p.name().equals("soundcloud")).findFirst().orElseThrow();
        assertTrue(GalleryDl.handles(twitter));
        assertFalse(GalleryDl.handles(soundcloud), "audio sources never fall back to pictures");

        List<String> cmd = GalleryDl.command("https://x.com/a/status/1", new File("work"));
        assertEquals(List.of("--", "https://x.com/a/status/1"), cmd.subList(cmd.size() - 2, cmd.size()));
        assertEquals("{num:>03}.{extension}", cmd.get(cmd.indexOf("-f") + 1));
        assertEquals("1-" + GalleryDl.MAX_ITEMS, cmd.get(cmd.indexOf("--range") + 1));
    }

    @Test
    void albumKeepsDownloadOrderAndSkipsUnfinishedFiles(@TempDir File dir) throws Exception {
        for (String name : new String[]{"02.mp4", "01.mp4", "03.jpg", "04.mp4.part", "05.temp.mp4", "06.ytdl", "07.mp4", "00.mp3"}) {
            Files.writeString(new File(dir, name).toPath(), "x");
        }
        Files.createFile(new File(dir, "08.mp4").toPath()); // empty: failed
        assertEquals(List.of("00.mp3", "01.mp4", "02.mp4", "03.jpg", "07.mp4"),
                DownloadService.mediaFiles(dir).stream().map(File::getName).toList());
    }
}
