package io.github.futpib.iroh_adb

import android.app.*
import android.content.Intent
import android.content.IntentFilter
import android.net.*
import android.os.*
import org.json.JSONObject
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@android.annotation.TargetApi(36)
class ModemService : Service() {
    private var monitor: ScheduledFuture<*>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var nextMobileAttempt = 0L
    private var mobileMissingSince = 0L
    private var nextPrepareAttempt = 0L
    private var preparedOptions = ""
    private var nextGroAttempt = 0L
    private var groConfiguration = ""
    private var nextDockAttempt = 0L
    private var chargingWatchdog: ChargingWatchdog? = null
    @Volatile private var observed = false
    @Volatile private var upstreamNetwork: Network? = null
    private val callback = object : TetheringManager.TetheringEventCallback {
        @androidx.annotation.Keep
        fun onUpstreamChanged(network: Network?) { upstreamNetwork = network }
        override fun onTetheredInterfacesChanged(interfaces: Set<TetheringInterface>) {
            ModemRecovery.ethernet.tethered = interfaces.filter { it.type == 5 }.map { it.`interface` }
            ModemRecovery.hotspot.tethered = interfaces.filter { it.type == 0 }.map { it.`interface` }
            observed = true
            ModemRecovery.worker.execute { checkEthernetGro(SystemClock.elapsedRealtime(), ModemRecovery.options(this@ModemService)) }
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

    private fun recover(mode: String, now: Long, internet: Boolean) {
        if (!ModemRecovery.enabled(this, mode)) return
        val output = ModemRecovery.output(mode)
        if ((!output.initialized || output.tethered.isEmpty()) && now >= output.nextAttempt) {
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
                ModemRecovery.refreshHotspot(this)
            } catch (failure: Exception) {
                ModemRecovery.hotspotInfo = JSONObject().put("statusError", failure.message ?: "Hotspot details are unavailable")
                android.util.Log.w("IrohADB", "Hotspot status unavailable", failure)
            }
        }
        output.state = when {
            output.error.isNotEmpty() -> "error"
            mode == "ethernet" && output.initialized && output.tethered.isEmpty() -> "waiting_dock"
            output.tethered.isEmpty() -> "starting"
            !internet -> "waiting_internet"
            else -> "sharing"
        }
    }

    private fun checkHealth() {
        if (!ModemRecovery.enabled(this)) return
        try {
            val now = SystemClock.elapsedRealtime()
            val options = ModemRecovery.options(this)
            checkCharging(now, options)
            if (!observed) return
            val cm = getSystemService(ConnectivityManager::class.java)
            val mobile = cm.allNetworks.any {
                val capabilities = cm.getNetworkCapabilities(it)
                capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            ModemRecovery.mobile = mobile
            val upstream = upstreamNetwork?.let { cm.getNetworkCapabilities(it) }
            val internet = upstream?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            ModemRecovery.upstream = when {
                upstream == null -> ""
                upstream.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
                upstream.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                upstream.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Internet"
            }
            checkUsbDock(now, options)
            checkEthernetGro(now, options)
            val preparation = listOf(options.getString("access"), options.getBoolean("disconnectWifi"), options.getBoolean("enableData")).toString()
            val wifi = getSystemService(android.net.wifi.WifiManager::class.java).isWifiEnabled
            if ((preparedOptions != preparation || (options.getBoolean("disconnectWifi") && wifi)) && now >= nextPrepareAttempt) {
                nextPrepareAttempt = now + 60_000
                if (options.getBoolean("disconnectWifi")) ModemRecovery.command(this, "wifi-off")
                if (options.getBoolean("enableData")) ModemRecovery.command(this, "data-on")
                preparedOptions = preparation
            }
            recover("ethernet", now, internet)
            recover("hotspot", now, internet)
            val needed = options.getBoolean("retryData") && (ModemRecovery.enabled(this, "hotspot") || ModemRecovery.ethernet.tethered.isNotEmpty())
            if (!needed || mobile || internet) mobileMissingSince = 0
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
                "waiting_internet" -> "waiting for internet"
                "error" -> "needs attention"
                else -> "recovering"
            }
            "$label: $state"
        }
        getSystemService(NotificationManager::class.java).notify(2, notification(text))
    }

    private fun checkCharging(now: Long, options: JSONObject) {
        if (options.getString("access") != "root" || !options.getBoolean("recoverCharging")) {
            chargingWatchdog = null
            return
        }
        try {
            val prefs = AppState.prefs(this)
            val watchdog = chargingWatchdog ?: run {
                val boot = android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT)
                val retryAt = if (prefs.getInt("chargingAttemptBoot", -1) == boot) prefs.getLong("chargingRetryAt", 0L) else 0L
                ChargingWatchdog(retryAt).also { chargingWatchdog = it }
            }
            val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val raw = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 0) ?: 0
            val level = if (scale > 0 && raw in 0..scale) raw * 100 / scale else -1
            val state = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val draining = state == BatteryManager.BATTERY_STATUS_DISCHARGING || state == BatteryManager.BATTERY_STATUS_NOT_CHARGING
            val charging = state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL
            val counter = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            watchdog.sample(now, level, draining, charging, { event ->
                android.util.Log.i("IrohADB", event)
                val time = java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ')
                prefs.edit().putString("chargingEvent", "$time · $event").apply()
            }, counter) {
                val boot = android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT)
                check(prefs.edit().putInt("chargingAttemptBoot", boot).putLong("chargingRetryAt", watchdog.nextAttempt).commit()) {
                    "Could not save the charging recovery cooldown"
                }
                val action = if (charging) "usb-charge-weak" else "usb-charge-recover"
                ModemCommands.run(applicationInfo.sourceDir, action, "", true)
                    .trim().lineSequence().last()
            }
            if (ModemRecovery.chargingStatus != watchdog.status) {
                android.util.Log.i("IrohADB", "Dock charging at $level%: ${watchdog.status}")
                ModemRecovery.chargingStatus = watchdog.status
            }
        } catch (failure: Exception) {
            ModemRecovery.chargingStatus = "Could not check charging: ${failure.message}"
            android.util.Log.w("IrohADB", "Charging check failed", failure)
        }
    }

    private fun checkUsbDock(now: Long, options: JSONObject) {
        if (!ModemRecovery.enabled(this, "ethernet") || options.getString("access") != "root" || !options.getBoolean("recoverUsbDock")) return
        if (ModemRecovery.ethernet.tethered.isNotEmpty()) {
            ModemRecovery.dockStatus = "Ethernet adapter connected"
            ModemRecovery.dockError = ""
            nextDockAttempt = maxOf(nextDockAttempt, now + 45_000)
            return
        }
        if (now < 30_000 || now < nextDockAttempt || chargingWatchdog?.awaitingCharge == true) return
        nextDockAttempt = now + 60_000
        try {
            val boot = android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
            check(boot >= 0) { "Could not identify this boot; USB role reset skipped" }
            val prefs = AppState.prefs(this)
            if (prefs.getInt("usbDockAttemptBoot", -1) == boot) return
            check(prefs.edit().putInt("usbDockAttemptBoot", boot).commit())
            val result = ModemCommands.run(applicationInfo.sourceDir, "usb-dock-recover", "", true)
            val value = JSONObject(result.lineSequence().last { it.startsWith("{") })
            ModemRecovery.dockStatus = value.getString("message")
            if (value.getBoolean("attempted")) {
                android.util.Log.i("IrohADB", ModemRecovery.dockStatus)
            } else check(prefs.edit().remove("usbDockAttemptBoot").commit())
            ModemRecovery.dockError = ""
        } catch (failure: Exception) {
            ModemRecovery.dockError = "USB dock recovery failed: ${failure.message}"
            android.util.Log.w("IrohADB", ModemRecovery.dockError, failure)
        }
    }

    private fun checkEthernetGro(now: Long, options: JSONObject) {
        val interfaces = ModemRecovery.ethernet.tethered.sorted()
        val enabled = ModemRecovery.enabled(this, "ethernet") && options.getString("access") == "root" && options.getBoolean("disableEthernetGro")
        val configuration = "$enabled:$interfaces"
        if (groConfiguration != configuration) {
            groConfiguration = configuration
            nextGroAttempt = 0
            ModemRecovery.groInterfaces = emptyList()
            ModemRecovery.groError = ""
        }
        if (!enabled || interfaces.isEmpty() || now < nextGroAttempt) return
        nextGroAttempt = now + 60_000
        val applied = mutableListOf<String>()
        try {
            for (iface in interfaces) {
                ModemCommands.run(applicationInfo.sourceDir, "ethernet-gro-off", iface, true)
                applied.add(iface)
            }
            if (ModemRecovery.groInterfaces != applied || ModemRecovery.groError.isNotEmpty())
                android.util.Log.i("IrohADB", "Ethernet GRO disabled and verified on ${applied.joinToString()}")
            ModemRecovery.groInterfaces = applied
            ModemRecovery.groError = ""
            nextGroAttempt = now + 15_000
        } catch (failure: Exception) {
            ModemRecovery.groInterfaces = applied
            ModemRecovery.groError = "Ethernet GRO workaround failed: ${failure.message}"
            android.util.Log.w("IrohADB", ModemRecovery.groError, failure)
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "modem").setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Modem").setContentText(text).setContentIntent(open).setOngoing(true).build()
    }

    override fun onDestroy() {
        monitor?.cancel(false)
        ModemRecovery.chargingStatus = ""
        getSystemService(TetheringManager::class.java).unregisterTetheringEventCallback(callback)
        wakeLock?.release()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
