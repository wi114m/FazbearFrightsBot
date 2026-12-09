package ua.linkup.admin;

import ua.linkup.core.Config;
import ua.linkup.core.Tasks;
import ua.linkup.power.PowerMonitor;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** /status: uptime, CPU, RAM, disk, temperature, power and the task queue. */
public class ServerStatus {

    private final Tasks tasks;
    private final PowerMonitor power;
    private final YtDlpUpdater ytDlp;

    public ServerStatus(Tasks tasks, PowerMonitor power, YtDlpUpdater ytDlp) {
        this.tasks = tasks;
        this.power = power;
        this.ytDlp = ytDlp;
    }

    public String render() {
        StringBuilder sb = new StringBuilder("🖥 Стан сервера\n\n");
        long botUptime = ManagementFactory.getRuntimeMXBean().getUptime();
        sb.append("⏱ Бот працює: ").append(duration(botUptime));
        Long systemUptime = systemUptimeMillis();
        if (systemUptime != null) sb.append(", сервер: ").append(duration(systemUptime));
        sb.append('\n');

        var os = ManagementFactory.getOperatingSystemMXBean();
        StringBuilder cpu = new StringBuilder("🧠 CPU: ");
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            // The first reading only starts the measurement; the second covers the pause
            sun.getCpuLoad();
            try { Thread.sleep(700); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            double load = sun.getCpuLoad();
            cpu.append(load >= 0 ? Math.round(load * 100) + "%" : "?");
        }
        double avg = os.getSystemLoadAverage();
        if (avg >= 0) cpu.append(String.format(Locale.ROOT, ", load %.2f", avg));
        cpu.append(" (").append(os.getAvailableProcessors()).append(" потоки)");
        sb.append(cpu).append('\n');

        Integer temp = cpuTemperature();
        if (temp != null) sb.append("🌡 Температура: ").append(temp).append(" °C\n");

        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            long total = sun.getTotalMemorySize();
            Long available = memAvailable();
            long free = available != null ? available : sun.getFreeMemorySize();
            sb.append("💾 RAM: ").append(gb(total - free)).append(" / ").append(gb(total)).append(" ГБ");
        }
        Runtime rt = Runtime.getRuntime();
        sb.append(" (бот: ").append((rt.totalMemory() - rt.freeMemory()) / 1048576).append(" МБ)\n");

        File disk = new File(Config.DOWNLOADS_DIR).getAbsoluteFile();
        if (disk.exists()) {
            sb.append("🗄 Диск: вільно ").append(gb(disk.getUsableSpace())).append(" з ").append(gb(disk.getTotalSpace())).append(" ГБ\n");
        }
        File db = new File(Config.DB_PATH);
        if (db.exists()) sb.append("🗃 База: ").append(db.length() / 1024).append(" КБ\n");

        if (power.onBattery()) {
            sb.append("⚡ Живлення: батарея").append(power.batteryPercent() != null ? " " + power.batteryPercent() + "%" : "").append('\n');
        } else {
            sb.append("🔌 Живлення: мережа").append(power.batteryPercent() != null ? ", батарея " + power.batteryPercent() + "%" : "").append('\n');
        }

        sb.append("📦 Черга: виконується ").append(tasks.activeHeavy()).append(" з ").append(Config.MAX_HEAVY_TASKS)
                .append(", чекає ").append(tasks.queuedHeavy()).append('\n');
        sb.append("🎬 yt-dlp: ").append(ytDlp.version());
        if (ytDlp.lastResult() != null) sb.append("\n   оновлення: ").append(ytDlp.lastResult());
        return sb.toString();
    }

    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.1f", bytes / 1073741824.0);
    }

    static String duration(long millis) {
        long minutes = millis / 60000, hours = minutes / 60, days = hours / 24;
        if (days > 0) return days + " д " + hours % 24 + " год";
        if (hours > 0) return hours + " год " + minutes % 60 + " хв";
        return minutes + " хв";
    }

    private static Long systemUptimeMillis() {
        try {
            String s = Files.readString(Path.of("/proc/uptime")).trim().split("\\s+")[0];
            return (long) (Double.parseDouble(s) * 1000);
        } catch (Exception e) {
            return null;
        }
    }

    /** MemAvailable from /proc/meminfo (free + reclaimable cache); null off Linux. */
    private static Long memAvailable() {
        try {
            for (String line : Files.readAllLines(Path.of("/proc/meminfo"))) {
                if (line.startsWith("MemAvailable:")) return Long.parseLong(line.replaceAll("\\D", "")) * 1024;
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Hottest thermal zone, in °C; null if the system does not expose one. */
    private static Integer cpuTemperature() {
        File[] zones = new File("/sys/class/thermal").listFiles((d, n) -> n.startsWith("thermal_zone"));
        if (zones == null) return null;
        Integer max = null;
        for (File zone : zones) {
            try {
                int milli = Integer.parseInt(Files.readString(new File(zone, "temp").toPath()).trim());
                int c = milli / 1000;
                if (c > 0 && c < 150 && (max == null || c > max)) max = c;
            } catch (Exception ignored) {}
        }
        return max;
    }
}
