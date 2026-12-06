package io.github.futpib.iroh_adb

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object ModemRecovery {
    val worker = Executors.newSingleThreadScheduledExecutor()
    class Output {
        @Volatile var state = "starting"
        @Volatile var error = ""
        @Volatile var tethered = emptyList<String>()
        @Volatile var recoveries = 0
        var nextAttempt = 0L
        var initialized = false
    }
    val ethernet = Output()
    val hotspot = Output()
    @Volatile var hotspotInfo = JSONObject()
    @Volatile var mobile = false
    @Volatile var mobileError = ""
    @Volatile var mobileRecoveries = 0
    fun enabled(context: Context, mode: String) = AppState.prefs(context).getBoolean(mode, false)
    fun enabled(context: Context) = enabled(context, "ethernet") || enabled(context, "hotspot")
    fun output(mode: String) = if (mode == "ethernet") ethernet else hotspot

    @Synchronized fun hotspotConfig(context: Context): JSONObject {
        val prefs = AppState.prefs(context)
        if (!prefs.contains("hotspotPassword")) {
            val random = SecureRandom()
            val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
            val password = (1..16).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
            check(prefs.edit().putString("hotspotSsid", "Iroh Modem").putString("hotspotPassword", password).putString("hotspotBand", "5").commit())
        }
        return JSONObject().put("ssid", prefs.getString("hotspotSsid", "Iroh Modem"))
            .put("password", prefs.getString("hotspotPassword", ""))
            .put("band", prefs.getString("hotspotBand", "5"))
    }

    fun snapshot(context: Context, mode: String): JSONObject {
        val value = output(mode)
        val result = JSONObject().put("supported", Build.VERSION.SDK_INT >= 36)
            .put("enabled", enabled(context, mode)).put("state", if (enabled(context, mode)) value.state else "off")
            .put("error", value.error).put("interfaces", JSONArray(value.tethered)).put("recoveries", value.recoveries)
        if (mode == "hotspot") {
            val config = hotspotConfig(context)
            for (key in config.keys()) result.put(key, config.get(key))
            val info = hotspotInfo
            for (key in info.keys()) result.put(key, info.get(key))
        }
        return result
    }

    fun status(context: Context): JSONObject {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return JSONObject().put("mobile", mobile).put("error", mobileError).put("recoveries", mobileRecoveries)
            .put("powered", (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            .put("battery", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
            .put("temperature", (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
    }

    fun setEnabled(context: Context, mode: String, value: Boolean) {
        require(Build.VERSION.SDK_INT >= 36) { "Automatic modem recovery requires Android 16 or later" }
        require(mode in setOf("ethernet", "hotspot"))
        val output = output(mode)
        if (!value) command(context, "$mode-stop")
        check(AppState.prefs(context).edit().putBoolean(mode, value).commit())
        output.error = ""
        output.initialized = false
        output.nextAttempt = 0
        if (mode == "hotspot" && !value) hotspotInfo = JSONObject()
        if (enabled(context)) context.startForegroundService(Intent(context, ModemService::class.java))
        else context.stopService(Intent(context, ModemService::class.java))
        output.state = if (value) "starting" else "off"
    }

    fun saveHotspot(context: Context, value: JSONObject) {
        val ssid = value.getString("ssid")
        val password = value.getString("password")
        val band = value.getString("band")
        require(ssid.isNotBlank() && ssid.toByteArray(Charsets.UTF_8).size <= 32) { "Hotspot name must be 1–32 UTF-8 bytes" }
        require(password.length in 8..63 && password.all { it.code in 32..126 }) { "Use 8–63 printable ASCII characters for the password" }
        require(band in setOf("5", "2.4", "auto")) { "Choose a supported hotspot band" }
        if (enabled(context, "hotspot")) command(context, "hotspot-stop")
        check(AppState.prefs(context).edit().putString("hotspotSsid", ssid).putString("hotspotPassword", password).putString("hotspotBand", band).commit())
        hotspot.initialized = false
        hotspot.nextAttempt = 0
        hotspot.error = ""
        hotspotInfo = JSONObject()
        if (enabled(context, "hotspot")) hotspot.state = "starting"
    }

    fun command(context: Context, action: String): String {
        require(action in setOf("ethernet-start", "ethernet-stop", "hotspot-start", "hotspot-stop", "hotspot-status", "prepare", "mobile"))
        val path = "'" + context.applicationInfo.sourceDir.replace("'", "'\\''") + "'"
        val helper = "CLASSPATH=$path /system/bin/app_process / io.github.futpib.iroh_adb.ModemRoot"
        val command = when (action) {
            "prepare" -> "svc wifi disable && svc data enable"
            "mobile" -> "svc data disable; sleep 2; svc data enable"
            else -> "$helper $action"
        }
        val output = File.createTempFile("modem-", ".txt", AppState.storage(context).cacheDir)
        try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).redirectOutput(output).start()
            try {
                process.outputStream.bufferedWriter().use {
                    if (action == "hotspot-start") { it.write(hotspotConfig(context).toString()); it.newLine() }
                }
                check(process.waitFor(25, TimeUnit.SECONDS)) { "Modem recovery timed out. Check root access." }
                val text = output.readText()
                check(process.exitValue() == 0) { text.takeLast(800).ifBlank { "Root access was denied" } }
                return text
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally { output.delete() }
    }
}
