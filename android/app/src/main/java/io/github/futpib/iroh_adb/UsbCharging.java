package io.github.futpib.iroh_adb;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Set;

final class UsbCharging {
    static final int THRESHOLD = 55;

    private static String read(File dir, String name) throws IOException {
        return new String(Files.readAllBytes(new File(dir, name).toPath()), StandardCharsets.UTF_8).trim();
    }

    private static void require(File dir, String name, String expected) throws IOException {
        String actual = read(dir, name);
        if (!actual.equals(expected))
            throw new IllegalStateException("USB PD reset skipped (" + name + "=" + actual + ")");
    }

    static void reset(File sys) throws IOException {
        File battery = new File(sys, "power_supply/battery");
        File usb = new File(sys, "power_supply/usb");
        File[] ports = new File(sys, "usbpd").listFiles(file -> file.getName().matches("usbpd[0-9]+"));
        if (ports == null || ports.length != 1)
            throw new IllegalStateException("Expected one USB Power Delivery controller");
        File port = ports[0];
        require(port, "current_pr", "sink");
        require(port, "current_dr", "dfp");
        require(usb, "pd_active", "1");
        require(usb, "present", "1");
        require(usb, "moisture_detected", "0");
        if (!Set.of("Cool", "Good").contains(read(usb, "connector_health")))
            throw new IllegalStateException("Check the USB connector temperature");
        require(battery, "health", "Good");
        require(battery, "input_suspend", "0");
        require(battery, "battery_charging_enabled", "1");
        int temperature = Integer.parseInt(read(battery, "temp"));
        int level = Integer.parseInt(read(battery, "capacity"));
        if (temperature < 100 || temperature > 400 || level < 1 || level >= THRESHOLD ||
                !Set.of("Discharging", "Not charging").contains(read(battery, "status")))
            throw new IllegalStateException("Battery is outside the recovery conditions");
        Files.write(new File(port, "hard_reset").toPath(), "1\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE);
    }
}
