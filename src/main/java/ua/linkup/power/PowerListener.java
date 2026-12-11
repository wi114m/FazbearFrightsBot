package ua.linkup.power;

/** Power events from {@link PowerMonitor}; every method is optional. */
public interface PowerListener {

    /** Switched to battery. */
    default void powerLost(Integer batteryPercent) {}

    /** Mains power is back after an outage of the given length. */
    default void powerBack(long outageMillis, Integer batteryPercent) {}

    /** On battery the charge fell to a warning level (POWER_WARN_PERCENT); once per level per outage. */
    default void batteryLow(int percent, long outageMillis) {}

    /** On battery the charge stayed at or below POWER_SHUTDOWN_PERCENT; fired once. */
    default void batteryCritical(int percent) {}

    /**
     * The bot started after it was down since the given time (not after a quick or planned restart).
     * @param lowBatteryShutdown the bot itself shut the server down on low battery
     * @param stillOnBattery the power is still out
     */
    default void backOnline(long downSince, long now, boolean lowBatteryShutdown, boolean stillOnBattery) {}
}
