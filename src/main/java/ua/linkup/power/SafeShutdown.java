package ua.linkup.power;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.linkup.core.Config;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Powers the server off cleanly when the battery is almost empty, instead of letting it die
 * mid-write. systemd then stops the bot normally (the shutdown hook closes the database).
 * The command needs permission: install.sh adds a polkit rule for the bot's user.
 */
public class SafeShutdown implements PowerListener {

    private static final Logger log = LoggerFactory.getLogger(SafeShutdown.class);

    private final PowerMonitor monitor;
    private final Consumer<List<String>> runner;

    public SafeShutdown(PowerMonitor monitor) {
        this(monitor, SafeShutdown::run);
    }

    SafeShutdown(PowerMonitor monitor, Consumer<List<String>> runner) {
        this.monitor = monitor;
        this.runner = runner;
    }

    @Override
    public void batteryCritical(int percent) {
        String command = Config.POWER_SHUTDOWN_COMMAND.trim();
        if (command.isEmpty()) {
            log.warn("Battery {}%, but POWER_SHUTDOWN_COMMAND is empty: not shutting down", percent);
            return;
        }
        monitor.markLowBatteryShutdown();
        // A moment for the admin alert to go out, if there is internet at all
        sleep(TimeUnit.SECONDS.toMillis(10));
        log.warn("Battery {}%: running '{}'", percent, command);
        runner.accept(Arrays.asList(command.split("\\s+")));
    }

    private static void run(List<String> command) {
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                log.error("Shutdown command did not finish");
                return;
            }
            String out = new String(p.getInputStream().readAllBytes()).trim();
            if (p.exitValue() != 0) log.error("Shutdown command failed ({}): {}", p.exitValue(), out);
        } catch (Exception e) {
            log.error("Shutdown command failed", e);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
