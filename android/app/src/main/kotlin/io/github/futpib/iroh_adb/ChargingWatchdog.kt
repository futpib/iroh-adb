package io.github.futpib.iroh_adb

internal class ChargingWatchdog(retryAt: Long = 0L) {
    private var since = 0L
    private var startLevel = -1
    private var lastCharge = 0
    private var losingCharge = false
    private data class Attempt(val time: Long, val action: String)
    private var pending: Attempt? = null
    val awaitingCharge get() = pending != null
    var nextAttempt = retryAt
        private set
    var status = ""
        private set

    fun sample(
        now: Long, level: Int, draining: Boolean, charging: Boolean,
        record: (String) -> Unit, chargeCounter: Int = 0, reset: () -> String
    ) {
        // A stalled USB controller can report Charging while stored charge falls.
        val measured = chargeCounter > 0 && lastCharge > 0
        val gaining = measured && chargeCounter > lastCharge
        losingCharge = charging && measured && !gaining && (losingCharge || chargeCounter < lastCharge)
        lastCharge = chargeCounter
        pending?.let { attempt ->
            if (charging && level in 1..100 && (!measured || gaining)) {
                record("Charging resumed at $level% after the ${attempt.action}.")
            } else if (now - attempt.time >= 120_000) {
                record("Charging did not resume within two minutes of the ${attempt.action}.")
            } else return
            pending = null
        }

        if ((!draining && !losingCharge) || level !in 1 until UsbCharging.THRESHOLD) {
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
            val action = reset()
            pending = Attempt(now, action)
            status = "Waiting for charging to resume."
            record("$action requested at $level%.")
        } catch (failure: Exception) {
            status = "Charging recovery needs attention."
            record("At $level%: ${failure.message?.trim() ?: "USB charging recovery failed"}")
        }
    }
}
