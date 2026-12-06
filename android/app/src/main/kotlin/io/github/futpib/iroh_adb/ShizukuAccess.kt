package io.github.futpib.iroh_adb

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object ShizukuAccess {
    private const val PACKAGE = "moe.shizuku.privileged.api"
    @Volatile private var service: IModemHelper? = null

    fun snapshot(context: Context): JSONObject {
        val installed = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess
        val running = Shizuku.pingBinder()
        val supported = running && runCatching { Shizuku.getVersion() >= 13 }.getOrDefault(false)
        val granted = supported && runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        return JSONObject().put("installed", installed).put("running", running).put("supported", supported)
            .put("granted", granted).put("uid", if (granted) runCatching { Shizuku.getUid() }.getOrDefault(-1) else -1)
    }

    fun request(context: Context) {
        val state = snapshot(context)
        check(state.getBoolean("supported")) { "Start Shizuku 13 or later, then return here to allow access" }
        if (!state.getBoolean("granted")) Shizuku.requestPermission(100)
    }

    fun open(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Synchronized fun command(context: Context, action: String, config: String): String {
        check(snapshot(context).getBoolean("granted")) { "Start Shizuku and allow Iroh ADB in Modem access. Shizuku needs starting again after a non-root reboot." }
        var remote = service?.takeIf { it.asBinder().pingBinder() }
        if (remote == null) {
            val ready = CountDownLatch(1)
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                    service = IModemHelper.Stub.asInterface(binder)
                    ready.countDown()
                }
                override fun onServiceDisconnected(name: ComponentName) { service = null; ready.countDown() }
            }
            val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuModemService::class.java))
                .tag("modem").daemon(false).processNameSuffix("modem_helper")
                .version(context.applicationInfo.sourceDir.hashCode())
            Shizuku.bindUserService(args, connection)
            if (!ready.await(10, TimeUnit.SECONDS)) {
                Shizuku.unbindUserService(args, connection, true)
                error("Shizuku modem helper did not start. Open Shizuku and try again.")
            }
            remote = service ?: error("Shizuku disconnected")
        }
        val result = JSONObject(remote.execute(action, config))
        check(!result.has("error")) { result.getString("error") }
        return result.getString("output")
    }
}
