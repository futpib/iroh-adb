package io.github.futpib.iroh_adb;

import android.content.Context;
import android.net.TetheringManager;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiManager;
import android.os.Looper;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

public final class ModemRoot {
    private static Object invoke(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static JSONObject hotspotStatus(WifiManager wifi) throws Exception {
        JSONObject result = new JSONObject();
        CountDownLatch initial = new CountDownLatch(3);
        boolean[] received = new boolean[3];
        Class<?> callbackType = Class.forName("android.net.wifi.WifiManager$SoftApCallback");
        Object callback = Proxy.newProxyInstance(callbackType.getClassLoader(), new Class<?>[]{callbackType}, (proxy, method, args) -> {
            synchronized (result) {
                switch (method.getName()) {
                    case "onStateChanged":
                        int state = (Integer) (args[0] instanceof Integer ? args[0] : invoke(args[0], "getState"));
                        result.put("apState", state);
                        result.put("failureReason", args.length > 1 ? args[1] : state == 14 ? invoke(args[0], "getFailureReason") : 0);
                        if (!received[0]) { received[0] = true; initial.countDown(); }
                        break;
                    case "onConnectedClientsChanged":
                        Object clients = args[args.length - 1];
                        if (clients instanceof List) result.put("clients", ((List<?>) clients).size());
                        if (!received[1]) { received[1] = true; initial.countDown(); }
                        break;
                    case "onInfoChanged":
                        Object info = args[0];
                        if (!(info instanceof List)) break;
                        info = ((List<?>) info).isEmpty() ? null : ((List<?>) info).get(0);
                        if (info != null) {
                            result.put("frequency", invoke(info, "getFrequency"));
                            result.put("wifiStandard", invoke(info, "getWifiStandard"));
                        }
                        if (!received[2]) { received[2] = true; initial.countDown(); }
                        break;
                    case "hashCode": return System.identityHashCode(proxy);
                    case "equals": return proxy == args[0];
                    case "toString": return "IrohModemStatus";
                }
            }
            return null;
        });
        wifi.getClass().getMethod("registerSoftApCallback", Executor.class, callbackType).invoke(wifi, (Executor) Runnable::run, callback);
        try { initial.await(2, TimeUnit.SECONDS); }
        finally { wifi.getClass().getMethod("unregisterSoftApCallback", callbackType).invoke(wifi, callback); }
        synchronized (result) { return new JSONObject(result.toString()); }
    }

    private static void configureHotspot(WifiManager wifi, JSONObject value) throws Exception {
        String ssid = value.getString("ssid");
        String password = value.getString("password");
        String band = value.getString("band");
        if (ssid.isBlank() || ssid.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 32)
            throw new IllegalArgumentException("Hotspot name must be 1–32 UTF-8 bytes");
        if (!password.matches("[\\x20-\\x7e]{8,63}"))
            throw new IllegalArgumentException("Use 8–63 printable ASCII characters for the hotspot password");
        int selectedBand;
        if (band.equals("2.4")) selectedBand = SoftApConfiguration.BAND_2GHZ;
        else if (band.equals("5")) selectedBand = SoftApConfiguration.BAND_5GHZ;
        else if (band.equals("auto")) selectedBand = SoftApConfiguration.BAND_2GHZ | SoftApConfiguration.BAND_5GHZ;
        else throw new IllegalArgumentException("Unknown hotspot band");
        SoftApConfiguration.Builder builder = new SoftApConfiguration.Builder();
        builder.getClass().getMethod("setSsid", String.class).invoke(builder, ssid);
        builder.getClass().getMethod("setPassphrase", String.class, int.class).invoke(builder, password, SoftApConfiguration.SECURITY_TYPE_WPA2_PSK);
        builder.getClass().getMethod("setBand", int.class).invoke(builder, selectedBand);
        builder.getClass().getMethod("setAutoShutdownEnabled", boolean.class).invoke(builder, false);
        boolean saved = (Boolean) wifi.getClass().getMethod("setSoftApConfiguration", SoftApConfiguration.class).invoke(wifi, builder.build());
        if (!saved) throw new IllegalStateException("Android rejected the hotspot configuration. Try Automatic or 2.4 GHz.");
    }

    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) throw new IllegalStateException("Root access is required");
            if (args.length != 1) throw new IllegalArgumentException("Expected a modem action");
            Looper.prepareMainLooper();
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Object activity = thread.getMethod("systemMain").invoke(null);
            Context context = (Context) thread.getMethod("getSystemContext").invoke(activity);
            TetheringManager manager = context.getSystemService(TetheringManager.class);
            WifiManager wifi = context.getSystemService(WifiManager.class);
            String action = args[0];
            if (action.equals("hotspot-status")) {
                System.out.println(hotspotStatus(wifi));
                System.exit(0);
            }
            int type = action.startsWith("ethernet-") ? 5 : 0;
            if (action.equals("hotspot-start")) {
                String input = new BufferedReader(new InputStreamReader(System.in)).readLine();
                configureHotspot(wifi, new JSONObject(input));
            }
            if (action.equals("ethernet-start") || action.equals("hotspot-start")) {
                CountDownLatch done = new CountDownLatch(1);
                int[] result = {-1};
                manager.startTethering(new TetheringManager.TetheringRequest.Builder(type).build(), Runnable::run,
                    new TetheringManager.StartTetheringCallback() {
                        public void onTetheringStarted() { result[0] = 0; done.countDown(); }
                        public void onTetheringFailed(int error) { result[0] = error; done.countDown(); }
                    });
                if (!done.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Tethering request timed out");
                if (result[0] != 0 && result[0] != TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST)
                    throw new IllegalStateException("Android could not start tethering (error " + result[0] + "). For hotspot, try Automatic or 2.4 GHz.");
            } else if (action.equals("ethernet-stop") || action.equals("hotspot-stop")) {
                manager.getClass().getMethod("stopTethering", int.class).invoke(manager, type);
                long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
                boolean active;
                do {
                    active = false;
                    if (type == 0) active = ((Integer) invoke(wifi, "getWifiApState")) != 11;
                    else {
                        String[] interfaces = (String[]) manager.getClass().getMethod("getTetheredIfaces").invoke(manager);
                        for (String name : interfaces) if (name.matches("(eth|usb)\\d+")) active = true;
                    }
                    if (active) Thread.sleep(100);
                } while (active && android.os.SystemClock.elapsedRealtime() < deadline);
                if (active) throw new IllegalStateException("Android has not finished stopping tethering");
            } else throw new IllegalArgumentException("Unknown modem action");
            System.out.println("OK");
            System.exit(0);
        } catch (Throwable failure) {
            Throwable cause = failure.getCause() != null ? failure.getCause() : failure;
            System.err.println(cause.getClass().getSimpleName() + ": " + cause.getMessage());
            System.exit(1);
        }
    }
}
