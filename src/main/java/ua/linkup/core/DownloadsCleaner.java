package ua.linkup.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Keeps DOWNLOADS_DIR from growing: delete-after-send helpers and an hourly sweep. */
public class DownloadsCleaner {

    private static final Logger log = LoggerFactory.getLogger(DownloadsCleaner.class);

    /** Files the cleaner never touches (archive for /start my_secret_archive). */
    public static final Set<String> PROTECTED = Set.of("Transator.zip");

    private final File dir;

    public DownloadsCleaner(File dir) {
        this.dir = dir;
        if (!dir.exists()) dir.mkdirs();
    }

    public File dir() {
        return dir;
    }

    /**
     * Removes files older than DOWNLOADS_MAX_AGE_HOURS: leftovers after errors, unfinished .part
     * files, intermediates. Fresh files are kept because a task may still be working on them.
     */
    public void sweep() {
        try {
            File[] files = dir.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(Config.DOWNLOADS_MAX_AGE_HOURS);
            int removed = 0;
            long freed = 0;
            for (File file : files) {
                if (PROTECTED.contains(file.getName()) || file.lastModified() >= cutoff) continue;
                if (file.isDirectory() && (file.getName().startsWith("audio_") || file.getName().startsWith("video_") || file.getName().startsWith("conv_"))) {
                    // per-download folder left by a crash: its files first, then the folder
                    File[] inner = file.listFiles();
                    if (inner != null) for (File f : inner) { long size = f.length(); if (f.delete()) { removed++; freed += size; } }
                    file.delete();
                    continue;
                }
                if (!file.isFile()) continue;
                long size = file.length();
                if (file.delete()) { removed++; freed += size; }
            }
            if (removed > 0) {
                log.info("Downloads sweep: removed {} file(s), freed {} MB", removed, String.format("%.1f", freed / 1048576.0));
            }
        } catch (Exception e) {
            // must not throw: an exception would cancel the scheduleAtFixedRate task
            log.warn("Downloads sweep failed: " + e.getMessage());
        }
    }

    /** Deletes a temporary file (never a protected one). */
    public static void deleteQuietly(File file) {
        if (file == null || PROTECTED.contains(file.getName())) return;
        if (file.exists() && !file.delete()) {
            log.warn("Could not delete " + file.getAbsolutePath() + ", the sweeper will retry");
        }
    }

    /** Removes the expected output and yt-dlp side files (thumbnail, .part) for one download. */
    public static void deleteDownloadLeftovers(File expected) {
        deleteQuietly(expected);
        String name = expected.getName();
        String base = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        for (String suffix : List.of(".part", ".ytdl", ".webp", ".jpg", ".png", ".image", ".webm", ".m4a")) {
            deleteQuietly(new File(expected.getParentFile(), name + suffix));
            deleteQuietly(new File(expected.getParentFile(), base + suffix));
        }
    }
}
