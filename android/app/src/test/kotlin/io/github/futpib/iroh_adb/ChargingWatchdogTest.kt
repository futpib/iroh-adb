package io.github.futpib.iroh_adb

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ChargingWatchdogTest {
    private val monitor = ChargingWatchdog()
    private var requests = 0
    private val events = mutableListOf<String>()

    private fun sample(seconds: Long, level: Int, charging: Boolean = false) {
        monitor.sample(seconds * 1000, level, !charging, charging, events::add) { requests++ }
    }

    @Test fun ignoresNormalChargeCyclesAndTransientDrops() {
        sample(0, 70)
        sample(3000, 59)
        sample(3100, 60, true)
        sample(4000, 55)
        sample(4100, 54)
        sample(4200, 53)
        sample(4210, 53, true)
        sample(4400, 52)
        sample(4700, 52)
        sample(4800, -1)
        sample(4900, 50)
        assertEquals(0, requests)
    }

    @Test fun requiresFallingLevelAndChecksTheOutcome() {
        sample(0, 54)
        sample(120, 54)
        assertEquals(0, requests)
        sample(210, 53)
        assertEquals(1, requests)
        assertTrue(events.single().contains("requested"))
        sample(225, 53)
        sample(240, 53, true)
        assertTrue(events.last().contains("resumed"))
        sample(255, 53, true)
        assertEquals(2, events.size)
    }

    @Test fun boundsRepeatedAttemptsAfterAResetOrHelperFailure() {
        sample(0, 35)
        sample(120, 34)
        sample(240, 33)
        assertTrue(events.last().contains("did not resume"))
        sample(1019, 30)
        assertEquals(1, requests)
        monitor.sample(1_020_000, 30, true, false, events::add) { error("unavailable") }
        assertTrue(events.last().contains("unavailable"))
        sample(1035, 30)
        sample(1400, 29)
        assertEquals(1, requests)
        sample(1920, 27)
        assertEquals(2, requests)
    }

    @Test fun doesNotWaitForZeroAtOnePercent() {
        sample(0, 1)
        sample(119, 1)
        assertEquals(0, requests)
        sample(120, 1)
        assertEquals(1, requests)
    }

    @Test fun restoresTheCooldownAfterServiceRestart() {
        sample(0, 54)
        sample(220, 53)
        val restarted = ChargingWatchdog(monitor.nextAttempt)
        for (time in listOf(230L, 500L, 1119L)) {
            restarted.sample(time * 1000, 53 - (time / 200).toInt(), true, false, events::add) { requests++ }
        }
        assertEquals(1, requests)
        restarted.sample(1_120_000, 47, true, false, events::add) { requests++ }
        assertEquals(2, requests)
    }

    @Test fun refusesShizukuBeforeLaunchingAProcess() {
        assertThrows(IllegalArgumentException::class.java) {
            ModemCommands.run("", "usb-charge-recover", "", false)
        }
    }

    @Test fun checksTheLiveDockAndChargingPolicyBeforeWritingOnlyTheResetNode() {
        val sys = Files.createTempDirectory("charging").toFile()
        try {
            val battery = "power_supply/battery"
            val usb = "power_supply/usb"
            val port = "usbpd/usbpd0"
            val values = mapOf(
                "$battery/status" to "Discharging", "$battery/capacity" to "53",
                "$battery/temp" to "335", "$battery/health" to "Good",
                "$battery/input_suspend" to "0", "$battery/battery_charging_enabled" to "1",
                "$usb/present" to "1", "$usb/pd_active" to "1",
                "$usb/moisture_detected" to "0", "$usb/connector_health" to "Cool",
                "$port/current_pr" to "sink", "$port/current_dr" to "dfp"
            )
            for ((path, value) in values) {
                sys.resolve(path).apply { parentFile!!.mkdirs(); writeText("$value\n") }
            }
            val reset = sys.resolve("$port/hard_reset")
            assertThrows(java.io.IOException::class.java) { UsbCharging.reset(sys) }
            assertFalse(reset.exists())
            reset.createNewFile()
            for ((path, value) in listOf(
                "$battery/status" to "Charging", "$battery/capacity" to "55",
                "$battery/temp" to "420", "$battery/health" to "Overheat",
                "$battery/input_suspend" to "1", "$battery/battery_charging_enabled" to "0",
                "$usb/present" to "0", "$usb/pd_active" to "0",
                "$usb/moisture_detected" to "1", "$usb/connector_health" to "Hot",
                "$port/current_pr" to "source", "$port/current_dr" to "ufp"
            )) {
                sys.resolve(path).writeText(value)
                assertThrows(path, IllegalStateException::class.java) { UsbCharging.reset(sys) }
                sys.resolve(path).writeText(values.getValue(path))
            }
            val second = sys.resolve("usbpd/usbpd1")
            second.mkdir()
            assertThrows(IllegalStateException::class.java) { UsbCharging.reset(sys) }
            second.delete()
            assertEquals("", reset.readText())
            UsbCharging.reset(sys)
            assertEquals("1\n", reset.readText())
            for ((path, value) in values) assertEquals(value, sys.resolve(path).readText().trim())
        } finally {
            sys.deleteRecursively()
        }
    }
}
