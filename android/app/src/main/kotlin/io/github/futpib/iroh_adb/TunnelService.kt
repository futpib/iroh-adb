package io.github.futpib.iroh_adb

import android.app.*
import android.content.Intent
import android.net.*
import android.os.*
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class TunnelService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var monitor: ScheduledFuture<*>? = null
    private var rootRetryAt = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val changed = Runnable {
        AppState.worker.execute {
            try {
                AppState.networkChanges++
                NativeBridge.call("networkChange")
                android.util.Log.i("IrohADB", "Network changed: ${AppState.snapshot(this@TunnelService).getString("network")}")
            } catch (error: Exception) { AppState.reportError(error) }
        }
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        private fun update() { handler.removeCallbacks(changed); handler.postDelayed(changed, 500) }
        override fun onAvailable(network: Network) = update()
        override fun onLost(network: Network) = update()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = update()
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = update()
    }

    override fun onCreate() {
        super.onCreate()
        NativeBridge.initialize(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("tunnel", "Remote access", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Starting remote access"))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iroh-adb:tunnel").apply { setReferenceCounted(false); acquire() }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
        monitor = AppState.worker.scheduleWithFixedDelay({ checkHealth() }, 5, 15, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            AppState.worker.execute {
                try {
                    AppState.save(this, org.json.JSONObject().put("enabled", false))
                } catch (error: Exception) { AppState.reportError(error) }
            }
            return START_NOT_STICKY
        }
        AppState.worker.execute {
            try {
                if (AppState.prefs(this).getBoolean("enabled", false)) {
                    if (intent?.action == "reload" || !NativeBridge.call("status").optBoolean("running")) AppState.startTransport(this)
                } else stopSelf()
            } catch (error: Exception) { AppState.reportError(error) }
        }
        return START_STICKY
    }

    private fun checkHealth() {
        if (!AppState.prefs(this).getBoolean("enabled", false)) return
        try {
            var state = AppState.snapshot(this)
            if (!state.optBoolean("running")) {
                AppState.startTransport(this)
                state = AppState.snapshot(this)
            }
            if (!state.optBoolean("adbReady") && state.optBoolean("root") && SystemClock.elapsedRealtime() >= rootRetryAt) {
                rootRetryAt = SystemClock.elapsedRealtime() + 60_000
                RootAccess.worker.execute { RootAccess.restore(this, state.getInt("port")) }
            }
            val active = state.optInt("active")
            val text = when {
                active == 1 -> "1 active ADB tunnel"
                active > 1 -> "$active active ADB tunnels"
                state.getString("network") == "Offline" -> "Waiting for a network"
                !state.optBoolean("adbReady") && state.optBoolean("root") && RootAccess.status == "denied" -> "Allow root access to restore ADB"
                !state.optBoolean("adbReady") -> "Waiting for ADB"
                !state.optBoolean("relayReady") -> "Connecting through ${state.getString("network")}"
                else -> "Trusted computers can connect via Iroh"
            }
            getSystemService(NotificationManager::class.java).notify(1, notification(text))
        } catch (error: Exception) { AppState.reportError(error) }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunnelService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "tunnel").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("${applicationInfo.loadLabel(packageManager)} · Remote access on")
            .setContentText(text).setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
            .addAction(Notification.Action.Builder(null, "Stop remote access", stop).build()).build()
    }

    override fun onDestroy() {
        monitor?.cancel(false)
        handler.removeCallbacks(changed)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        wakeLock?.release()
        AppState.worker.execute { NativeBridge.call("stop") }
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
