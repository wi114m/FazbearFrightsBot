package ua.linkup.power;

import ua.linkup.core.Config;
import ua.linkup.core.Outbox;

import java.util.Collection;

/**
 * Power events for admins, through the {@link Outbox}: the first of them usually cannot be sent
 * (no internet without power), so they arrive as a short history once the internet is back.
 */
public class PowerAlerts implements PowerListener {

    private static final String LANG = "uk";
    static final String BATTERY = "battery";

    private final Outbox outbox;
    private final Collection<Long> admins;
    private final java.util.function.LongSupplier clock;

    public PowerAlerts(Outbox outbox, Collection<Long> admins) {
        this(outbox, admins, System::currentTimeMillis);
    }

    PowerAlerts(Outbox outbox, Collection<Long> admins, java.util.function.LongSupplier clock) {
        this.outbox = outbox;
        this.admins = admins;
        this.clock = clock;
    }

    @Override
    public void powerLost(Integer batteryPercent) {
        tell("🔴 Світло зникло, сервер на батареї" + percent(batteryPercent) + ".");
    }

    @Override
    public void powerBack(long outageMillis, Integer batteryPercent) {
        tell("🟢 Світло є. Відключення тривало " + PowerTexts.duration(LANG, outageMillis)
                + (batteryPercent != null ? ", батарея " + batteryPercent + "%" : "") + ".");
    }

    @Override
    public void batteryLow(int percent, long outageMillis) {
        // Only the latest level waits for the internet: 50 %, 25 %, 15 % would arrive as three messages
        tell("🪫 Батарея " + percent + "%, світла немає вже " + PowerTexts.duration(LANG, outageMillis) + "."
                + (!PowerSaver.enabled() && Config.POWER_SHUTDOWN_PERCENT > 0
                        ? " На " + Config.POWER_SHUTDOWN_PERCENT + "% сервер вимкнеться сам." : ""), BATTERY);
    }

    @Override
    public void batteryCritical(int percent) {
        tell("⛔ Батарея " + percent + "%: вимикаю сервер, щоб не зіпсувати базу. Увімкни його, коли буде світло.");
    }

    @Override
    public void backOnline(long downSince, long now, boolean lowBatteryShutdown, boolean stillOnBattery) {
        String reason = lowBatteryShutdown ? "сервер вимикався на низькому заряді" : "сервер або інтернет були недоступні";
        tell("✅ Бот знову онлайн. Не працював " + PowerTexts.duration(LANG, now - downSince)
                + " (з " + PowerTexts.time(downSince, now) + "): " + reason + "."
                + (stillOnBattery ? " Світла досі немає, працюю від батареї." : ""));
    }

    private void tell(String text) {
        tell(text, null);
    }

    private void tell(String text, String topic) {
        for (long admin : admins) outbox.post(admin, text, topic);
    }

    private static String percent(Integer p) {
        return p == null ? "" : " (" + p + "%)";
    }
}
