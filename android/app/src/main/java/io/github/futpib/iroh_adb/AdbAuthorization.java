package io.github.futpib.iroh_adb;

import android.os.IBinder;
import org.json.JSONObject;
import java.io.File;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class AdbAuthorization {
    public static String run(String apk, String action, String key) throws Exception {
        if (!Set.of("status", "authorize", "revoke").contains(action)) throw new IllegalArgumentException("Unknown authorization action");
        key = AdbKey.normalize(key);
        String command = "export CLASSPATH='" + apk.replace("'", "'\\''") + "'; exec /system/bin/app_process / io.github.futpib.iroh_adb.AdbAuthorization " + action;
        Process process = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
        FutureTask<String> reader = new FutureTask<>(() -> new String(process.getInputStream().readNBytes(8192), StandardCharsets.UTF_8));
        Thread thread = new Thread(reader, "adb-authorization");
        thread.setDaemon(true);
        thread.start();
        try {
            try (var input = process.getOutputStream()) { input.write((key + "\n").getBytes(StandardCharsets.UTF_8)); }
            if (!process.waitFor(20, TimeUnit.SECONDS)) throw new IllegalStateException("ADB authorization timed out; check root access");
            String output = reader.get(3, TimeUnit.SECONDS);
            if (process.exitValue() != 0) throw new IllegalStateException(output.isBlank() ? "Root access is required to manage ADB keys" : output.substring(Math.max(0, output.length() - 800)).trim());
            return output.lines().filter(line -> line.startsWith("{")).reduce((first, last) -> last).orElseThrow();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
            reader.cancel(true);
        }
    }

    private static boolean contains(String path, String key) throws Exception {
        File file = new File(path);
        if (!file.exists()) return false;
        String contents = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        return contents.contains(key.split(" ", 2)[0]);
    }

    private static JSONObject status(String key) throws Exception {
        boolean active = contains("/data/misc/adb/adb_keys", key);
        boolean persisted = contains("/data/misc/adb/adb_temp_keys.xml", key);
        return new JSONObject().put("fingerprint", AdbKey.fingerprint(key))
            .put("authorized", active && persisted).put("present", active || persisted);
    }

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) throw new IllegalStateException("Root access is required to manage ADB keys");
            if (args.length != 1 || !Set.of("status", "authorize", "revoke").contains(args[0])) throw new IllegalArgumentException("Unknown authorization action");
            String key = AdbKey.normalize(new BufferedReader(new InputStreamReader(System.in)).readLine());
            JSONObject before = status(key);
            if (args[0].equals("status") || (args[0].equals("authorize") && before.getBoolean("authorized")) ||
                    (args[0].equals("revoke") && !before.getBoolean("present"))) {
                System.out.println(before);
                return;
            }
            IBinder binder = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "adb");
            Class<?> manager = Class.forName("android.debug.IAdbManager");
            Object service = Class.forName("android.debug.IAdbManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
            if (args[0].equals("authorize")) manager.getMethod("allowDebugging", boolean.class, String.class).invoke(service, true, key);
            else manager.getMethod("unpairDevice", String.class).invoke(service, AdbKey.fingerprint(key));
            for (int attempt = 0; attempt < 30; attempt++) {
                Thread.sleep(100);
                JSONObject result = status(key);
                if (args[0].equals("authorize") ? result.getBoolean("authorized") : !result.getBoolean("present")) {
                    System.out.println(result);
                    return;
                }
            }
            throw new IllegalStateException(args[0].equals("authorize")
                ? "Android did not save this key. Run iroh-adb connect on that computer so its authorization request is pending, then try again."
                : "Android did not revoke this key. Use Developer options to revoke debugging authorizations, then check again.");
        } catch (Exception failure) {
            Throwable cause = failure;
            while (cause.getCause() != null) cause = cause.getCause();
            System.err.println(cause.getMessage());
            System.exit(1);
        }
    }
}
