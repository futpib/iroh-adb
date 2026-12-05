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
            AppState.prefs(this).edit().putBoolean("enabled", false).commit()
            stopSelf()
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
                restoreAdb(state.getInt("port"))
            }
            val text = when {
                state.getString("network") == "Offline" -> "Waiting for a network"
                !state.optBoolean("adbReady") -> "Waiting for ADB"
                !state.optBoolean("relayReady") -> "Connecting through ${state.getString("network")}"
                else -> "Available through ${state.getString("network")}"
            }
            getSystemService(NotificationManager::class.java).notify(1, notification(text))
        } catch (error: Exception) { AppState.reportError(error) }
    }

    private fun restoreAdb(port: Int) {
        require(port in 1..65535)
        val command = "setprop service.adb.tcp.port $port && setprop ctl.restart adbd"
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        if (!process.waitFor(20, TimeUnit.SECONDS)) { process.destroyForcibly(); error("Root request timed out") }
        val output = process.inputStream.bufferedReader().readText().take(1000)
        check(process.exitValue() == 0) { "Could not restore ADB: $output" }
        AppState.error = ""
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, TunnelService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "tunnel").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Iroh ADB").setContentText(text).setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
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
