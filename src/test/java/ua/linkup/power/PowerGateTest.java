package ua.linkup.power;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Chat;
import org.telegram.telegrambots.meta.api.objects.Message;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import ua.linkup.core.FakeTelegram;
import ua.linkup.core.Messages;
import ua.linkup.storage.Database;
import ua.linkup.storage.PowerDao;

import java.io.File;
import java.time.LocalDateTime;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PowerGateTest {

    static final long MIN = 60_000;

    @TempDir File dir;
    Database db;
    PowerDao dao;
    final FakeTelegram tg = new FakeTelegram();
    // 2026-12-09 12:00 Kyiv
    final AtomicLong now = new AtomicLong(LocalDateTime.of(2026, 12, 9, 12, 0)
            .atZone(PowerTexts.zone()).toInstant().toEpochMilli());
    final AtomicReference<PowerState> power = new AtomicReference<>(new PowerState(true, 90));
    PowerMonitor monitor;
    PowerGate gate;

    @BeforeEach
    void open() throws Exception {
        db = new Database(new File(dir, "bot.db").getPath());
        dao = new PowerDao(db);
        monitor = new PowerMonitor(power::get, dao, now::get);
        monitor.recoverAfterRestart();
        gate = new PowerGate(tg, monitor, dao, now::get);
    }

    @AfterEach
    void close() { db.close(); }

    static Update message(long chatId, String chatType, String text, long sentAtMillis) {
        User user = new User(chatId, "Ann", false);
        user.setLanguageCode("uk");
        Chat chat = new Chat(chatId, chatType);
        Message m = new Message();
        m.setChat(chat);
        m.setFrom(user);
        m.setText(text);
        m.setDate((int) (sentAtMillis / 1000));
        Update u = new Update();
        u.setMessage(m);
        return u;
    }

    @Test
    void freshMessageOnMainsPassesThrough() {
        assertFalse(gate.intercept(message(1, "private", "hello", now.get())));
        assertTrue(tg.sent.isEmpty());
    }

    @Test
    void onBatteryEverythingIsRefused() {
        power.set(new PowerState(false, 64));
        now.addAndGet(MIN);
        monitor.check();

        assertTrue(gate.intercept(message(1, "private", "https://tiktok.com/x", now.get())));
        String notice = tg.sent.get(0);
        assertTrue(notice.contains("12:01") && notice.contains("64%"), notice);

        Update click = new Update();
        CallbackQuery cb = new CallbackQuery();
        cb.setId("cb1");
        cb.setFrom(new User(1L, "Ann", false));
        click.setCallbackQuery(cb);
        assertTrue(gate.intercept(click));
        assertEquals(1, tg.callbacks.size());
    }

    @Test
    void oldMessageAfterPowerCutGetsExplanationOnce() {
        long cutAt = now.get();
        power.set(new PowerState(false, 50));
        monitor.check();
        now.addAndGet(193 * MIN); // 15:13
        power.set(new PowerState(true, 20));
        monitor.check();

        long sentDuringOutage = cutAt + 100 * MIN;
        assertTrue(gate.intercept(message(1, "private", "song name", sentDuringOutage)));
        assertEquals(1, tg.sent.size());
        String notice = tg.sent.get(0);
        assertTrue(notice.contains("12:00") && notice.contains("15:13"), notice);

        // more old messages from the same chat: handled silently, no flood of notices
        assertTrue(gate.intercept(message(1, "private", "another", sentDuringOutage + MIN)));
        assertEquals(1, tg.sent.size());
        // a new message passes normally
        assertFalse(gate.intercept(message(1, "private", "fresh", now.get())));
    }

    @Test
    void oldGroupChatterIsDroppedButCommandsAnswered() {
        long sent = now.get() - 30 * MIN;
        assertTrue(gate.intercept(message(-100, "supergroup", "lol", sent)));
        assertTrue(tg.sent.isEmpty());
        assertTrue(gate.intercept(message(-100, "supergroup", "/mafia", sent)));
        assertEquals(Messages.get("uk", "offline_missed"), tg.sent.get(0));
    }

    @Test
    void restartIsNotCalledAPowerCut() {
        dao.insert(now.get() - 20 * MIN, now.get() - 5 * MIN, PowerDao.SOURCE_RESTART);
        assertTrue(gate.intercept(message(1, "private", "hi", now.get() - 10 * MIN)));
        assertEquals(Messages.get("uk", "restart_missed"), tg.sent.get(0));
    }

    @Test
    void statsSumOutagesAndSkipRestarts() {
        long n = now.get();
        dao.insert(n - 3 * 60 * MIN, n - 60 * MIN, PowerDao.SOURCE_BATTERY);     // today 09:00-11:00
        dao.insert(n - 26 * 60 * MIN, n - 25 * 60 * MIN, PowerDao.SOURCE_DOWNTIME); // yesterday, 1 h
        dao.insert(n - 30 * MIN, n - 20 * MIN, PowerDao.SOURCE_RESTART);          // not counted
        String report = new PowerStats(monitor, dao, now::get).report("uk");
        assertTrue(report.contains("Сьогодні без світла: 2 год 0 хв (відключень: 1)"), report);
        assertTrue(report.contains("За 7 днів: 3 год 0 хв (відключень: 2)"), report);
        assertTrue(report.contains("Останнє: 09:00 – 11:00"), report);
    }
}
