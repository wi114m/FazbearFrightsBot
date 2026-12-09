package ua.linkup.power;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

class PowerReaderTest {

    private static void supply(File base, String name, String type, String file, String value) throws Exception {
        File dir = new File(base, name);
        dir.mkdirs();
        Files.writeString(new File(dir, "type").toPath(), type + "\n");
        Files.writeString(new File(dir, file).toPath(), value + "\n");
    }

    @Test
    void laptopOnMains(@TempDir File base) throws Exception {
        supply(base, "ADP1", "Mains", "online", "1");
        supply(base, "BAT0", "Battery", "capacity", "87");
        assertEquals(new PowerState(true, 87), PowerReader.readSysfs(base));
    }

    @Test
    void laptopOnBattery(@TempDir File base) throws Exception {
        supply(base, "ACAD", "Mains", "online", "0");
        supply(base, "BAT1", "Battery", "capacity", "42");
        assertEquals(new PowerState(false, 42), PowerReader.readSysfs(base));
    }

    @Test
    void machineWithoutAdapterCountsAsMains(@TempDir File base) throws Exception {
        supply(base, "hidpp_battery_0", "Battery", "capacity", "60"); // a wireless mouse
        assertTrue(PowerReader.readSysfs(base).onMains());
        assertTrue(PowerReader.readSysfs(new File(base, "missing")).onMains());
    }

    @Test
    void parsesWindowsPowerStatus() throws Exception {
        assertEquals(new PowerState(true, 100), PowerReader.parseWindows("Online 100\r\n"));
        assertEquals(new PowerState(false, 64), PowerReader.parseWindows("Offline 64"));
        assertEquals(new PowerState(true, null), PowerReader.parseWindows("Online 25500")); // no battery
        assertThrows(Exception.class, () -> PowerReader.parseWindows("error"));
    }
}
