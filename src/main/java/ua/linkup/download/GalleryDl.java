package ua.linkup.download;

import ua.linkup.core.Config;
import ua.linkup.security.InputValidator;

import java.io.File;
import java.net.URI;
import java.util.List;
import java.util.Set;

/**
 * gallery-dl for posts that are pictures, not videos: TikTok photo posts (with their music),
 * pictures on X, Reddit galleries, Pinterest pins. yt-dlp only gets videos, so these sites
 * fall back to gallery-dl when yt-dlp finds nothing.
 */
public final class GalleryDl {

    /** At most this many files from one post. */
    static final int MAX_ITEMS = 30;
    private static final Set<String> SITES = Set.of("tiktok", "instagram", "twitter", "reddit", "pinterest");

    private GalleryDl() {}

    public static boolean enabled() {
        return Config.FEATURE_GALLERY && !Config.GALLERY_DL_PATH.isBlank();
    }

    /** True if links of this provider may be picture posts. */
    public static boolean handles(DownloadProvider provider) {
        return enabled() && !provider.audio() && SITES.contains(provider.name());
    }

    /** TikTok photo posts never have a video: no point asking yt-dlp first. */
    public static boolean picturesOnly(String url) {
        if (!InputValidator.hostMatches(url, "tiktok.com")) return false;
        try {
            String path = new URI(url).getPath();
            return path != null && path.contains("/photo/");
        } catch (Exception e) {
            return false;
        }
    }

    /** Every file of the post into workDir as 001.jpg, 002.jpg, ... (000.mp3 is a TikTok post's music). */
    static List<String> command(String url, File workDir) {
        return List.of(Config.GALLERY_DL_PATH,
                "-q", "--no-mtime",
                "--range", "1-" + MAX_ITEMS,
                "--filesize-max", "50M",
                "-D", workDir.getAbsolutePath(),
                "-f", "{num:>03}.{extension}",
                "--", url);
    }
}
