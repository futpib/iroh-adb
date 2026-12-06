package io.github.futpib.iroh_adb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val prefs = AppState.prefs(context)
        if (android.os.Build.VERSION.SDK_INT >= 36 && ModemRecovery.enabled(context) && (prefs.getBoolean("boot", true) || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)) {
            context.startForegroundService(Intent(context, ModemService::class.java))
        }
        if (prefs.getBoolean("enabled", false) && (prefs.getBoolean("boot", true) || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)) {
            context.startForegroundService(Intent(context, TunnelService::class.java))
        }
    }
}
