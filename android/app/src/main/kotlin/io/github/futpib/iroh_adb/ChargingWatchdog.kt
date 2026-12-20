package io.github.futpib.iroh_adb

internal class ChargingWatchdog(retryAt: Long = 0L) {
    private var since = 0L
    private var startLevel = -1
    private var pendingSince: Long? = null
    var nextAttempt = retryAt
        private set
    var status = ""
        private set

    fun sample(
        now: Long, level: Int, draining: Boolean, charging: Boolean,
        record: (String) -> Unit, reset: () -> Unit
    ) {
        val pending = pendingSince
        if (pending != null) {
            if (charging && level in 1..100) {
                record("Charging resumed at $level% after the USB PD reset.")
            } else if (now - pending >= 120_000) {
                record("Charging did not resume within two minutes of the USB PD reset.")
            } else return
            pendingSince = null
        }

        if (!draining || level !in 1 until UsbCharging.THRESHOLD) {
            startLevel = -1
            status = when {
                level !in 0..100 -> "Battery level unavailable."
                charging -> "Charging normally."
                else -> "Monitoring for battery drain below ${UsbCharging.THRESHOLD}%."
            }
            return
        }
        if (startLevel < 0 || level > startLevel) {
            startLevel = level
            since = now
        }
        if (now < nextAttempt) {
            status = "Still discharging. Waiting before another check."
            return
        }
        status = "Checking for sustained battery drain."
        if (now - since < 120_000 || (level >= startLevel && level > 1)) return
        nextAttempt = now + 900_000
        startLevel = -1
        try {
            reset()
            pendingSince = now
            status = "Waiting for charging to resume."
            record("USB PD reset requested at $level%.")
        } catch (failure: Exception) {
            status = "Charging recovery needs attention."
            record("At $level%: ${failure.message?.trim() ?: "USB PD reset failed"}")
        }
    }
}
