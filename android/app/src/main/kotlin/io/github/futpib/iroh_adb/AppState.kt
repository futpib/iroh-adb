package io.github.futpib.iroh_adb

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

object AppState {
    val worker = Executors.newSingleThreadScheduledExecutor()
    @Volatile var error = ""
    @Volatile var networkChanges = 0
    fun reportError(failure: Exception) {
        error = failure.message ?: "Operation failed"
        android.util.Log.e("IrohADB", error)
    }
    fun storage(context: Context) = context.createDeviceProtectedStorageContext()
    fun prefs(context: Context) = storage(context).getSharedPreferences("iroh_adb", Context.MODE_PRIVATE)
    fun config(context: Context): JSONObject {
        val prefs = prefs(context)
        return JSONObject().put("enabled", prefs.getBoolean("enabled", false))
            .put("boot", prefs.getBoolean("boot", true))
            .put("root", prefs.getBoolean("root", false))
            .put("port", prefs.getInt("port", 5555))
            .put("peers", JSONArray(prefs.getString("peers", "[]")))
    }

    fun save(context: Context, changes: JSONObject) {
        val value = config(context)
        for (key in changes.keys()) value.put(key, changes.get(key))
        val peers = value.getJSONArray("peers")
        for (index in 0 until peers.length()) {
            val peer = peers.getJSONObject(index)
            require(peer.getString("id").matches(Regex("[0-9a-fA-F]{64}"))) { "A device ID must have 64 hexadecimal characters" }
            require(peer.getString("name").isNotBlank()) { "Give this computer a name" }
        }
        val port = value.getInt("port")
        require(port in 1..65535) { "ADB port must be between 1 and 65535" }
        require(!value.getBoolean("enabled") || peers.length() > 0) { "Add a trusted computer first" }
        require(!value.getBoolean("root") || prefs(context).getBoolean("root", false) || RootAccess.status == "granted") { "Complete root access setup first" }
        AdbAuthorizations.revokeRemoved(context, peers)
        check(prefs(context).edit().putBoolean("enabled", value.getBoolean("enabled"))
            .putBoolean("boot", value.getBoolean("boot")).putBoolean("root", value.getBoolean("root"))
            .putInt("port", port).putString("peers", peers.toString()).commit()) { "Could not save configuration" }
        error = ""
        if (changes.has("boot") && changes.length() == 1) return
        if (value.getBoolean("enabled")) {
            context.startForegroundService(Intent(context, TunnelService::class.java).setAction("reload"))
        } else {
            context.stopService(Intent(context, TunnelService::class.java))
            NativeBridge.call("stop")
        }
    }

    fun snapshot(context: Context): JSONObject {
        NativeBridge.initialize(context)
        val result = config(context)
        val identity = NativeBridge.call(JSONObject().put("method", "identity").put("directory", storage(context).filesDir.absolutePath))
        result.put("deviceId", identity.getString("deviceId"))
        result.put("appName", context.applicationInfo.loadLabel(context.packageManager).toString())
        val native = NativeBridge.call("status")
        for (key in native.keys()) result.put(key, native.get(key))
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = cm.getNetworkCapabilities(cm.activeNetwork)
        val network = when {
            capabilities == null -> "Offline"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Connected"
        }
        result.put("network", network).put("networkChanges", networkChanges)
        val notifications = context.getSystemService(NotificationManager::class.java)
        result.put("notificationsEnabled", notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel("tunnel")?.importance != NotificationManager.IMPORTANCE_NONE)
        result.put("error", error)
        result.put("rootAccess", RootAccess.snapshot(context))
        result.put("adbAuthorizations", AdbAuthorizations.snapshot(context))
        result.put("ethernet", ModemRecovery.snapshot(context, "ethernet"))
        result.put("hotspot", ModemRecovery.snapshot(context, "hotspot"))
        result.put("modem", ModemRecovery.status(context))
        result.put("batteryExempt", context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName))
        return result
    }

    fun startTransport(context: Context) {
        val identity = NativeBridge.call(JSONObject().put("method", "identity").put("directory", storage(context).filesDir.absolutePath))
        android.util.Log.i("IrohADB", "Starting endpoint: ${identity.getString("deviceId")}")
        val config = config(context)
        val peerObjects = config.getJSONArray("peers")
        val peers = JSONArray()
        for (index in 0 until peerObjects.length()) peers.put(peerObjects.getJSONObject(index).getString("id"))
        NativeBridge.call(JSONObject().put("method", "start").put("directory", storage(context).filesDir.absolutePath)
            .put("peers", peers).put("port", config.getInt("port")))
        android.util.Log.i("IrohADB", "Endpoint started: ${NativeBridge.call("status").getString("deviceId")}")
        error = ""
    }
}
