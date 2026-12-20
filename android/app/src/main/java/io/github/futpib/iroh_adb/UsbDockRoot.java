package io.github.futpib.iroh_adb;

import org.json.JSONObject;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;

public final class UsbDockRoot {
    private static String read(File directory, String name) throws Exception {
        return new String(Files.readAllBytes(new File(directory, name).toPath()), StandardCharsets.UTF_8).trim();
    }

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) throw new IllegalStateException("USB dock recovery requires root");
            if (args.length == 1 && args[0].equals("usb-charge-recover")) {
                UsbCharging.reset(new File("/sys/class"));
                System.out.println("USB PD reset requested");
                return;
            }
            if (args.length != 1 || !args[0].equals("usb-dock-recover"))
                throw new IllegalArgumentException("Unknown USB dock action");
            File[] devices = new File("/sys/bus/usb/devices").listFiles();
            if (devices != null) for (File device : devices) {
                if (device.getName().matches("[0-9]+-[0-9]+(?:\\.[0-9]+)*")) {
                    System.out.println(new JSONObject().put("attempted", false).put("message", "USB devices are already connected"));
                    return;
                }
            }
            File[] ports = new File("/sys/class/typec").listFiles();
            if (ports != null) for (File port : ports) {
                if (!port.getName().matches("port[0-9]+") || !new File(port.getParentFile(), port.getName() + "-partner").exists()) continue;
                if (!read(port, "data_role").contains("[device]") || !read(port, "port_type").contains("[dual]")) continue;
                File role = new File(port, "port_type");
                String path = role.getAbsolutePath();
                // This independent fallback also runs if the calling app is stopped mid-reset.
                Process watchdog = new ProcessBuilder("sh", "-c", "sleep 8; echo dual > " + path)
                    .redirectOutput(new File("/dev/null")).redirectError(new File("/dev/null")).start();
                try {
                    Files.write(role.toPath(), "source\n".getBytes(StandardCharsets.UTF_8));
                    Thread.sleep(2000);
                } finally {
                    Files.write(role.toPath(), "dual\n".getBytes(StandardCharsets.UTF_8));
                    watchdog.destroy();
                }
                System.out.println(new JSONObject().put("attempted", true).put("message", "USB role reset completed; automatic negotiation restored"));
                return;
            }
            System.out.println(new JSONObject().put("attempted", false).put("message", "Waiting for a connected USB-C dock with role control"));
        } catch (Exception failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        }
    }
}
