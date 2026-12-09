package ua.linkup.power;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.linkup.core.Config;
import ua.linkup.storage.PowerDao;

import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Tracks power cuts. Every POWER_CHECK_SECONDS it reads the power source and writes a heartbeat.
 * <ul>
 *   <li>Switch to battery: an outage opens; queued work is cancelled (onPowerLost).</li>
 *   <li>Switch back to mains: the outage closes.</li>
 *   <li>Start after a gap in the heartbeat: the laptop died or the bot was stopped. The gap is
 *       recorded as downtime, or as a restart if the bot stopped cleanly.</li>
 * </ul>
 * Without power the server usually has no internet either, so users only hear about an outage
 * when their old messages arrive afterwards; {@link PowerGate} answers those.
 */
public class PowerMonitor {

    private static final Logger log = LoggerFactory.getLogger(PowerMonitor.class);

    static final String HEARTBEAT = "heartbeat";
    static final String CLEAN_STOP = "clean_stop";

    private final Supplier<PowerState> reader;
    private final PowerDao dao;
    private final LongSupplier clock;
    private Runnable onPowerLost = () -> {};

    private volatile PowerState state = new PowerState(true, null);
    private volatile Long outageStart;

    public PowerMonitor(Supplier<PowerState> reader, PowerDao dao) {
        this(reader, dao, System::currentTimeMillis);
    }

    PowerMonitor(Supplier<PowerState> reader, PowerDao dao, LongSupplier clock) {
        this.reader = reader;
        this.dao = dao;
        this.clock = clock;
    }

    /** Called once when the power goes out (not on start if it was already out). */
    public void onPowerLost(Runnable action) { this.onPowerLost = action; }

    /** Recovers from the last run, reads the power state and checks it on the scheduler from now on. */
    public void start(ScheduledExecutorService scheduler) {
        recoverAfterRestart();
        long period = Math.max(5, Config.POWER_CHECK_SECONDS);
        scheduler.scheduleWithFixedDelay(this::safeCheck, period, period, TimeUnit.SECONDS);
    }

    void recoverAfterRestart() {
        long now = clock.getAsLong();
        Long lastBeat = dao.getLong(HEARTBEAT);
        Long cleanStop = dao.getLong(CLEAN_STOP);
        dao.remove(CLEAN_STOP);
        PowerState current = read();
        PowerDao.Outage open = dao.findOpen();

        if (open != null) {
            // The bot went down during an outage (the battery ran out?). If power is back, it ended about now.
            if (current.onMains()) {
                dao.closeOpen(now);
                log.info("Power came back while the bot was off (outage started {} min ago)", (now - open.startedAt()) / 60000);
            } else {
                outageStart = open.startedAt();
            }
        } else if (lastBeat != null && now - lastBeat > gapMillis()) {
            boolean clean = cleanStop != null && cleanStop >= lastBeat - gapMillis();
            long from = clean ? cleanStop : lastBeat;
            dao.insert(from, now, clean ? PowerDao.SOURCE_RESTART : PowerDao.SOURCE_DOWNTIME);
            log.info("Bot was {} for {} min", clean ? "stopped" : "unreachable", (now - from) / 60000);
        }
        if (!current.onMains() && outageStart == null) {
            dao.open(now, PowerDao.SOURCE_BATTERY);
            outageStart = now;
            log.warn("Started on battery: treating it as a power cut");
        }
        state = current;
        dao.setLong(HEARTBEAT, now);
    }

    void check() {
        long now = clock.getAsLong();
        PowerState current = read();
        boolean wasOnMains = state.onMains();
        state = current;
        if (wasOnMains && !current.onMains()) {
            dao.open(now, PowerDao.SOURCE_BATTERY);
            outageStart = now;
            log.warn("Power lost, on battery ({}%)", current.batteryPercent());
            try {
                onPowerLost.run();
            } catch (Exception e) {
                log.error("Power-lost handler failed", e);
            }
        } else if (!wasOnMains && current.onMains()) {
            dao.closeOpen(now);
            log.info("Power is back after {} min", outageStart == null ? 0 : (now - outageStart) / 60000);
            outageStart = null;
        }
        dao.setLong(HEARTBEAT, now);
    }

    /** Marks a planned stop, so the next start does not count the gap as a power cut. */
    public void markCleanStop() {
        dao.setLong(CLEAN_STOP, clock.getAsLong());
    }

    public boolean onBattery() { return !state.onMains(); }

    public Integer batteryPercent() { return state.batteryPercent(); }

    /** Start of the current outage, or null when there is power. */
    public Long outageStart() { return outageStart; }

    private void safeCheck() {
        try {
            check();
        } catch (Exception e) {
            log.error("Power check failed", e); // must not throw: the schedule would stop
        }
    }

    private PowerState read() {
        try {
            PowerState s = reader.get();
            return s != null ? s : new PowerState(true, null);
        } catch (Exception e) {
            return new PowerState(true, null);
        }
    }

    /** A heartbeat gap longer than this means the bot was not running. */
    private static long gapMillis() {
        return Math.max(60, Config.POWER_CHECK_SECONDS * 4) * 1000;
    }
}
