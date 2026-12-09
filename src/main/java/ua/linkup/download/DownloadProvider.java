package ua.linkup.download;

import java.io.File;
import java.util.List;

/** A source the bot can download from by link (TikTok, Instagram, ...). */
public interface DownloadProvider {

    /** Short name for logs and statistics, e.g. "tiktok". */
    String name();

    /** True if this provider handles the (already validated) URL. */
    boolean supports(String url);

    /** True for audio sources (SoundCloud, YouTube music): the result is an mp3, not a video. */
    default boolean audio() { return false; }

    /** File extension of the result, without the dot. */
    String extension();

    /** Full process command that downloads url into output. url is validated, never an option. */
    List<String> command(String url, File output);
}
