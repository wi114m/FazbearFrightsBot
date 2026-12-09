package ua.linkup.power;

import ua.linkup.core.Messages;
import ua.linkup.storage.PowerDao;

import java.time.Instant;
import java.util.List;
import java.util.function.LongSupplier;

/** /power: is there power now, hours without power today and this week, the last outage. */
public class PowerStats {

    private static final long WEEK_MS = 7L * 24 * 60 * 60 * 1000;

    private final PowerMonitor monitor;
    private final PowerDao dao;
    private final LongSupplier clock;

    public PowerStats(PowerMonitor monitor, PowerDao dao) {
        this(monitor, dao, System::currentTimeMillis);
    }

    PowerStats(PowerMonitor monitor, PowerDao dao, LongSupplier clock) {
        this.monitor = monitor;
        this.dao = dao;
        this.clock = clock;
    }

    public String report(String lang) {
        long now = clock.getAsLong();
        long startOfDay = Instant.ofEpochMilli(now).atZone(PowerTexts.zone()).toLocalDate()
                .atStartOfDay(PowerTexts.zone()).toInstant().toEpochMilli();

        StringBuilder sb = new StringBuilder(Messages.get(lang, "power_title")).append("\n\n");
        if (monitor.onBattery()) {
            Long since = monitor.outageStart();
            sb.append(Messages.format(lang, "power_now_off", PowerTexts.time(since != null ? since : now, now),
                    PowerTexts.battery(lang, monitor.batteryPercent())));
        } else {
            sb.append(Messages.get(lang, "power_now_on"));
        }

        List<PowerDao.Outage> week = dao.overlapping(now - WEEK_MS, now).stream()
                .filter(PowerDao.Outage::isPowerCut).toList();
        if (week.isEmpty()) {
            return sb.append("\n").append(Messages.get(lang, "power_none")).toString();
        }
        long[] today = total(week, startOfDay, now);
        long[] total = total(week, now - WEEK_MS, now);
        sb.append("\n").append(Messages.format(lang, "power_today", PowerTexts.duration(lang, today[0]), today[1]));
        sb.append("\n").append(Messages.format(lang, "power_week", PowerTexts.duration(lang, total[0]), total[1]));

        PowerDao.Outage last = week.get(week.size() - 1);
        if (last.endedAt() != null) {
            sb.append("\n").append(Messages.format(lang, "power_last",
                    PowerTexts.time(last.startedAt(), now), PowerTexts.time(last.endedAt(), now),
                    PowerTexts.duration(lang, last.endedAt() - last.startedAt())));
        }
        return sb.toString();
    }

    /** {milliseconds without power inside [from, to), number of outages touching it}. */
    static long[] total(List<PowerDao.Outage> outages, long from, long to) {
        long millis = 0, count = 0;
        for (PowerDao.Outage o : outages) {
            long start = Math.max(o.startedAt(), from), end = Math.min(o.endOr(to), to);
            if (end > start) { millis += end - start; count++; }
        }
        return new long[]{millis, count};
    }
}
