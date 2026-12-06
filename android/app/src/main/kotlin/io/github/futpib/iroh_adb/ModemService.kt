package io.github.futpib.iroh_adb

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import org.json.JSONObject
import java.net.NetworkInterface
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@android.annotation.TargetApi(36)
class ModemService : Service() {
    private var monitor: ScheduledFuture<*>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var nextMobileAttempt = 0L
    private var mobileMissingSince = 0L
    private var nextPrepareAttempt = 0L
    private var prepared = false
    @Volatile private var observed = false
    private val callback = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            ModemRecovery.ethernet.tethered = interfaces.filter { it.type == 5 }.map { it.`interface` }
            ModemRecovery.hotspot.tethered = interfaces.filter { it.type == 0 }.map { it.`interface` }
            observed = true
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("modem", "Modem", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, notification("Starting modem recovery"))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iroh-adb:modem").apply { setReferenceCounted(false); acquire() }
        getSystemService(TetheringManager::class.java).registerTetheringEventCallback(mainExecutor, callback)
        monitor = ModemRecovery.worker.scheduleWithFixedDelay({ checkHealth() }, 2, 15, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!ModemRecovery.enabled(this)) { stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }

    private fun recover(mode: String, attached: Boolean, now: Long, mobile: Boolean) {
        if (!ModemRecovery.enabled(this, mode)) return
        val output = ModemRecovery.output(mode)
        if (attached && (!output.initialized || output.tethered.isEmpty()) && now >= output.nextAttempt) {
            output.nextAttempt = now + 60_000
            output.state = "recovering"
            try {
                ModemRecovery.command(this, "$mode-start")
                output.initialized = true
                output.recoveries++
                output.error = ""
                android.util.Log.i("IrohADB", "Requested $mode tethering recovery")
            } catch (failure: Exception) {
                output.error = failure.message ?: "Could not restore $mode"
                android.util.Log.w("IrohADB", "$mode recovery failed", failure)
            }
        }
        if (mode == "hotspot") {
            try {
                val text = ModemRecovery.command(this, "hotspot-status")
                ModemRecovery.hotspotInfo = JSONObject(text.lineSequence().last { it.startsWith("{") })
            } catch (failure: Exception) {
                ModemRecovery.hotspotInfo = JSONObject().put("statusError", "Hotspot details are unavailable")
                android.util.Log.w("IrohADB", "Hotspot status unavailable", failure)
            }
        }
        output.state = when {
            !attached -> "waiting_dock"
            output.error.isNotEmpty() -> "error"
            output.tethered.isEmpty() -> "starting"
            !mobile -> "waiting_mobile"
            else -> "sharing"
        }
    }

    private fun checkHealth() {
        if (!ModemRecovery.enabled(this) || !observed) return
        try {
            val now = SystemClock.elapsedRealtime()
            val cm = getSystemService(ConnectivityManager::class.java)
            val mobile = cm.allNetworks.any {
                val capabilities = cm.getNetworkCapabilities(it)
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            ModemRecovery.mobile = mobile
            val wifi = getSystemService(android.net.wifi.WifiManager::class.java).isWifiEnabled
            if ((!prepared || wifi) && now >= nextPrepareAttempt) {
                nextPrepareAttempt = now + 60_000
                ModemRecovery.command(this, "prepare")
                prepared = true
            }
            val attached = NetworkInterface.getNetworkInterfaces().toList().any { it.name.matches(Regex("(eth|usb)\\d+")) }
            recover("ethernet", attached, now, mobile)
            recover("hotspot", true, now, mobile)
            val needed = ModemRecovery.enabled(this, "hotspot") || (ModemRecovery.enabled(this, "ethernet") && attached)
            if (!needed || mobile) mobileMissingSince = 0
            else if (mobileMissingSince == 0L) mobileMissingSince = now
            if (needed && mobileMissingSince != 0L && now - mobileMissingSince >= 120_000 && now >= nextMobileAttempt) {
                nextMobileAttempt = now + 300_000
                ModemRecovery.command(this, "mobile")
                ModemRecovery.mobileRecoveries++
                android.util.Log.i("IrohADB", "Retried mobile data after two minutes without validated internet")
            }
            ModemRecovery.mobileError = ""
        } catch (failure: Exception) {
            ModemRecovery.mobileError = failure.message ?: "Modem recovery failed"
            android.util.Log.w("IrohADB", "Modem recovery failed", failure)
        }
        if (!ModemRecovery.enabled(this)) return
        val enabled = listOf("ethernet", "hotspot").filter { ModemRecovery.enabled(this, it) }
        val text = enabled.joinToString(" · ") { mode ->
            val label = if (mode == "ethernet") "Ethernet" else "Hotspot"
            val state = when (ModemRecovery.output(mode).state) {
                "sharing" -> "sharing"
                "waiting_dock" -> "waiting for dock"
                "waiting_mobile" -> "waiting for mobile data"
                "error" -> "needs attention"
                else -> "recovering"
            }
            "$label: $state"
        }
        getSystemService(NotificationManager::class.java).notify(2, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "modem").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Modem").setContentText(text).setContentIntent(open).setOngoing(true).build()
    }

    override fun onDestroy() {
        monitor?.cancel(false)
        getSystemService(TetheringManager::class.java).unregisterTetheringEventCallback(callback)
        wakeLock?.release()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
