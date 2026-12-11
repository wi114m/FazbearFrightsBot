package ua.linkup.download;

import ua.linkup.core.Config;
import ua.linkup.core.Telegram;
import ua.linkup.security.InputValidator;

import java.io.File;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Download through yt-dlp for one set of hosts: video (mp4) or, for audio sources, mp3. */
public class YtDlpVideoProvider implements DownloadProvider {

    /** Default quality: sharp on a phone and usually within 50 MB. */
    static final int DEFAULT_HEIGHT = 720;

    /** Sites the bot downloads by link, in routing order. */
    public static List<DownloadProvider> defaults() {
        return List.of(
                new YtDlpVideoProvider("tiktok", "tiktok.com"),
                new YtDlpVideoProvider("instagram", false, true, url -> InputValidator.hostMatches(url, "instagram.com", "instagr.am")),
                new YtDlpVideoProvider("twitter", false, true, url -> InputValidator.hostMatches(url, "twitter.com", "x.com")),
                new YtDlpVideoProvider("reddit", "reddit.com", "redd.it"),
                new YtDlpVideoProvider("pinterest", "pinterest.com", "pin.it"),
                // Shorts are short videos; every other YouTube link is downloaded as music (mp3):
                // full videos rarely fit Telegram's 50 MB limit
                new YtDlpVideoProvider("youtube-shorts", false, Links::isYoutubeShort),
                new YtDlpVideoProvider("youtube", true, url -> Links.youtubeId(url) != null),
                new YtDlpVideoProvider("soundcloud", true, url -> InputValidator.hostMatches(url, "soundcloud.com", "on.soundcloud.com")),
                // Only clips: streams and VODs are hours long
                new YtDlpVideoProvider("twitch", false, YtDlpVideoProvider::isTwitchClip),
                new YtDlpVideoProvider("facebook", "facebook.com", "fb.watch"));
    }

    private final String name;
    private final boolean audio;
    private final boolean carousel;
    private final Predicate<String> supports;

    public YtDlpVideoProvider(String name, String... hosts) {
        this(name, false, url -> InputValidator.hostMatches(url, hosts));
    }

    public YtDlpVideoProvider(String name, boolean audio, Predicate<String> supports) {
        this(name, audio, false, supports);
    }

    public YtDlpVideoProvider(String name, boolean audio, boolean carousel, Predicate<String> supports) {
        this.name = name;
        this.audio = audio;
        this.carousel = carousel;
        this.supports = supports;
    }

    /** Up to this many videos of one post are downloaded. */
    static final int MAX_ALBUM = 10;

    /**
     * H.264/AAC mp4 (plays in every Telegram client) no higher than maxHeight (null = DEFAULT_HEIGHT).
     * Separate video+audio streams come first: YouTube offers ready-made files only in 360p.
     * TikTok names the codec "h264", YouTube "avc1". The worst format if nothing is that small.
     */
    static String videoFormat(Integer maxHeight) {
        String h = "[height<=" + (maxHeight != null ? maxHeight : DEFAULT_HEIGHT) + "]";
        String h264 = "[vcodec~='^(avc|h264)']";
        return "bv*" + h + h264 + "+ba[ext=m4a]/bv*" + h + h264 + "+ba/b" + h + "[ext=mp4]/bv*" + h + "+ba/b" + h + "/w";
    }

    @Override public String name() { return name; }

    @Override public boolean supports(String url) { return supports.test(url); }

    @Override public boolean audio() { return audio; }

    @Override public boolean carousel() { return carousel; }

    @Override public String extension() { return audio ? "mp3" : "mp4"; }

    @Override
    public List<String> command(String url, File workDir, Integer maxHeight) {
        if (audio) return DownloadService.audioCommand(url, workDir);
        List<String> command = new ArrayList<>();
        command.add(Config.YT_DLP_PATH);
        // Numbered files keep the order of a carousel
        command.add("-o"); command.add(new File(workDir, "%(autonumber)02d.%(ext)s").getAbsolutePath());
        command.add("-f"); command.add(videoFormat(maxHeight));
        command.add("--merge-output-format"); command.add("mp4");
        command.add("--ffmpeg-location"); command.add(Config.FFMPEG_PATH);
        // Do not download what Telegram will refuse anyway, and never a live stream
        command.add("--max-filesize"); command.add(Long.toString(Telegram.UPLOAD_LIMIT));
        command.add("--match-filter"); command.add("!is_live");
        if (carousel) {
            command.add("--yes-playlist");
            command.add("--playlist-items"); command.add("1:" + MAX_ALBUM);
        } else {
            command.add("--no-playlist");
        }
        command.add("--no-update");
        command.add("--"); // everything after this is a URL, never an option
        command.add(url);
        return command;
    }

    static boolean isTwitchClip(String url) {
        if (InputValidator.hostMatches(url, "clips.twitch.tv")) return true;
        if (!InputValidator.hostMatches(url, "twitch.tv")) return false;
        try {
            String path = new URI(url).getPath();
            return path != null && path.contains("/clip/");
        } catch (Exception e) {
            return false;
        }
    }
}
