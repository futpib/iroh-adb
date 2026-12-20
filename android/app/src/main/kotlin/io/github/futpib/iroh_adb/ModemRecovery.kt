package io.github.futpib.iroh_adb

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.Executors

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
    @Volatile var upstream = ""
    @Volatile var mobileError = ""
    @Volatile var mobileRecoveries = 0
    @Volatile var groInterfaces = emptyList<String>()
    @Volatile var groError = ""
    @Volatile var dockStatus = ""
    @Volatile var dockError = ""
    @Volatile var chargingStatus = ""
    fun enabled(context: Context, mode: String) = AppState.prefs(context).getBoolean(mode, false)
    fun enabled(context: Context) = enabled(context, "ethernet") || enabled(context, "hotspot")
    fun output(mode: String) = if (mode == "ethernet") ethernet else hotspot

    @Synchronized fun options(context: Context): JSONObject {
        val prefs = AppState.prefs(context)
        if (!prefs.contains("modemAccess")) {
            val existing = enabled(context)
            check(prefs.edit().putString("modemAccess", if (existing) "root" else "manual")
                .putBoolean("modemDisconnectWifi", existing).putBoolean("modemEnableData", existing)
                .putBoolean("modemRetryData", existing).commit())
        }
        return JSONObject().put("access", prefs.getString("modemAccess", "manual"))
            .put("disconnectWifi", prefs.getBoolean("modemDisconnectWifi", false))
            .put("enableData", prefs.getBoolean("modemEnableData", false))
            .put("retryData", prefs.getBoolean("modemRetryData", false))
            .put("disableEthernetGro", prefs.getBoolean("modemDisableEthernetGro", false))
            .put("recoverUsbDock", prefs.getBoolean("modemRecoverUsbDock", false))
            .put("recoverCharging", prefs.getBoolean("modemRecoverCharging", false))
    }

    fun saveOptions(context: Context, value: JSONObject) {
        val access = value.getString("access")
        require(access in setOf("manual", "root", "shizuku"))
        val previous = options(context)
        val disableGro = access == "root" && value.optBoolean("disableEthernetGro", false)
        val recoverDock = access == "root" && value.optBoolean("recoverUsbDock", false)
        val recoverCharging = access == "root" && value.optBoolean("recoverCharging", false)
        if (recoverCharging && !previous.getBoolean("recoverCharging")) {
            check(RootAccess.status == "granted") { "Verify root access before enabling charging recovery" }
        }
        if (recoverDock && !previous.getBoolean("recoverUsbDock")) {
            check(RootAccess.status == "granted") { "Verify root access before enabling USB dock recovery" }
        }
        if (disableGro && !previous.getBoolean("disableEthernetGro")) {
            check(RootAccess.status == "granted") { "Verify root access before enabling the Ethernet GRO workaround" }
        }
        if (access != previous.getString("access") && enabled(context)) {
            require(access != "manual") { "Switch off automatic Ethernet and Hotspot recovery before choosing manual control" }
            if (access == "shizuku") check(ShizukuAccess.snapshot(context).getBoolean("granted")) { "Allow Shizuku access before switching an active modem" }
            if (access == "root") check(RootAccess.status == "granted") { "Verify root access before switching an active modem" }
        }
        check(AppState.prefs(context).edit().putString("modemAccess", access)
            .putBoolean("modemDisconnectWifi", value.getBoolean("disconnectWifi"))
            .putBoolean("modemEnableData", value.getBoolean("enableData"))
            .putBoolean("modemRetryData", value.getBoolean("retryData"))
            .putBoolean("modemDisableEthernetGro", disableGro)
            .putBoolean("modemRecoverCharging", recoverCharging)
            .putBoolean("modemRecoverUsbDock", recoverDock).apply {
                if (!recoverDock) remove("usbDockAttemptBoot")
            }.commit())
        if (!disableGro) { groInterfaces = emptyList(); groError = "" }
        if (!recoverDock) { dockStatus = ""; dockError = "" }
        if (!recoverCharging) chargingStatus = ""
    }

    @Synchronized fun hotspotConfig(context: Context): JSONObject {
        val prefs = AppState.prefs(context)
        if (!prefs.contains("hotspotPassword")) {
            val random = SecureRandom()
            val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
            val password = (1..16).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
            check(prefs.edit().putString("hotspotSsid", "Iroh Modem").putString("hotspotPassword", password).putString("hotspotBand", "auto").commit())
        }
        return JSONObject().put("ssid", prefs.getString("hotspotSsid", "Iroh Modem"))
            .put("password", prefs.getString("hotspotPassword", ""))
            .put("band", prefs.getString("hotspotBand", "auto"))
            .put("channel", prefs.getInt("hotspotChannel", 0))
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
        return options(context).put("mobile", mobile).put("upstream", upstream).put("error", mobileError).put("recoveries", mobileRecoveries)
            .put("groInterfaces", JSONArray(groInterfaces)).put("groError", groError)
            .put("dockStatus", dockStatus).put("dockError", dockError)
            .put("chargingStatus", if (enabled(context)) chargingStatus else "")
            .put("chargingEvent", AppState.prefs(context).getString("chargingEvent", ""))
            .put("shizuku", ShizukuAccess.snapshot(context))
            .put("powered", (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            .put("battery", battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1)
            .put("temperature", (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0)
    }

    fun setEnabled(context: Context, mode: String, value: Boolean) {
        require(Build.VERSION.SDK_INT >= 36) { "Automatic modem recovery requires Android 16 or later" }
        require(mode in setOf("ethernet", "hotspot"))
        val output = output(mode)
        check(AppState.prefs(context).edit().putBoolean(mode, value).commit())
        output.error = ""
        output.initialized = false
        output.nextAttempt = 0
        if (mode == "hotspot" && !value) hotspotInfo = JSONObject()
        if (enabled(context)) context.startForegroundService(Intent(context, ModemService::class.java))
        else context.stopService(Intent(context, ModemService::class.java))
        output.state = if (value) "starting" else "off"
        if (!value) {
            try { command(context, "$mode-stop") }
            catch (failure: Exception) { output.error = "Automatic recovery is off. Android may still be sharing; use Android tethering settings to stop it. ${failure.message}" }
        }
    }

    fun saveHotspot(context: Context, value: JSONObject) {
        val ssid = value.getString("ssid")
        val password = value.getString("password")
        val band = value.getString("band")
        val channel = value.optInt("channel", 0)
        require(ssid.isNotBlank() && ssid.toByteArray(Charsets.UTF_8).size <= 32) { "Hotspot name must be 1–32 UTF-8 bytes" }
        require(password.length in 8..63 && password.all { it.code in 32..126 }) { "Use 8–63 printable ASCII characters for the password" }
        require(band in setOf("5", "2.4", "auto")) { "Choose a supported hotspot band" }
        if (channel != 0) {
            require(Build.VERSION.SDK_INT >= 36) { "Fixed hotspot channels require Android 16 or later and root or Shizuku access" }
            ModemRoot.validateChannel(band, channel)
        }
        if (Build.VERSION.SDK_INT >= 36) command(context, "hotspot-validate", value)
        if (enabled(context, "hotspot")) command(context, "hotspot-stop")
        check(AppState.prefs(context).edit().putString("hotspotSsid", ssid).putString("hotspotPassword", password).putString("hotspotBand", band).putInt("hotspotChannel", channel).commit())
        hotspot.initialized = false
        hotspot.nextAttempt = 0
        hotspot.error = ""
        hotspotInfo = JSONObject()
        if (enabled(context, "hotspot")) hotspot.state = "starting"
    }

    fun refreshHotspot(context: Context) {
        val text = command(context, "hotspot-status")
        hotspotInfo = JSONObject(text.lineSequence().last { it.startsWith("{") })
    }

    fun command(context: Context, action: String, config: JSONObject? = null): String {
        val value = if (action in setOf("hotspot-start", "hotspot-validate")) (config ?: hotspotConfig(context)).toString() else ""
        return when (options(context).getString("access")) {
            "root" -> ModemCommands.run(context.applicationInfo.sourceDir, action, value, true)
            "shizuku" -> ShizukuAccess.command(context, action, value)
            else -> error("Use Android tethering settings, or choose Shizuku or root in Modem access for automatic control")
        }
    }
}
