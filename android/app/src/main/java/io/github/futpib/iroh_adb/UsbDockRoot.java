package io.github.futpib.iroh_adb;

import org.json.JSONObject;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.nio.charset.StandardCharsets;

public final class UsbDockRoot {
    private static String read(File directory, String name) throws Exception {
        return new String(Files.readAllBytes(new File(directory, name).toPath()), StandardCharsets.UTF_8).trim();
    }

    static boolean connectedToComputer(File sys) throws Exception {
        File gadget = new File(sys, "android_usb/android0");
        if (new File(gadget, "state").exists() && !read(gadget, "state").equals("DISCONNECTED")) return true;
        File[] controllers = new File(sys, "udc").listFiles();
        if (controllers != null) for (File controller : controllers) {
            if (!read(controller, "state").equals("not attached")) return true;
        }
        return false;
    }

    static boolean waitForDock(File sys) throws Exception {
        File[] controllers = new File(sys, "usbpd").listFiles(file -> file.getName().matches("usbpd[0-9]+"));
        if (controllers == null || controllers.length == 0) return false;
        if (controllers.length != 1) return true;
        File pd = controllers[0];
        if (!read(pd, "current_pr").equals("sink") || !read(pd, "current_dr").equals("ufp")) return true;
        if (!read(pd, "contract").equals("explicit")) return true;
        // Bit 26 of the first fixed source PDO advertises USB communication.
        int pdo = Integer.parseUnsignedInt(read(pd, "pdo1"), 16);
        return (pdo & (1 << 26)) == 0;
    }

    static void requestHost(File port) throws Exception {
        // Forcing the source power role to get Ethernet can leave the phone powering the dock.
        Files.write(new File(port, "data_role").toPath(), "host\n".getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.WRITE);
    }

    static void reconnectAsSink(File port) throws Exception {
        File type = new File(port, "port_type");
        // This independent fallback also runs if the calling app is stopped mid-reset.
        Process watchdog = new ProcessBuilder("sh", "-c", "sleep 8; echo dual > \"$1\"", "sh", type.getAbsolutePath())
            .redirectOutput(new File("/dev/null")).redirectError(new File("/dev/null")).start();
        try {
            Files.write(type.toPath(), "sink\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE);
            Thread.sleep(2000);
        } finally {
            Files.write(type.toPath(), "dual\n".getBytes(StandardCharsets.UTF_8), StandardOpenOption.WRITE);
            watchdog.destroy();
        }
    }

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) throw new IllegalStateException("USB dock recovery requires root");
            if (args.length == 1 && (args[0].equals("usb-charge-recover") || args[0].equals("usb-charge-weak"))) {
                System.out.println(UsbCharging.reset(new File("/sys/class"), args[0].equals("usb-charge-weak")));
                return;
            }
            if (args.length != 1 || !args[0].equals("usb-dock-recover"))
                throw new IllegalArgumentException("Unknown USB dock action");
            if (connectedToComputer(new File("/sys/class"))) {
                System.out.println(new JSONObject().put("attempted", false).put("message", "USB data connection active, leaving roles unchanged"));
                return;
            }
            File[] devices = new File("/sys/bus/usb/devices").listFiles();
            if (devices != null) for (File device : devices) {
                if (device.getName().matches("[0-9]+-[0-9]+(?:\\.[0-9]+)*")) {
                    System.out.println(new JSONObject().put("attempted", false).put("message", "USB devices are already connected"));
                    return;
                }
            }
            if (waitForDock(new File("/sys/class"))) {
                System.out.println(new JSONObject().put("attempted", false).put("message", "Waiting for a USB data-capable dock in device mode"));
                return;
            }
            File[] ports = new File("/sys/class/typec").listFiles();
            if (ports != null) for (File port : ports) {
                if (!port.getName().matches("port[0-9]+") || !new File(port.getParentFile(), port.getName() + "-partner").exists()) continue;
                if (!read(port, "data_role").contains("[device]") || !read(port, "port_type").contains("[dual]")) continue;
                requestHost(port);
                System.out.println(new JSONObject().put("attempted", true).put("message", "Requested the USB host data role without switching power"));
                return;
            }
            System.out.println(new JSONObject().put("attempted", false).put("message", "Waiting for a connected USB-C dock with role control"));
        } catch (Exception failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        }
    }
}
