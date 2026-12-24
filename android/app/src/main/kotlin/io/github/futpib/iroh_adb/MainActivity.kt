package io.github.futpib.iroh_adb

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import org.json.JSONObject

class MainActivity : FlutterActivity() {
    private val computerQr = ComputerQr(this)

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (!computerQr.onResult(requestCode, resultCode, data)) super.onActivityResult(requestCode, resultCode, data)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        NativeBridge.initialize(this)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "io.github.futpib.iroh_adb/control").setMethodCallHandler { call, result ->
            if (call.method == "scanComputerQr") {
                computerQr.start(call.arguments == true, result)
            } else if (call.method == "adbAuthorization") {
                AppState.worker.execute {
                    try {
                        val value = JSONObject(call.arguments as String)
                        AdbAuthorizations.change(this, value.getString("action"), value.getString("peerId"), value.optString("key"))
                        val snapshot = AppState.snapshot(this).toString()
                        runOnUiThread { result.success(snapshot) }
                    } catch (error: Exception) { runOnUiThread { result.error("adb_authorization", error.message, null) } }
                }
            } else if (call.method in setOf("setModem", "saveHotspot", "refreshHotspot", "saveModemOptions")) {
                if (Build.VERSION.SDK_INT >= 33 && call.method == "setModem") requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                RootAccess.worker.execute {
                    try {
                        val value = JSONObject(call.arguments as? String ?: "{}")
                        if (call.method == "refreshHotspot" || (call.method == "setModem" && value.getBoolean("enabled"))) {
                            when (ModemRecovery.options(this).getString("access")) {
                                "root" -> {
                                    RootAccess.check(this, false)
                                    check(RootAccess.status == "granted") { "Allow root access in Modem access, or choose Shizuku or manual Android settings" }
                                }
                                "shizuku" -> check(ShizukuAccess.snapshot(this).getBoolean("granted")) { "Start Shizuku and allow Iroh ADB in Modem access" }
                                else -> error("Choose Shizuku or root in Modem access for automatic control, or use Android tethering settings")
                            }
                        }
                        ModemRecovery.worker.execute {
                            try {
                                if (call.method == "setModem") ModemRecovery.setEnabled(this, value.getString("mode"), value.getBoolean("enabled"))
                                else if (call.method == "saveHotspot") ModemRecovery.saveHotspot(this, value)
                                else if (call.method == "saveModemOptions") ModemRecovery.saveOptions(this, value)
                                else ModemRecovery.refreshHotspot(this)
                                val snapshot = AppState.snapshot(this).toString()
                                runOnUiThread { result.success(snapshot) }
                            } catch (error: Exception) { runOnUiThread { result.error("modem", error.message, null) } }
                        }
                    } catch (error: Exception) { runOnUiThread { result.error("modem", error.message, null) } }
                }
            } else if (call.method in setOf("tetheringSettings", "openShizuku", "requestShizuku")) {
                try {
                    when (call.method) {
                        "openShizuku" -> ShizukuAccess.open(this)
                        "requestShizuku" -> ShizukuAccess.request(this)
                        else -> {
                            val tethering = Intent("android.settings.TETHER_SETTINGS")
                            startActivity(if (tethering.resolveActivity(packageManager) != null) tethering else Intent(Settings.ACTION_WIRELESS_SETTINGS))
                        }
                    }
                    result.success(null)
                } catch (error: Exception) { result.error("settings", error.message, null) }
            } else if (call.method == "openRootManager") {
                try {
                    RootAccess.openManager(this)
                    result.success(null)
                } catch (error: Exception) { result.error("root_manager", error.message, null) }
            } else if (call.method == "checkRoot" || call.method == "disableRoot") {
                RootAccess.worker.execute {
                    try {
                        if (call.method == "disableRoot") RootAccess.disable(this)
                        else RootAccess.check(this, call.arguments == true)
                        AppState.worker.execute {
                            try {
                                val value = AppState.snapshot(this).toString()
                                runOnUiThread { result.success(value) }
                            } catch (error: Exception) { runOnUiThread { result.error("root_access", error.message, null) } }
                        }
                    } catch (error: Exception) { runOnUiThread { result.error("root_access", error.message, null) } }
                }
            } else if (call.method == "batterySettings") {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                result.success(null)
            } else if (call.method == "notificationSettings") {
                val notifications = getSystemService(android.app.NotificationManager::class.java)
                val settings = if (notifications.areNotificationsEnabled()) {
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_CHANNEL_ID, "tunnel")
                } else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                settings.putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                try {
                    startActivity(settings)
                    result.success(null)
                } catch (error: android.content.ActivityNotFoundException) {
                    result.error("settings", "Allow notifications for Iroh ADB in Android settings.", null)
                }
            } else if (call.method == "developerSettings") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                result.success(null)
            } else {
                if (call.method == "save" && Build.VERSION.SDK_INT >= 33 && JSONObject(call.arguments as String).optBoolean("enabled")) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                AppState.worker.execute {
                    try {
                        when (call.method) {
                            "snapshot" -> Unit
                            "save" -> AppState.save(this, JSONObject(call.arguments as String))
                            else -> error("Unknown method")
                        }
                        val value = AppState.snapshot(this).toString()
                        runOnUiThread { result.success(value) }
                    } catch (error: Exception) { runOnUiThread { result.error("iroh_adb", error.message, null) } }
                }
            }
        }
    }
}
