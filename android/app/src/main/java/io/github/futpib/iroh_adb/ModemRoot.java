package io.github.futpib.iroh_adb;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.AttributionSource;
import android.net.TetheringManager;
import android.net.TetheringInterface;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiManager;
import android.os.Looper;
import android.os.IBinder;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

public final class ModemRoot {
    private static Object invoke(Object target, String method) throws Exception {
        return target.getClass().getMethod(method).invoke(target);
    }

    private static JSONObject hotspotStatus(WifiManager wifi) throws Exception {
        JSONObject result = new JSONObject();
        CountDownLatch initial = new CountDownLatch(4);
        boolean[] received = new boolean[4];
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
                            int bandwidth = (Integer) invoke(info, "getBandwidth");
                            result.put("channelWidth", switch (bandwidth) {
                                case 1, 2 -> 20;
                                case 3 -> 40;
                                case 4 -> 80;
                                case 5, 6 -> 160;
                                case 11 -> 320;
                                default -> 0;
                            });
                        }
                        if (!received[2]) { received[2] = true; initial.countDown(); }
                        break;
                    case "onCapabilityChanged":
                        Object capability = args[0];
                        JSONObject channels = new JSONObject();
                        for (String band : new String[]{"2.4", "5"}) {
                            int type = band.equals("2.4") ? SoftApConfiguration.BAND_2GHZ : SoftApConfiguration.BAND_5GHZ;
                            int[] supported = (int[]) capability.getClass().getMethod("getSupportedChannelList", int.class).invoke(capability, type);
                            channels.put(band, new JSONArray(supported));
                        }
                        result.put("channels", channels);
                        long acs = capability.getClass().getField("SOFTAP_FEATURE_ACS_OFFLOAD").getLong(null);
                        result.put("acsSupported", capability.getClass().getMethod("areFeaturesSupported", long.class).invoke(capability, acs));
                        if (!received[3]) { received[3] = true; initial.countDown(); }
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

    public static void validateChannel(String band, int channel) {
        boolean valid = channel == 0 ||
            (band.equals("2.4") && channel >= 1 && channel <= 14) ||
            (band.equals("5") && ((channel >= 32 && channel <= 144 && channel % 4 == 0) ||
                (channel >= 149 && channel <= 177 && (channel - 149) % 4 == 0)));
        if (!valid) throw new IllegalArgumentException("Choose Automatic or a channel in the selected Wi-Fi band");
    }

    private static SoftApConfiguration hotspotConfiguration(WifiManager wifi, JSONObject value) throws Exception {
        String ssid = value.getString("ssid");
        String password = value.getString("password");
        String band = value.getString("band");
        int channel = value.optInt("channel", 0);
        if (ssid.isBlank() || ssid.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 32)
            throw new IllegalArgumentException("Hotspot name must be 1–32 UTF-8 bytes");
        if (!password.matches("[\\x20-\\x7e]{8,63}"))
            throw new IllegalArgumentException("Use 8–63 printable ASCII characters for the hotspot password");
        int selectedBand;
        if (band.equals("2.4")) selectedBand = SoftApConfiguration.BAND_2GHZ;
        else if (band.equals("5")) selectedBand = SoftApConfiguration.BAND_5GHZ;
        else if (band.equals("auto")) selectedBand = SoftApConfiguration.BAND_2GHZ | SoftApConfiguration.BAND_5GHZ;
        else throw new IllegalArgumentException("Unknown hotspot band");
        validateChannel(band, channel);
        boolean acsSupported = false;
        if (channel != 0) {
            JSONObject status = hotspotStatus(wifi);
            acsSupported = status.optBoolean("acsSupported", false);
            JSONObject channels = status.optJSONObject("channels");
            JSONArray supported = channels == null ? null : channels.optJSONArray(band);
            if (supported != null && supported.length() > 0) {
                boolean found = false;
                for (int i = 0; i < supported.length(); i++) found |= supported.getInt(i) == channel;
                if (!found) throw new IllegalArgumentException("Channel " + channel + " is unavailable on this phone. Choose Automatic or another channel.");
            }
        }
        SoftApConfiguration.Builder builder = new SoftApConfiguration.Builder();
        builder.getClass().getMethod("setSsid", String.class).invoke(builder, ssid);
        builder.getClass().getMethod("setPassphrase", String.class, int.class).invoke(builder, password, SoftApConfiguration.SECURITY_TYPE_WPA2_PSK);
        if (channel == 0 || acsSupported) {
            builder.getClass().getMethod("setBand", int.class).invoke(builder, selectedBand);
            if (channel != 0) builder.getClass().getMethod("setAllowedAcsChannels", int.class, int[].class).invoke(builder, selectedBand, new int[]{channel});
        } else builder.getClass().getMethod("setChannel", int.class, int.class).invoke(builder, channel, selectedBand);
        builder.getClass().getMethod("setAutoShutdownEnabled", boolean.class).invoke(builder, false);
        return builder.build();
    }

    public static void main(String[] args) {
        try {
            int uid = android.os.Process.myUid();
            if (uid != 0 && uid != 2000) throw new IllegalStateException("Root or Shizuku shell access is required");
            if (args.length != 1) throw new IllegalArgumentException("Expected a modem action");
            Looper.prepareMainLooper();
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Object activity = thread.getMethod("systemMain").invoke(null);
            Context context = (Context) thread.getMethod("getSystemContext").invoke(activity);
            if (uid == 2000) {
                Context base = context.createPackageContext("com.android.shell", 0);
                context = new ContextWrapper(base) {
                    public String getOpPackageName() { return "com.android.shell"; }
                    public String getPackageName() { return "com.android.shell"; }
                    public Context getApplicationContext() { return this; }
                    public AttributionSource getAttributionSource() {
                        return new AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
                    }
                };
            }
            TetheringManager manager;
            if (uid == 2000) {
                IBinder connector = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "tethering");
                if (connector == null) throw new IllegalStateException("Android tethering service is unavailable");
                manager = TetheringManager.class.getConstructor(Context.class, Supplier.class).newInstance(context, (Supplier<IBinder>) () -> connector);
            } else manager = context.getSystemService(TetheringManager.class);
            WifiManager wifi;
            if (uid == 2000) {
                IBinder binder = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "wifi");
                Object service = Class.forName("android.net.wifi.IWifiManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
                wifi = WifiManager.class.getConstructor(Context.class, Class.forName("android.net.wifi.IWifiManager")).newInstance(context, service);
            } else wifi = context.getSystemService(WifiManager.class);
            String action = args[0];
            if (action.equals("hotspot-status")) {
                System.out.println(hotspotStatus(wifi));
                System.exit(0);
            }
            int type = action.startsWith("ethernet-") ? 5 : 0;
            if (action.equals("hotspot-start") || action.equals("hotspot-validate")) {
                String input = new BufferedReader(new InputStreamReader(System.in)).readLine();
                SoftApConfiguration config = hotspotConfiguration(wifi, new JSONObject(input));
                if (action.equals("hotspot-validate")) {
                    System.out.println("OK");
                    System.exit(0);
                }
                boolean saved = (Boolean) wifi.getClass().getMethod("setSoftApConfiguration", SoftApConfiguration.class).invoke(wifi, config);
                if (!saved) throw new IllegalStateException("Android rejected the hotspot configuration. Try Automatic channel or another Wi-Fi band.");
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
                    throw new IllegalStateException("Android could not start tethering (error " + result[0] + "). For hotspot, try Automatic channel or another Wi-Fi band.");
            } else if (action.equals("ethernet-stop") || action.equals("hotspot-stop")) {
                CountDownLatch stopped = new CountDownLatch(1);
                TetheringManager.TetheringEventCallback callback = new TetheringManager.TetheringEventCallback() {
                    public void onTetheredInterfacesChanged(Set<TetheringInterface> interfaces) {
                        if (interfaces.stream().noneMatch(value -> value.getType() == type)) stopped.countDown();
                    }
                };
                manager.registerTetheringEventCallback(Runnable::run, callback);
                try {
                    manager.getClass().getMethod("stopTethering", int.class).invoke(manager, type);
                    if (!stopped.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Android has not finished stopping tethering");
                    if (type == 0) {
                        long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
                        while (((Integer) invoke(wifi, "getWifiApState")) != 11 && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
                        if (((Integer) invoke(wifi, "getWifiApState")) != 11) throw new IllegalStateException("Android has not finished stopping hotspot");
                    }
                } finally { manager.unregisterTetheringEventCallback(callback); }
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
