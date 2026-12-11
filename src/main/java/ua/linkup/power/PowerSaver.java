package ua.linkup.power;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.linkup.core.Config;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * Lets a laptop server outlive long power cuts and come back by itself. A powered-off laptop
 * stays off until someone presses the button, so instead of running the battery down it sleeps
 * (suspend to RAM, a fraction of the drain) with an RTC alarm, wakes every POWER_WAKE_MINUTES,
 * and goes back to sleep while there is still no power.
 * <ul>
 *   <li>No power and no internet (the router is off too) for POWER_SLEEP_AFTER_MINUTES: sleep.</li>
 *   <li>No power but internet works (router on a UPS): keep serving until the battery falls to
 *       POWER_SLEEP_BATTERY_PERCENT, then sleep.</li>
 *   <li>After waking: AWAKE_SECONDS for the network to come up, then decide again.</li>
 * </ul>
 * If the battery runs out while asleep the laptop simply turns off: the kernel flushed the disks
 * before sleeping, so it is no worse than a shutdown. The sleep itself is the root service
 * linkup-sleep (rtcwake), which install.sh lets the bot start.
 */
public class PowerSaver {

    private static final Logger log = LoggerFactory.getLogger(PowerSaver.class);

    /** After waking, time for the network to come back before deciding to sleep again. */
    static final long AWAKE_MILLIS = 30_000;
    /** A sleep command that returns sooner than this did not sleep (it failed). */
    static final long REAL_SLEEP_MILLIS = 30_000;
    /** After a failed sleep, wait this long before trying again. */
    static final long RETRY_MILLIS = 10 * 60_000;

    private final PowerMonitor monitor;
    private final BooleanSupplier internet;
    private final Runnable sleeper;
    private final LongSupplier clock;
    private final long sleepAfterMillis;
    private final int sleepBatteryPercent;

    private long awakeSince;
    private long notBefore;

    public PowerSaver(PowerMonitor monitor) {
        this(monitor, PowerSaver::telegramReachable, PowerSaver::runSleepCommand, System::currentTimeMillis,
                Config.POWER_SLEEP_AFTER_MINUTES * 60_000, (int) Config.POWER_SLEEP_BATTERY_PERCENT);
    }

    PowerSaver(PowerMonitor monitor, BooleanSupplier internet, Runnable sleeper, LongSupplier clock,
               long sleepAfterMillis, int sleepBatteryPercent) {
        this.monitor = monitor;
        this.internet = internet;
        this.sleeper = sleeper;
        this.clock = clock;
        this.sleepAfterMillis = sleepAfterMillis;
        this.sleepBatteryPercent = sleepBatteryPercent;
        this.awakeSince = clock.getAsLong();
    }

    /** True when POWER_SLEEP_COMMAND is set (Linux with install.sh); otherwise the server powers off. */
    public static boolean enabled() {
        return !Config.POWER_SLEEP_COMMAND.isBlank();
    }

    public void start(ScheduledExecutorService scheduler) {
        log.info("Power saver on: sleep after {} min without power and internet, wake every {} min",
                Config.POWER_SLEEP_AFTER_MINUTES, Config.POWER_WAKE_MINUTES);
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (Exception e) {
                log.error("Power saver failed", e); // must not throw: the schedule would stop
            }
        }, 15, 15, TimeUnit.SECONDS);
    }

    /** One decision; sleeps (blocking until the wake-up) when it is time. */
    void tick() {
        long now = clock.getAsLong();
        if (!monitor.onBattery() || now < notBefore || now - awakeSince < AWAKE_MILLIS) return;

        Integer percent = monitor.batteryPercent();
        boolean low = percent != null && percent <= sleepBatteryPercent;
        boolean online = internet.getAsBoolean();
        Long outage = monitor.outageStart();
        boolean longEnough = outage == null || now - outage >= sleepAfterMillis;
        if (online ? !low : !longEnough) return;

        log.warn("No power{}, battery {}%: sleeping for {} min", online ? " (battery low)" : " and no internet",
                percent, Config.POWER_WAKE_MINUTES);
        sleeper.run();
        long woke = clock.getAsLong();
        awakeSince = woke;
        monitor.check(); // power may be back: notice it now, not on the next scheduled check
        if (monitor.onBattery() && woke - now < REAL_SLEEP_MILLIS) {
            log.error("Sleep did not happen (see: journalctl -u linkup-sleep); trying again in {} min", RETRY_MILLIS / 60_000);
            notBefore = woke + RETRY_MILLIS;
            return;
        }
        log.info("Woke up after {} min, {}", (woke - now) / 60_000, monitor.onBattery() ? "still no power" : "power is back");
    }

    /** Can the bot reach Telegram (or the local Bot API server)? */
    static boolean telegramReachable() {
        try {
            URI uri = URI.create(Config.TELEGRAM_API_URL);
            int port = uri.getPort() > 0 ? uri.getPort() : "http".equals(uri.getScheme()) ? 80 : 443;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(uri.getHost(), port), 3000);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private static void runSleepCommand() {
        List<String> command = Arrays.asList(Config.POWER_SLEEP_COMMAND.trim().split("\\s+"));
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            // Returns after the wake-up; the wall clock includes the time asleep
            if (!p.waitFor(Config.POWER_WAKE_MINUTES + 10, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                log.error("Sleep command did not return");
                return;
            }
            String out = new String(p.getInputStream().readAllBytes()).trim();
            if (p.exitValue() != 0) log.error("Sleep command failed ({}): {}", p.exitValue(), out);
        } catch (Exception e) {
            log.error("Sleep command failed", e);
        }
    }
}
