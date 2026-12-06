package io.github.futpib.iroh_adb;

import android.content.Context;
import android.net.TetheringManager;
import android.os.Looper;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class EthernetRoot {
    public static void main(String[] args) {
        try {
            if (android.os.Process.myUid() != 0) throw new IllegalStateException("Root access is required");
            Looper.prepareMainLooper();
            Class<?> thread = Class.forName("android.app.ActivityThread");
            Object activity = thread.getMethod("systemMain").invoke(null);
            Context context = (Context) thread.getMethod("getSystemContext").invoke(activity);
            TetheringManager manager = context.getSystemService(TetheringManager.class);
            if (args.length != 1) throw new IllegalArgumentException("Expected start or stop");
            if (args[0].equals("start")) {
                CountDownLatch done = new CountDownLatch(1);
                int[] result = {-1};
                manager.startTethering(new TetheringManager.TetheringRequest.Builder(5).build(), Runnable::run,
                    new TetheringManager.StartTetheringCallback() {
                        public void onTetheringStarted() { result[0] = 0; done.countDown(); }
                        public void onTetheringFailed(int error) { result[0] = error; done.countDown(); }
                    });
                if (!done.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("Ethernet tethering request timed out");
                if (result[0] != 0 && result[0] != TetheringManager.TETHER_ERROR_DUPLICATE_REQUEST) {
                    throw new IllegalStateException("Android could not start Ethernet tethering (error " + result[0] + ")");
                }
            } else if (args[0].equals("stop")) {
                manager.getClass().getMethod("stopTethering", int.class).invoke(manager, 5);
                long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
                while (android.os.SystemClock.elapsedRealtime() < deadline) {
                    String[] interfaces = (String[]) manager.getClass().getMethod("getTetheredIfaces").invoke(manager);
                    boolean active = false;
                    for (String name : interfaces) if (name.matches("(eth|usb)\\d+")) active = true;
                    if (!active) break;
                    Thread.sleep(100);
                }
            } else throw new IllegalArgumentException("Expected start or stop");
            System.out.println("OK");
            System.exit(0);
        } catch (Throwable failure) {
            System.err.println(failure.getCause() != null ? failure.getCause() : failure);
            System.exit(1);
        }
    }
}
