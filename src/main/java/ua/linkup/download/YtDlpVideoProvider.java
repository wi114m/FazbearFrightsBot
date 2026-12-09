package ua.linkup.download;

import ua.linkup.core.Config;
import ua.linkup.security.InputValidator;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Video download through yt-dlp for one set of hosts. */
public class YtDlpVideoProvider implements DownloadProvider {

    /** H.264/AAC mp4 so every Telegram client can play it. */
    static final String VIDEO_FORMAT = "b[vcodec^=h264]/b[vcodec^=avc]/bv*[vcodec^=avc]+ba[ext=m4a]/b[ext=mp4]/bv*+ba/b";

    /** Sites the bot downloads by link, in routing order. */
    public static List<DownloadProvider> defaults() {
        return List.of(
                new YtDlpVideoProvider("tiktok", "tiktok.com"),
                new YtDlpVideoProvider("instagram", "instagram.com", "instagr.am"),
                new YtDlpVideoProvider("twitter", "twitter.com", "x.com"),
                new YtDlpVideoProvider("reddit", "reddit.com", "redd.it"),
                new YtDlpVideoProvider("pinterest", "pinterest.com", "pin.it"));
    }

    private final String name;
    private final String[] hosts;

    public YtDlpVideoProvider(String name, String... hosts) {
        this.name = name;
        this.hosts = hosts;
    }

    @Override public String name() { return name; }

    @Override public boolean supports(String url) { return InputValidator.hostMatches(url, hosts); }

    @Override public String extension() { return "mp4"; }

    @Override
    public List<String> command(String url, File output) {
        List<String> command = new ArrayList<>();
        command.add(Config.YT_DLP_PATH);
        command.add("-o"); command.add(output.getAbsolutePath());
        command.add("-f"); command.add(VIDEO_FORMAT);
        command.add("--merge-output-format"); command.add("mp4");
        command.add("--ffmpeg-location"); command.add(Config.FFMPEG_PATH);
        command.add("--no-playlist");
        command.add("--no-update");
        command.add("--"); // everything after this is a URL, never an option
        command.add(url);
        return command;
    }
}
