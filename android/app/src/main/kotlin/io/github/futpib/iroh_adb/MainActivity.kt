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
    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        NativeBridge.initialize(this)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "io.github.futpib.iroh_adb/control").setMethodCallHandler { call, result ->
            if (call.method == "setModem" || call.method == "saveHotspot") {
                if (Build.VERSION.SDK_INT >= 33 && call.method == "setModem") requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                RootAccess.worker.execute {
                    try {
                        val value = JSONObject(call.arguments as String)
                        if (call.method == "setModem" && value.getBoolean("enabled")) {
                            RootAccess.check(this, false)
                            check(RootAccess.status == "granted") { "Allow Iroh ADB root access before enabling automatic modem recovery" }
                        }
                        ModemRecovery.worker.execute {
                            try {
                                if (call.method == "setModem") ModemRecovery.setEnabled(this, value.getString("mode"), value.getBoolean("enabled"))
                                else ModemRecovery.saveHotspot(this, value)
                                val snapshot = AppState.snapshot(this).toString()
                                runOnUiThread { result.success(snapshot) }
                            } catch (error: Exception) { runOnUiThread { result.error("modem", error.message, null) } }
                        }
                    } catch (error: Exception) { runOnUiThread { result.error("modem", error.message, null) } }
                }
            } else if (call.method == "tetheringSettings") {
                startActivity(Intent("android.settings.TETHER_SETTINGS"))
                result.success(null)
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
            } else if (call.method == "developerSettings") {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                result.success(null)
            } else {
                if (call.method == "save" && Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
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
