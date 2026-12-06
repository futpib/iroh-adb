package io.github.futpib.iroh_adb

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import java.net.NetworkInterface
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@android.annotation.TargetApi(36)
class EthernetService : Service() {
    private var monitor: ScheduledFuture<*>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var nextTetherAttempt = 0L
    private var nextMobileAttempt = 0L
    private var mobileMissingSince = 0L
    private var initialized = false
    @Volatile private var observed = false
    private val callback = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            EthernetRecovery.tethered = interfaces.filter { it.type == 5 }.map { it.`interface` }
            observed = true
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("ethernet", "Ethernet modem", NotificationManager.IMPORTANCE_LOW))
        startForeground(2, notification("Starting Ethernet modem"))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iroh-adb:ethernet").apply { setReferenceCounted(false); acquire() }
        getSystemService(TetheringManager::class.java).registerTetheringEventCallback(mainExecutor, callback)
        monitor = EthernetRecovery.worker.scheduleWithFixedDelay({ checkHealth() }, 2, 15, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            EthernetRecovery.setEnabled(this, false)
            return START_NOT_STICKY
        }
        if (!EthernetRecovery.enabled(this)) { stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }

    private fun checkHealth() {
        if (!EthernetRecovery.enabled(this) || !observed) return
        try {
            val now = SystemClock.elapsedRealtime()
            val cm = getSystemService(ConnectivityManager::class.java)
            val mobile = cm.allNetworks.any {
                val capabilities = cm.getNetworkCapabilities(it)
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            val wifi = getSystemService(android.net.wifi.WifiManager::class.java).isWifiEnabled
            val attached = NetworkInterface.getNetworkInterfaces().toList().any { it.name.matches(Regex("(eth|usb)\\d+")) }
            if (attached && (!initialized || wifi || EthernetRecovery.tethered.isEmpty()) && now >= nextTetherAttempt) {
                nextTetherAttempt = now + 60_000
                EthernetRecovery.state = "recovering"
                EthernetRecovery.command(this, "start")
                initialized = true
                EthernetRecovery.recoveries++
                android.util.Log.i("IrohADB", "Requested Ethernet tethering recovery")
            }
            if (!attached || mobile) mobileMissingSince = 0
            else if (mobileMissingSince == 0L) mobileMissingSince = now
            if (attached && mobileMissingSince != 0L && now - mobileMissingSince >= 120_000 && now >= nextMobileAttempt) {
                if (!EthernetRecovery.enabled(this)) return
                nextMobileAttempt = now + 300_000
                EthernetRecovery.state = "recovering"
                EthernetRecovery.command(this, "mobile")
                EthernetRecovery.recoveries++
                android.util.Log.i("IrohADB", "Retried mobile data after two minutes without validated internet")
            }
            EthernetRecovery.state = when {
                !attached -> "waiting_dock"
                EthernetRecovery.error.isNotEmpty() && (!mobile || EthernetRecovery.tethered.isEmpty()) -> "error"
                EthernetRecovery.tethered.isEmpty() -> "starting"
                !mobile -> "waiting_mobile"
                else -> "sharing"
            }
            if (EthernetRecovery.state == "sharing") EthernetRecovery.error = ""
        } catch (failure: Exception) {
            EthernetRecovery.state = "error"
            EthernetRecovery.error = failure.message ?: "Ethernet recovery failed"
            android.util.Log.w("IrohADB", "Ethernet recovery failed", failure)
        }
        if (!EthernetRecovery.enabled(this)) return
        val text = when (EthernetRecovery.state) {
            "sharing" -> "Sharing mobile internet over Ethernet"
            "waiting_dock" -> "Waiting for a USB-C Ethernet adapter"
            "waiting_mobile" -> "Waiting for mobile internet; recovery is active"
            "error" -> "Ethernet recovery needs attention"
            else -> "Restoring Ethernet tethering"
        }
        getSystemService(NotificationManager::class.java).notify(2, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, EthernetService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "ethernet").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Ethernet modem").setContentText(text).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop sharing", stop).build()).build()
    }

    override fun onDestroy() {
        monitor?.cancel(false)
        getSystemService(TetheringManager::class.java).unregisterTetheringEventCallback(callback)
        wakeLock?.release()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
