package ua.linkup.power;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.linkup.storage.Database;
import ua.linkup.storage.PowerDao;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PowerSaverTest {

    static final long MIN = 60_000;

    @TempDir File dir;
    Database db;
    PowerDao dao;
    final AtomicLong now = new AtomicLong(1_000_000_000_000L);
    final AtomicReference<PowerState> power = new AtomicReference<>(new PowerState(true, 100));
    final AtomicBoolean internet = new AtomicBoolean(true);
    final AtomicInteger sleeps = new AtomicInteger();
    /** What a sleep does: by default 10 minutes pass and the power is still out. */
    Runnable whileAsleep = () -> now.addAndGet(10 * MIN);

    PowerMonitor monitor;
    PowerSaver saver;

    @BeforeEach
    void open() throws Exception {
        db = new Database(new File(dir, "bot.db").getPath());
        dao = new PowerDao(db);
        monitor = new PowerMonitor(power::get, dao, now::get, new int[]{50}, 7);
        monitor.recoverAfterRestart();
        saver = new PowerSaver(monitor, internet::get, () -> { sleeps.incrementAndGet(); whileAsleep.run(); },
                now::get, 3 * MIN, 20);
    }

    @AfterEach
    void close() { db.close(); }

    void powerCut(int percent) {
        power.set(new PowerState(false, percent));
        monitor.check();
    }

    void minutes(long n) {
        now.addAndGet(n * MIN);
        monitor.check();
        saver.tick();
    }

    @Test
    void sleepsAfterAFewMinutesWithoutPowerAndInternetAndKeepsCheckingForPower() {
        minutes(5);
        assertEquals(0, sleeps.get(), "power is on");

        powerCut(90);
        internet.set(false);
        minutes(1);
        minutes(1);
        assertEquals(0, sleeps.get(), "a short blink is not worth sleeping");
        minutes(2);
        assertEquals(1, sleeps.get());

        minutes(0);
        assertEquals(1, sleeps.get(), "just woke up: time for the network to come back");
        now.addAndGet(PowerSaver.AWAKE_MILLIS);
        saver.tick();
        assertEquals(2, sleeps.get(), "still no power: back to sleep");

        whileAsleep = () -> { now.addAndGet(10 * MIN); power.set(new PowerState(true, 60)); };
        now.addAndGet(PowerSaver.AWAKE_MILLIS);
        saver.tick();
        assertEquals(3, sleeps.get());
        assertFalse(monitor.onBattery(), "noticed right after waking");
        assertNull(dao.findOpen(), "the outage is closed");
        minutes(5);
        assertEquals(3, sleeps.get(), "power is back: stays awake");
    }

    @Test
    void withInternetItServesUntilTheBatteryIsLow() {
        powerCut(90);
        minutes(30);
        assertEquals(0, sleeps.get(), "the router is on a UPS: keep answering");
        power.set(new PowerState(false, 20));
        minutes(1);
        assertEquals(1, sleeps.get());
    }

    @Test
    void aFailedSleepIsRetriedLaterNotInALoop() {
        whileAsleep = () -> { }; // the command returned at once: it did not sleep
        powerCut(90);
        internet.set(false);
        minutes(4);
        assertEquals(1, sleeps.get());
        now.addAndGet(PowerSaver.AWAKE_MILLIS);
        saver.tick();
        minutes(5);
        assertEquals(1, sleeps.get(), "waits before trying again");
        minutes(6);
        assertEquals(2, sleeps.get());
    }
}
