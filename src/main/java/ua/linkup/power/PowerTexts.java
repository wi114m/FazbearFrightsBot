package ua.linkup.power;

import ua.linkup.core.Config;
import ua.linkup.core.Messages;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** Times and durations as users read them: "14:02", "08.12 14:02", "3 год 13 хв". */
final class PowerTexts {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY_TIME = DateTimeFormatter.ofPattern("dd.MM HH:mm");

    private PowerTexts() {}

    static ZoneId zone() {
        try {
            return ZoneId.of(Config.TIMEZONE);
        } catch (Exception e) {
            return ZoneId.systemDefault();
        }
    }

    /** "14:02" if the time is today, otherwise "08.12 14:02". */
    static String time(long millis, long now) {
        ZonedDateTime t = Instant.ofEpochMilli(millis).atZone(zone());
        boolean today = t.toLocalDate().equals(Instant.ofEpochMilli(now).atZone(zone()).toLocalDate());
        return (today ? TIME : DAY_TIME).format(t);
    }

    static String duration(String lang, long millis) {
        long minutes = Math.max(1, Math.round(millis / 60000.0));
        long hours = minutes / 60;
        return hours > 0
                ? Messages.format(lang, "dur_hm", hours, minutes % 60)
                : Messages.format(lang, "dur_m", minutes);
    }

    static String battery(String lang, Integer percent) {
        return percent == null ? "" : Messages.format(lang, "battery_suffix", percent);
    }
}
