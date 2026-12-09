package ua.linkup.power;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.linkup.core.Config;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Reads whether the machine runs on mains power or on battery.
 * <ul>
 *   <li>Linux: /sys/class/power_supply/*: type "Mains" + online, type "Battery" + capacity</li>
 *   <li>Windows (development laptop): PowerShell, SystemInformation.PowerStatus</li>
 *   <li>POWER_OVERRIDE=mains|battery skips detection (tests, a desktop without a battery)</li>
 * </ul>
 * If detection fails the machine is treated as on mains, so a broken sensor never blocks the bot.
 */
public class PowerReader implements Supplier<PowerState> {

    private static final Logger log = LoggerFactory.getLogger(PowerReader.class);

    private static final File SYSFS = new File("/sys/class/power_supply");
    private static final String WINDOWS_QUERY = "Add-Type -AssemblyName System.Windows.Forms; "
            + "$p=[System.Windows.Forms.SystemInformation]::PowerStatus; "
            + "\"$($p.PowerLineStatus) $([int]($p.BatteryLifePercent*100))\"";

    private boolean warned;

    @Override
    public PowerState get() {
        String override = Config.POWER_OVERRIDE.toLowerCase(Locale.ROOT);
        if (override.equals("mains") || override.equals("ac")) return new PowerState(true, null);
        if (override.equals("battery")) return new PowerState(false, 50);
        try {
            if (SYSFS.isDirectory()) return readSysfs(SYSFS);
            if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return readWindows();
        } catch (Exception e) {
            if (!warned) {
                log.warn("Cannot read power state, assuming mains: {}", e.getMessage());
                warned = true;
            }
        }
        return new PowerState(true, null);
    }

    /** Parses a power_supply directory. No mains adapter found means a desktop/server: mains. */
    static PowerState readSysfs(File base) throws IOException {
        File[] supplies = base.listFiles(File::isDirectory);
        boolean sawMains = false, mainsOnline = false;
        Integer battery = null;
        if (supplies != null) {
            for (File supply : supplies) {
                String type = read(new File(supply, "type"));
                if ("Mains".equalsIgnoreCase(type)) {
                    sawMains = true;
                    if ("1".equals(read(new File(supply, "online")))) mainsOnline = true;
                } else if ("Battery".equalsIgnoreCase(type) && battery == null) {
                    String capacity = read(new File(supply, "capacity"));
                    if (capacity != null && capacity.matches("\\d{1,3}")) battery = Integer.parseInt(capacity);
                }
            }
        }
        return new PowerState(!sawMains || mainsOnline, battery);
    }

    private PowerState readWindows() throws IOException, InterruptedException {
        Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", WINDOWS_QUERY)
                .redirectErrorStream(true).start();
        if (!p.waitFor(15, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IOException("powershell timed out");
        }
        return parseWindows(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    /** Parses "Online 87" / "Offline 64" (PowerLineStatus and percent). */
    static PowerState parseWindows(String output) throws IOException {
        String[] parts = output.trim().split("\\s+");
        if (parts.length < 2) throw new IOException("unexpected output: " + output.trim());
        boolean onMains = !parts[0].equalsIgnoreCase("Offline");
        Integer percent = null;
        if (parts[1].matches("\\d{1,3}")) {
            int value = Integer.parseInt(parts[1]);
            if (value >= 0 && value <= 100) percent = value; // 255*100 means "no battery"
        }
        return new PowerState(onMains, percent);
    }

    private static String read(File file) throws IOException {
        return file.isFile() ? Files.readString(file.toPath()).trim() : null;
    }
}
