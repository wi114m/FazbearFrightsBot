package ua.linkup.media;

import ua.linkup.core.Config;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * ffmpeg commands for the converters. Only our own temp paths go into them, never user text.
 * Presets are "veryfast": the home server is a 2-core laptop CPU.
 */
final class FfmpegCommands {

    /** Telegram "GIFs" are silent mp4 animations; a real .gif would be 10x bigger. */
    static final int GIF_MAX_SECONDS = 15;
    /** Telegram's limit for a video note (кружечок). */
    static final int NOTE_MAX_SECONDS = 59;
    static final int NOTE_SIZE = 384;

    private FfmpegCommands() {}

    static List<String> gif(File in, File out) {
        return cmd(in, out,
                "-t", Integer.toString(GIF_MAX_SECONDS), "-an",
                "-vf", "fps=20,scale='min(480,iw)':-2:flags=lanczos,setsar=1",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "28", "-pix_fmt", "yuv420p",
                "-movflags", "+faststart");
    }

    static List<String> videoNote(File in, File out) {
        return cmd(in, out,
                "-t", Integer.toString(NOTE_MAX_SECONDS),
                "-vf", "crop='min(iw,ih)':'min(iw,ih)',scale=" + NOTE_SIZE + ":" + NOTE_SIZE + ",setsar=1",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "26", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "64k", "-movflags", "+faststart");
    }

    static List<String> compress(File in, File out) {
        return cmd(in, out,
                "-vf", "scale='min(720,iw)':-2",
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "30", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "96k", "-movflags", "+faststart");
    }

    static List<String> mp3(File in, File out) {
        return cmd(in, out, "-vn", "-c:a", "libmp3lame", "-q:a", "4");
    }

    private static List<String> cmd(File in, File out, String... options) {
        List<String> c = new ArrayList<>(List.of(Config.FFMPEG_PATH, "-hide_banner", "-loglevel", "error",
                "-y", "-i", in.getAbsolutePath()));
        c.addAll(List.of(options));
        c.add(out.getAbsolutePath());
        return c;
    }
}
