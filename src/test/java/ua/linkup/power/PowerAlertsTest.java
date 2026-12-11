package ua.linkup.power;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.telegram.telegrambots.meta.exceptions.TelegramApiRequestException;
import ua.linkup.core.Outbox;
import ua.linkup.storage.Database;
import ua.linkup.storage.OutboxDao;
import ua.linkup.storage.PowerDao;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PowerAlertsTest {

    static final long MIN = 60_000;

    @TempDir File dir;
    Database db;
    PowerDao dao;
    OutboxDao outboxDao;
    final AtomicLong now = new AtomicLong(1_000_000_000_000L);
    final AtomicReference<PowerState> power = new AtomicReference<>(new PowerState(true, 100));
    final AtomicBoolean online = new AtomicBoolean(true);
    final List<String> delivered = new ArrayList<>();

    @BeforeEach
    void open() throws Exception {
        db = new Database(new File(dir, "bot.db").getPath());
        dao = new PowerDao(db);
        outboxDao = new OutboxDao(db);
    }

    @AfterEach
    void close() { db.close(); }

    Outbox outbox() {
        return newOutbox((chatId, text) -> {
            if (!online.get()) throw new java.net.UnknownHostException("api.telegram.org");
            delivered.add(chatId + ": " + text);
        });
    }

    Outbox newOutbox(Outbox.Sender sender) {
        try {
            var c = Outbox.class.getDeclaredConstructor(OutboxDao.class, Outbox.Sender.class,
                    java.util.concurrent.Executor.class, java.util.function.LongSupplier.class);
            c.setAccessible(true);
            return c.newInstance(outboxDao, sender, (java.util.concurrent.Executor) Runnable::run, (java.util.function.LongSupplier) now::get);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    PowerMonitor monitor(List<String> events) {
        PowerMonitor m = new PowerMonitor(power::get, dao, now::get, new int[]{50, 25, 15}, 7);
        m.addListener(new PowerListener() {
            @Override public void powerLost(Integer p) { events.add("lost " + p); }
            @Override public void powerBack(long ms, Integer p) { events.add("back " + ms / MIN); }
            @Override public void batteryLow(int p, long ms) { events.add("low " + p); }
            @Override public void batteryCritical(int p) { events.add("critical " + p); }
            @Override public void backOnline(long since, long at, boolean shutdown, boolean battery) {
                events.add("online " + (at - since) / MIN + (shutdown ? " shutdown" : "") + (battery ? " battery" : ""));
            }
        });
        return m;
    }

    @Test
    void parsesWarningLevels() {
        assertArrayEquals(new int[]{50, 25, 15}, PowerMonitor.parseLevels("15, 50,25,x,0,100"));
        assertArrayEquals(new int[0], PowerMonitor.parseLevels(""));
    }

    @Test
    void warnsOncePerLevelAndShutsDownAfterTwoCriticalReadings() {
        List<String> events = new ArrayList<>();
        PowerMonitor m = monitor(events);
        m.recoverAfterRestart();
        for (int p : new int[]{60, 49, 45, 30, 12, 20, 9, 7, 8, 6, 5, 4}) {
            power.set(new PowerState(false, p));
            now.addAndGet(MIN);
            m.check();
        }
        // 49 crosses 50; 12 crosses 25 and 15 at once (one alert); 8 breaks the critical run
        assertEquals(List.of("lost 60", "low 49", "low 12", "critical 5"), events);

        power.set(new PowerState(true, 5));
        now.addAndGet(MIN);
        m.check();
        assertEquals("back 12", events.get(events.size() - 1));
    }

    @Test
    void reportsBeingBackAfterLowBatteryShutdownButNotAfterAPlannedRestart() {
        List<String> events = new ArrayList<>();
        PowerMonitor m = monitor(events);
        m.recoverAfterRestart();
        power.set(new PowerState(false, 6));
        now.addAndGet(MIN);
        m.check();
        m.markLowBatteryShutdown();
        m.markCleanStop(); // systemd stops the bot normally during the poweroff

        now.addAndGet(5 * 60 * MIN); // the server was off for 5 hours
        power.set(new PowerState(true, 6));
        List<String> after = new ArrayList<>();
        monitor(after).recoverAfterRestart();
        assertEquals(List.of("online 300 shutdown"), after);

        // a planned restart is not news
        monitor(new ArrayList<>()).markCleanStop();
        now.addAndGet(30 * MIN);
        List<String> restart = new ArrayList<>();
        monitor(restart).recoverAfterRestart();
        assertEquals(List.of(), restart);

        // a crash or a dead battery is
        now.addAndGet(20 * MIN);
        power.set(new PowerState(false, 40));
        List<String> crash = new ArrayList<>();
        monitor(crash).recoverAfterRestart();
        assertEquals(List.of("online 20 battery"), crash);
    }

    @Test
    void alertsWaitForTheInternetAndKeepTheirOrderAndTime() {
        online.set(false);
        Outbox outbox = outbox();
        PowerAlerts alerts = new PowerAlerts(outbox, Set.of(42L), now::get);
        alerts.powerLost(80);
        now.addAndGet(60 * MIN);
        alerts.batteryLow(25, 60 * MIN);
        assertTrue(delivered.isEmpty());
        assertEquals(2, outboxDao.count());

        online.set(true);
        assertEquals(2, outbox.flush());
        assertEquals(0, outboxDao.count());
        assertTrue(delivered.get(0).startsWith("42: 🕓 ") && delivered.get(0).contains("Світло зникло"), delivered.get(0));
        assertTrue(delivered.get(1).startsWith("42: 🪫 Батарея 25%"), delivered.get(1));
    }

    @Test
    void undeliverableMessagesAreDropped() {
        Outbox outbox = newOutbox((chatId, text) -> {
            if (chatId == 1) {
                TelegramApiRequestException e = new TelegramApiRequestException("blocked");
                try {
                    var f = TelegramApiRequestException.class.getDeclaredField("errorCode");
                    f.setAccessible(true);
                    f.set(e, 403);
                } catch (ReflectiveOperationException ex) {
                    throw new RuntimeException(ex);
                }
                throw e;
            }
            delivered.add(chatId + ": " + text);
        });
        outbox.post(1, "a");
        outbox.post(2, "b");
        assertEquals(List.of("2: b"), delivered);
        assertEquals(0, outboxDao.count());
    }
}
