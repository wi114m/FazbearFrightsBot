package ua.linkup.core;

/**
 * Single entry point for background work, so the concurrency policy lives in one place.
 */
public class Tasks {

    /** Runs heavy work (yt-dlp, ffmpeg, rembg, Stable Diffusion) off the update thread. */
    public void heavy(String name, Runnable work) {
        Thread t = new Thread(work, "task-" + name);
        t.start();
    }
}
