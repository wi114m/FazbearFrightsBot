package ua.linkup.admin;

import ua.linkup.storage.DownloadDao;
import ua.linkup.storage.UserDao;

import java.util.Locale;
import java.util.Map;
import java.util.function.LongSupplier;

/** /stats: users and downloads for today and the last 7 days. */
public class StatsReport {

    private static final long DAY = 24L * 60 * 60 * 1000;

    private final UserDao users;
    private final DownloadDao downloads;
    private final LongSupplier clock;

    public StatsReport(UserDao users, DownloadDao downloads) {
        this(users, downloads, System::currentTimeMillis);
    }

    StatsReport(UserDao users, DownloadDao downloads, LongSupplier clock) {
        this.users = users;
        this.downloads = downloads;
        this.clock = clock;
    }

    public String render() {
        long now = clock.getAsLong();
        DownloadDao.Summary day = downloads.summary(now - DAY);
        DownloadDao.Summary week = downloads.summary(now - 7 * DAY);

        StringBuilder sb = new StringBuilder("📊 Статистика\n\n");
        sb.append("👥 Користувачі: ").append(users.count()).append('\n');
        sb.append("   активні за добу: ").append(users.countActiveSince(now - DAY))
                .append(", за тиждень: ").append(users.countActiveSince(now - 7 * DAY)).append('\n');
        sb.append("   нові за добу: ").append(users.countNewSince(now - DAY))
                .append(", за тиждень: ").append(users.countNewSince(now - 7 * DAY)).append('\n');
        sb.append("   забанені: ").append(users.countBanned())
                .append(", заблокували бота: ").append(users.countBlocked()).append("\n\n");

        sb.append("📥 Завантаження за добу: ").append(line(day)).append('\n');
        sb.append("📥 За тиждень: ").append(line(week)).append('\n');

        Map<String, Integer> top = downloads.topSources(now - 7 * DAY, 8);
        if (!top.isEmpty()) {
            sb.append("\n🏆 Топ джерел (7 днів):\n");
            int i = 1;
            for (Map.Entry<String, Integer> e : top.entrySet()) {
                sb.append(i++).append(". ").append(e.getKey()).append(" — ").append(e.getValue()).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static String line(DownloadDao.Summary s) {
        return s.ok() + " ✅, " + s.failed() + " ❌, з кешу " + s.fromCache()
                + ", " + String.format(Locale.ROOT, "%.1f", s.bytes() / 1048576.0) + " МБ";
    }
}
