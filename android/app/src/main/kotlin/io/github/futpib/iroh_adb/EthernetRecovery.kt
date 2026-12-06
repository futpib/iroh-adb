package io.github.futpib.iroh_adb

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object EthernetRecovery {
    val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile var state = "starting"
    @Volatile var error = ""
    @Volatile var tethered = emptyList<String>()
    @Volatile var recoveries = 0
    fun enabled(context: Context) = AppState.prefs(context).getBoolean("ethernet", false)

    fun snapshot(context: Context): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return JSONObject().put("supported", Build.VERSION.SDK_INT >= 36)
            .put("enabled", enabled(context)).put("state", if (enabled(context)) state else "off")
            .put("error", error).put("interfaces", JSONArray(tethered)).put("recoveries", recoveries)
            .put("powered", (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            .put("battery", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
            .put("temperature", (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
    }

    fun setEnabled(context: Context, value: Boolean) {
        require(Build.VERSION.SDK_INT >= 36) { "Automatic Ethernet tethering requires Android 16 or later" }
        check(AppState.prefs(context).edit().putBoolean("ethernet", value).commit())
        error = ""
        if (value) {
            state = "starting"
            context.startForegroundService(Intent(context, EthernetService::class.java))
        } else {
            context.stopService(Intent(context, EthernetService::class.java))
            worker.execute {
                if (!enabled(context)) runCatching { command(context, "stop") }.onFailure { error = it.message ?: "Could not stop Ethernet tethering" }
            }
        }
    }

    fun command(context: Context, action: String) {
        require(action in setOf("start", "stop", "mobile"))
        val path = "'" + context.applicationInfo.sourceDir.replace("'", "'\\''") + "'"
        val helper = "CLASSPATH=$path /system/bin/app_process / io.github.futpib.iroh_adb.EthernetRoot"
        val command = when (action) {
            "start" -> "svc wifi disable && svc data enable && $helper start"
            "stop" -> "$helper stop"
            else -> "svc data disable; sleep 2; svc data enable"
        }
        val output = File.createTempFile("ethernet-", ".txt", AppState.storage(context).cacheDir)
        try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).redirectOutput(output).start()
            try {
                check(process.waitFor(25, TimeUnit.SECONDS)) { "Ethernet recovery timed out. Check root access." }
                check(process.exitValue() == 0) { output.readText().takeLast(800).ifBlank { "Root access was denied" } }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally { output.delete() }
    }
}
