package ua.linkup.power;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.linkup.core.Config;
import ua.linkup.storage.PowerDao;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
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
    /** Set right before the bot powers the server off on low battery. */
    static final String LOW_BATTERY_SHUTDOWN = "low_battery_shutdown";

    private final Supplier<PowerState> reader;
    private final PowerDao dao;
    private final LongSupplier clock;
    private final List<PowerListener> listeners = new CopyOnWriteArrayList<>();
    private final int[] warnLevels;
    private final int shutdownPercent;

    private volatile PowerState state = new PowerState(true, null);
    private volatile Long outageStart;
    /** Lowest warning level already reported in this outage. */
    private int warnedAt = Integer.MAX_VALUE;
    private int criticalReadings;
    private boolean criticalFired;

    public PowerMonitor(Supplier<PowerState> reader, PowerDao dao) {
        this(reader, dao, System::currentTimeMillis);
    }

    PowerMonitor(Supplier<PowerState> reader, PowerDao dao, LongSupplier clock) {
        this(reader, dao, clock, parseLevels(Config.POWER_WARN_PERCENT), (int) Config.POWER_SHUTDOWN_PERCENT);
    }

    PowerMonitor(Supplier<PowerState> reader, PowerDao dao, LongSupplier clock, int[] warnLevels, int shutdownPercent) {
        this.reader = reader;
        this.dao = dao;
        this.clock = clock;
        this.warnLevels = warnLevels;
        this.shutdownPercent = shutdownPercent;
    }

    /** Called once when the power goes out (not on start if it was already out). */
    public void onPowerLost(Runnable action) {
        addListener(new PowerListener() {
            @Override public void powerLost(Integer batteryPercent) { action.run(); }
        });
    }

    /** Add listeners before {@link #start}, so they hear about the downtime before this start. */
    public void addListener(PowerListener listener) { listeners.add(listener); }

    /** "50,25,15" -> {50, 25, 15}, highest first; bad entries are skipped. */
    static int[] parseLevels(String csv) {
        return java.util.Arrays.stream(csv.split(","))
                .map(String::trim).filter(v -> v.matches("\\d{1,3}"))
                .mapToInt(Integer::parseInt).filter(v -> v > 0 && v < 100)
                .boxed().sorted(java.util.Comparator.reverseOrder()).mapToInt(Integer::intValue).toArray();
    }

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
        Long lowBatteryShutdown = dao.getLong(LOW_BATTERY_SHUTDOWN);
        dao.remove(CLEAN_STOP);
        dao.remove(LOW_BATTERY_SHUTDOWN);
        boolean wasDown = lastBeat != null && now - lastBeat > gapMillis();
        boolean planned = cleanStop != null && lastBeat != null && cleanStop >= lastBeat - gapMillis()
                && lowBatteryShutdown == null;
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
        if (wasDown && (!planned || open != null)) { // a stop during an outage is still the outage
            long since = lowBatteryShutdown != null ? lowBatteryShutdown : lastBeat;
            fire(l -> l.backOnline(since, now, lowBatteryShutdown != null, !current.onMains()));
        }
    }

    synchronized void check() { // the scheduler and PowerSaver (after a wake-up) both call it
        long now = clock.getAsLong();
        PowerState current = read();
        boolean wasOnMains = state.onMains();
        state = current;
        if (wasOnMains && !current.onMains()) {
            dao.open(now, PowerDao.SOURCE_BATTERY);
            outageStart = now;
            log.warn("Power lost, on battery ({}%)", current.batteryPercent());
            fire(l -> l.powerLost(current.batteryPercent()));
        } else if (!wasOnMains && current.onMains()) {
            dao.closeOpen(now);
            long outage = outageStart == null ? 0 : now - outageStart;
            log.info("Power is back after {} min", outage / 60000);
            outageStart = null;
            fire(l -> l.powerBack(outage, current.batteryPercent()));
        }
        if (current.onMains()) {
            warnedAt = Integer.MAX_VALUE;
            criticalReadings = 0;
        } else if (current.batteryPercent() != null) {
            checkBattery(current.batteryPercent(), outageStart == null ? 0 : now - outageStart);
        }
        dao.setLong(HEARTBEAT, now);
    }

    private void checkBattery(int percent, long outageMillis) {
        int crossed = Integer.MAX_VALUE;
        for (int level : warnLevels) {
            if (percent <= level && level < warnedAt) crossed = level;
        }
        if (crossed != Integer.MAX_VALUE) {
            warnedAt = crossed;
            log.warn("Battery at {}%", percent);
            fire(l -> l.batteryLow(percent, outageMillis));
        }
        // Two readings in a row, so one odd reading cannot power the server off
        if (shutdownPercent > 0 && percent <= shutdownPercent) {
            if (++criticalReadings >= 2 && !criticalFired) {
                criticalFired = true;
                log.warn("Battery critical: {}%", percent);
                fire(l -> l.batteryCritical(percent));
            }
        } else {
            criticalReadings = 0;
        }
    }

    /** Remembers that the next start follows a shutdown on low battery. */
    public void markLowBatteryShutdown() {
        dao.setLong(LOW_BATTERY_SHUTDOWN, clock.getAsLong());
    }

    private void fire(java.util.function.Consumer<PowerListener> event) {
        for (PowerListener l : listeners) {
            try {
                event.accept(l);
            } catch (Exception e) {
                log.error("Power listener failed", e);
            }
        }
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
