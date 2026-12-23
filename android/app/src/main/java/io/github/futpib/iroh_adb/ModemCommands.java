package io.github.futpib.iroh_adb;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class ModemCommands {
    public static String run(String apk, String action, String configuration, boolean root) throws Exception {
        if (!Set.of("ethernet-start", "ethernet-stop", "hotspot-start", "hotspot-stop", "hotspot-status",
                "hotspot-validate", "wifi-off", "data-on", "mobile", "ethernet-gro-off",
                "usb-dock-recover", "usb-charge-recover", "usb-charge-weak").contains(action))
            throw new IllegalArgumentException("Unknown modem action");
        if (configuration.length() > 4096) throw new IllegalArgumentException("Configuration is too large");
        if (action.startsWith("usb-") && !root)
            throw new IllegalArgumentException("USB dock recovery requires root modem access");
        if (action.equals("ethernet-gro-off")) {
            if (!root) throw new IllegalArgumentException("The Ethernet GRO workaround requires root modem access");
            if (!configuration.matches("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,14}"))
                throw new IllegalArgumentException("Invalid Ethernet interface");
        }
        String command = switch (action) {
            case "ethernet-gro-off" -> "ethtool -K '" + configuration + "' gro off && ethtool -k '" + configuration + "'";
            case "wifi-off" -> "svc wifi disable";
            case "data-on" -> "svc data enable";
            case "mobile" -> "svc data disable; sleep 2; svc data enable";
            case "usb-dock-recover", "usb-charge-recover", "usb-charge-weak" -> "export CLASSPATH='" + apk.replace("'", "'\\''") + "'; exec /system/bin/app_process / io.github.futpib.iroh_adb.UsbDockRoot " + action;
            default -> "export CLASSPATH='" + apk.replace("'", "'\\''") + "'; exec /system/bin/app_process / io.github.futpib.iroh_adb.ModemRoot " + action;
        };
        Process process = new ProcessBuilder(root ? "su" : "sh", "-c", command).redirectErrorStream(true).start();
        FutureTask<String> reader = new FutureTask<>(() -> {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = process.getInputStream().read(buffer)) != -1) {
                int remaining = Math.max(0, 8192 - output.size());
                output.write(buffer, 0, Math.min(count, remaining));
            }
            return output.toString(StandardCharsets.UTF_8.name());
        });
        Thread thread = new Thread(reader, "modem-output");
        thread.setDaemon(true);
        thread.start();
        try {
            try (var input = process.getOutputStream()) {
                if (action.equals("hotspot-start") || action.equals("hotspot-validate"))
                    input.write((configuration + "\n").getBytes(StandardCharsets.UTF_8));
            }
            if (!process.waitFor(25, TimeUnit.SECONDS)) throw new IllegalStateException("Modem operation timed out. Check the selected access method.");
            String output = reader.get(3, TimeUnit.SECONDS);
            if (process.exitValue() != 0) throw new IllegalStateException(output.isBlank() ? "Modem access was denied" : output.substring(Math.max(0, output.length() - 800)));
            if (action.equals("ethernet-gro-off") && output.lines().noneMatch(line -> line.trim().matches("generic-receive-offload: off(?: \\[fixed\\])?")))
                throw new IllegalStateException("Could not verify that Ethernet GRO is disabled on " + configuration);
            return output;
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            if (reader.isDone()) process.getInputStream().close();
            reader.cancel(true);
        }
    }
}
