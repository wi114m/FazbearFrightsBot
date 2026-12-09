package ua.linkup.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.linkup.core.Config;
import ua.linkup.core.Tasks;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Keeps yt-dlp fresh: sites break their extractors often. Once a day (when no download runs,
 * since Windows cannot replace a running exe) it runs `yt-dlp -U`, or YTDLP_UPDATE_COMMAND
 * for a pip install (e.g. "/opt/linkup/venv/bin/pip install -U yt-dlp").
 */
public class YtDlpUpdater {

    private static final Logger log = LoggerFactory.getLogger(YtDlpUpdater.class);
    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    private final Tasks tasks;
    private volatile String version;
    private volatile String lastResult;
    private volatile long lastAttempt;

    public YtDlpUpdater(Tasks tasks) {
        this.tasks = tasks;
    }

    /** Checks hourly whether a day has passed since the last update; first check 10 min after start. */
    public void start(ScheduledExecutorService scheduler) {
        if (!Config.YTDLP_AUTO_UPDATE) {
            log.info("yt-dlp auto-update is off");
            return;
        }
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                if (System.currentTimeMillis() - lastAttempt < DAY_MS) return;
                if (tasks.activeHeavy() > 0) return; // try again next hour
                update();
            } catch (Exception e) {
                log.warn("yt-dlp auto-update failed: {}", e.getMessage());
            }
        }, 10, 60, TimeUnit.MINUTES);
    }

    /** Runs the update now and returns a one-line result. */
    public synchronized String update() {
        lastAttempt = System.currentTimeMillis();
        List<String> command = Config.YTDLP_UPDATE_COMMAND.isBlank()
                ? List.of(Config.YT_DLP_PATH, "-U")
                : new ArrayList<>(Arrays.asList(Config.YTDLP_UPDATE_COMMAND.trim().split("\\s+")));
        String output = run(command, 180);
        String summary = summarize(output);
        version = null; // read again
        lastResult = summary + " (" + LocalDateTime.now(ZoneId.of(safeZone())).format(DateTimeFormatter.ofPattern("dd.MM HH:mm")) + ")";
        log.info("yt-dlp update: {}", summary);
        return summary;
    }

    /** "2026.12.06", cached; "?" if yt-dlp cannot be started. */
    public String version() {
        String v = version;
        if (v == null) {
            String out = run(List.of(Config.YT_DLP_PATH, "--version"), 20).trim();
            v = out.isEmpty() || out.contains("\n") || out.length() > 40 ? "?" : out;
            version = v;
        }
        return v;
    }

    public String lastResult() { return lastResult; }

    /** The line that says what happened, from yt-dlp's or pip's output. */
    static String summarize(String output) {
        String last = "";
        for (String line : output.split("\\R")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            if (l.contains("is up to date")) return "вже остання версія";
            if (l.startsWith("Updated yt-dlp to") || l.startsWith("Successfully installed")) return l;
            if (l.startsWith("ERROR") || l.contains("pip")) last = l;
            else if (last.isEmpty()) last = l;
        }
        return last.isEmpty() ? "немає відповіді" : (last.length() > 200 ? last.substring(0, 200) : last);
    }

    private static String run(List<String> command, int timeoutSeconds) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return "ERROR: timed out";
            }
            return new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "ERROR: " + e.getMessage();
        }
    }

    private static String safeZone() {
        try {
            return ZoneId.of(Config.TIMEZONE).getId();
        } catch (Exception e) {
            return ZoneId.systemDefault().getId();
        }
    }
}
