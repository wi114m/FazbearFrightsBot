package ua.linkup.power;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.linkup.storage.Database;
import ua.linkup.storage.PowerDao;

import java.io.File;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PowerMonitorTest {

    static final long MIN = 60_000;

    @TempDir File dir;
    Database db;
    PowerDao dao;
    final AtomicLong now = new AtomicLong(1_000_000_000_000L);
    final AtomicReference<PowerState> power = new AtomicReference<>(new PowerState(true, 90));

    @BeforeEach
    void open() throws Exception {
        db = new Database(new File(dir, "bot.db").getPath());
        dao = new PowerDao(db);
    }

    @AfterEach
    void close() { db.close(); }

    PowerMonitor monitor() {
        return new PowerMonitor(power::get, dao, now::get);
    }

    @Test
    void recordsOutageWhileRunning() {
        PowerMonitor m = monitor();
        AtomicInteger lost = new AtomicInteger();
        m.onPowerLost(lost::incrementAndGet);
        m.recoverAfterRestart();
        assertFalse(m.onBattery());

        now.addAndGet(MIN);
        power.set(new PowerState(false, 80));
        m.check();
        long cutAt = now.get();
        assertTrue(m.onBattery());
        assertEquals(cutAt, m.outageStart());
        now.addAndGet(MIN);
        m.check(); // still on battery: no second event
        assertEquals(1, lost.get());

        now.addAndGet(90 * MIN);
        power.set(new PowerState(true, 70));
        m.check();
        assertFalse(m.onBattery());
        assertNull(m.outageStart());

        List<PowerDao.Outage> all = dao.overlapping(0, Long.MAX_VALUE);
        assertEquals(1, all.size());
        assertEquals(cutAt, all.get(0).startedAt());
        assertEquals(now.get(), all.get(0).endedAt());
        assertEquals(PowerDao.SOURCE_BATTERY, all.get(0).source());
    }

    @Test
    void laptopDiedOnBatteryAndPowerCameBack() {
        PowerMonitor m = monitor();
        m.recoverAfterRestart();
        power.set(new PowerState(false, 5));
        now.addAndGet(MIN);
        long cutAt = now.get();
        m.check();

        // battery dies, the bot is gone for 3 hours, then the laptop boots on mains
        now.addAndGet(180 * MIN);
        power.set(new PowerState(true, 1));
        PowerMonitor afterBoot = monitor();
        afterBoot.recoverAfterRestart();

        assertFalse(afterBoot.onBattery());
        PowerDao.Outage o = dao.overlapping(0, Long.MAX_VALUE).get(0);
        assertEquals(cutAt, o.startedAt());
        assertEquals(now.get(), o.endedAt());
        assertNull(dao.findOpen());
    }

    @Test
    void heartbeatGapIsDowntimeOrRestart() {
        PowerMonitor m = monitor();
        m.recoverAfterRestart();
        long lastBeat = now.get();

        // killed without a clean stop (power cut with the battery removed): downtime
        now.addAndGet(60 * MIN);
        monitor().recoverAfterRestart();
        PowerDao.Outage down = dao.latestStartedBefore(now.get());
        assertEquals(PowerDao.SOURCE_DOWNTIME, down.source());
        assertEquals(lastBeat, down.startedAt());
        assertTrue(down.isPowerCut());

        // systemctl restart: clean stop, back 10 minutes later
        PowerMonitor running = monitor();
        running.recoverAfterRestart();
        running.markCleanStop();
        long stoppedAt = now.get();
        now.addAndGet(10 * MIN);
        monitor().recoverAfterRestart();
        PowerDao.Outage restart = dao.latestStartedBefore(now.get());
        assertEquals(PowerDao.SOURCE_RESTART, restart.source());
        assertEquals(stoppedAt, restart.startedAt());
        assertFalse(restart.isPowerCut());

        // a quick restart inside the heartbeat window records nothing
        int before = dao.overlapping(0, Long.MAX_VALUE).size();
        now.addAndGet(30_000);
        monitor().recoverAfterRestart();
        assertEquals(before, dao.overlapping(0, Long.MAX_VALUE).size());
    }

    @Test
    void startingOnBatteryOpensAnOutage() {
        power.set(new PowerState(false, 40));
        PowerMonitor m = monitor();
        m.recoverAfterRestart();
        assertTrue(m.onBattery());
        assertNotNull(dao.findOpen());
    }
}
