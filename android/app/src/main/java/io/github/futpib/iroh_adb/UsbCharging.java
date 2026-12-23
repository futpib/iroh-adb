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
            throw new IllegalStateException("Charging recovery skipped (" + name + "=" + actual + ")");
    }

    private static void checkBattery(File sys, boolean weakInput) throws IOException {
        File battery = new File(sys, "power_supply/battery");
        File usb = new File(sys, "power_supply/usb");
        require(usb, "moisture_detected", "0");
        if (!Set.of("Cool", "Good").contains(read(usb, "connector_health")))
            throw new IllegalStateException("Check the USB connector temperature");
        require(battery, "health", "Good");
        require(battery, "input_suspend", "0");
        require(battery, "battery_charging_enabled", "1");
        int temperature = Integer.parseInt(read(battery, "temp"));
        int level = Integer.parseInt(read(battery, "capacity"));
        if (temperature < 100 || temperature > 400 || level < 1 || level >= THRESHOLD)
            throw new IllegalStateException("Battery is outside the recovery conditions");
        if (weakInput) {
            require(battery, "status", "Charging");
            int limit = Integer.parseInt(read(usb, "current_max"));
            if (limit <= 0 || limit > 100_000)
                throw new IllegalStateException("USB input is no longer limited to 100 mA or less");
        } else if (!Set.of("Discharging", "Not charging").contains(read(battery, "status"))) {
            throw new IllegalStateException("Battery is outside the recovery conditions");
        }
    }

    private static boolean hasEthernetHub(File sys) throws IOException {
        File[] interfaces = new File(sys, "net").listFiles(file -> file.getName().matches("eth[0-9]+"));
        if (interfaces == null) return false;
        for (File iface : interfaces) {
            File device = new File(iface, "device").getCanonicalFile();
            if (device.isDirectory() && device.getPath().matches(".*/usb[0-9]+/[0-9]+-[0-9]+/[0-9]+-[0-9]+[.][0-9.]+/.*"))
                return true;
        }
        return false;
    }

    private static File sourcePort(File sys, File pd) throws IOException {
        File[] ports = new File(sys, "typec").listFiles(file -> file.getName().matches("port[0-9]+"));
        if (ports == null || ports.length != 1 ||
                !Files.isSameFile(new File(ports[0], "device").toPath(), new File(pd, "device").toPath()))
            throw new IllegalStateException("Could not identify a single matching USB-C port");
        File port = ports[0];
        File partner = new File(port.getParentFile(), port.getName() + "-partner");
        if (!partner.isDirectory() || !read(port, "power_role").contains("[source]") ||
                !read(port, "data_role").contains("[host]") || !read(port, "port_type").contains("[dual]"))
            throw new IllegalStateException("Expected a connected dual-role USB-C host supplying power");
        // A dock running from the phone may lose its PD contract and still enumerate Ethernet.
        if (!read(new File(sys, "power_supply/usb"), "pd_active").equals("1") &&
                !read(partner, "supports_usb_power_delivery").equals("yes") && !hasEthernetHub(sys))
            throw new IllegalStateException("No USB Power Delivery partner or Ethernet dock detected");
        return port;
    }

    interface RoleChange {
        void request(File port) throws Exception;
    }

    static String reset(File sys) throws Exception {
        return reset(sys, false);
    }

    static String reset(File sys, boolean weakInput) throws Exception {
        return reset(sys, weakInput, port -> Files.write(new File(port, "power_role").toPath(),
                "sink\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE),
                UsbDockRoot::reconnectAsSink);
    }

    static String reset(File sys, boolean weakInput, RoleChange swap, RoleChange reconnect) throws Exception {
        File[] ports = new File(sys, "usbpd").listFiles(file -> file.getName().matches("usbpd[0-9]+"));
        if (ports == null || ports.length != 1)
            throw new IllegalStateException("Expected one USB Power Delivery controller");
        File pd = ports[0];
        File usb = new File(sys, "power_supply/usb");
        require(pd, "current_dr", "dfp");
        checkBattery(sys, weakInput);
        if (!weakInput && read(pd, "current_pr").equals("source")) {
            File port = sourcePort(sys, pd);
            // A PD power swap leaves the Ethernet data role alone. Some docks reject it.
            try {
                swap.request(port);
            } catch (IOException rejected) {
                // The controller can time out while the role change is still completing.
                Thread.sleep(500);
            }
            if (read(pd, "current_pr").equals("sink")) return "USB power role swap";
            require(pd, "current_pr", "source");
            require(pd, "current_dr", "dfp");
            checkBattery(sys, false);
            reconnect.request(sourcePort(sys, pd));
            return "USB-C reconnect as power sink";
        }
        require(pd, "current_pr", "sink");
        require(usb, "pd_active", "1");
        require(usb, "present", "1");
        Files.write(new File(pd, "hard_reset").toPath(), "1\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE);
        return "USB PD reset";
    }
}
