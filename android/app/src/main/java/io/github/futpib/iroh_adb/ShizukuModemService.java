package io.github.futpib.iroh_adb;

import android.content.Context;
import android.os.Binder;
import org.json.JSONObject;

public final class ShizukuModemService extends IModemHelper.Stub {
    private final String apk;
    private final int appUid;

    public ShizukuModemService(Context context) {
        apk = context.getApplicationInfo().sourceDir;
        appUid = context.getApplicationInfo().uid;
    }

    @Override public synchronized String execute(String action, String configuration) {
        if (Binder.getCallingUid() != appUid) throw new SecurityException("Only Iroh ADB can use this helper");
        JSONObject result = new JSONObject();
        try {
            result.put("output", ModemCommands.run(apk, action, configuration, false));
        } catch (Exception failure) {
            try { result.put("error", failure.getMessage()); } catch (Exception ignored) { }
        }
        return result.toString();
    }

    @Override public void destroy() {
        int uid = Binder.getCallingUid();
        if (uid != appUid && uid != 0 && uid != android.os.Process.myUid()) throw new SecurityException("Only Iroh ADB or Shizuku can stop this helper");
        System.exit(0);
    }
}
