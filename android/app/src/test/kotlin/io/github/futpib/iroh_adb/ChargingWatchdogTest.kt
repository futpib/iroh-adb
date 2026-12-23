package io.github.futpib.iroh_adb

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ChargingWatchdogTest {
    private val monitor = ChargingWatchdog()
    private var requests = 0
    private val events = mutableListOf<String>()

    private fun sample(seconds: Long, level: Int, charging: Boolean = false) {
        monitor.sample(seconds * 1000, level, !charging, charging, events::add) {
            requests++
            "USB PD reset"
        }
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
            restarted.sample(time * 1000, 53 - (time / 200).toInt(), true, false, events::add) {
                error("Should still be in cooldown")
            }
        }
        assertEquals(1, requests)
        restarted.sample(1_120_000, 47, true, false, events::add) {
            requests++
            "USB power role swap"
        }
        assertEquals(2, requests)
        assertTrue(events.last().contains("power role swap"))
    }

    @Test fun refusesShizukuBeforeLaunchingAProcess() {
        for (command in listOf("usb-charge-recover", "usb-charge-weak", "usb-dock-recover")) {
            assertThrows(IllegalArgumentException::class.java) {
                ModemCommands.run("", command, "", false)
            }
        }
    }

    @Test fun checksStoredChargeWhenAndroidStillReportsCharging() {
        fun charging(seconds: Long, level: Int, counter: Int) {
            monitor.sample(seconds * 1000, level, false, true, events::add, counter) {
                requests++
                "USB PD reset"
            }
        }
        charging(0, 26, 1_000_000)
        charging(15, 26, 995_000)
        charging(30, 25, 1_001_000)
        charging(45, 25, 999_000)
        charging(60, 25, 999_000)
        charging(150, 24, 980_000)
        assertEquals(0, requests)
        charging(165, 24, 977_000)
        assertEquals(1, requests)
        charging(180, 24, 976_000)
        charging(195, 24, 976_000)
        assertTrue(monitor.awaitingCharge)
        charging(210, 24, 980_000)
        assertTrue(events.last().contains("resumed"))
    }

    @Test fun skipsBootResetDuringDataSwapsAndOnPowerOnlyChargers() {
        val sys = Files.createTempDirectory("usb").toFile()
        try {
            val pd = sys.resolve("usbpd/usbpd0").apply { mkdirs() }
            pd.resolve("current_pr").writeText("sink")
            pd.resolve("current_dr").writeText("ufp")
            pd.resolve("contract").writeText("explicit")
            pd.resolve("pdo1").writeText("0a01912c")
            assertTrue(UsbDockRoot.waitForDock(sys))
            pd.resolve("pdo1").writeText("2e0190a0")
            assertFalse(UsbDockRoot.waitForDock(sys))
            pd.resolve("contract").writeText("implicit")
            assertTrue(UsbDockRoot.waitForDock(sys))
            pd.resolve("contract").writeText("explicit")
            pd.resolve("current_dr").writeText("dfp")
            assertTrue(UsbDockRoot.waitForDock(sys))
        } finally {
            sys.deleteRecursively()
        }
    }

    @Test fun bootRecoveryOnlyRequestsTheHostDataRole() {
        val port = Files.createTempDirectory("port").toFile()
        try {
            port.resolve("data_role").createNewFile()
            port.resolve("power_role").writeText("source [sink]")
            port.resolve("port_type").writeText("[dual] source sink")
            UsbDockRoot.requestHost(port)
            assertEquals("host\n", port.resolve("data_role").readText())
            assertEquals("source [sink]", port.resolve("power_role").readText())
            assertEquals("[dual] source sink", port.resolve("port_type").readText())
        } finally {
            port.deleteRecursively()
        }
    }

    @Test fun skipsDockRoleForAnActiveComputerConnection() {
        val sys = Files.createTempDirectory("usb").toFile()
        try {
            val state = sys.resolve("android_usb/android0/state")
            state.parentFile!!.mkdirs()
            state.writeText("CONFIGURED\n")
            assertTrue(UsbDockRoot.connectedToComputer(sys))
            state.writeText("DISCONNECTED\n")
            val udc = sys.resolve("udc/controller/state")
            udc.parentFile!!.mkdirs()
            udc.writeText("configured\n")
            assertTrue(UsbDockRoot.connectedToComputer(sys))
            udc.writeText("not attached\n")
            assertFalse(UsbDockRoot.connectedToComputer(sys))
        } finally {
            sys.deleteRecursively()
        }
    }

    private fun withSourceDock(test: (java.io.File) -> Unit) {
        val sys = Files.createTempDirectory("source").toFile()
        try {
            val battery = "power_supply/battery"
            val usb = "power_supply/usb"
            val values = mapOf(
                "$battery/status" to "Discharging", "$battery/capacity" to "53",
                "$battery/temp" to "330", "$battery/health" to "Good",
                "$battery/input_suspend" to "0", "$battery/battery_charging_enabled" to "1",
                "$usb/present" to "0", "$usb/pd_active" to "1",
                "$usb/moisture_detected" to "0", "$usb/connector_health" to "Cool",
                "usbpd/usbpd0/current_pr" to "source", "usbpd/usbpd0/current_dr" to "dfp",
                "typec/port0/power_role" to "[source] sink", "typec/port0/data_role" to "[host] device",
                "typec/port0/port_type" to "[dual] source sink",
                "typec/port0-partner/supports_usb_power_delivery" to "yes"
            )
            for ((path, value) in values) {
                sys.resolve(path).apply { parentFile!!.mkdirs(); writeText("$value\n") }
            }
            val controller = sys.resolve("usbpd/usbpd0/device").apply { mkdir() }
            Files.createSymbolicLink(sys.resolve("typec/port0/device").toPath(), controller.toPath())
            test(sys)
            assertFalse(sys.resolve("usbpd/usbpd0/hard_reset").exists())
        } finally {
            sys.deleteRecursively()
        }
    }

    @Test fun restoresInputWithoutCyclingEthernetWhenTheSwapWorks() = withSourceDock { sys ->
        sample(0, 54)
        monitor.sample(120_000, 53, true, false, events::add) {
            UsbCharging.reset(sys, false, { port ->
                assertEquals(sys.resolve("typec/port0"), port)
                sys.resolve("usbpd/usbpd0/current_pr").writeText("sink")
            }, { fail("A successful swap must not reconnect USB") })
        }
        assertTrue(events.single().contains("power role swap requested"))
        assertTrue(monitor.awaitingCharge)
        sample(135, 53, true)
        assertFalse(monitor.awaitingCharge)
        assertTrue(events.last().contains("resumed at 53% after the USB power role swap"))
    }

    @Test fun reconnectsWhenASwapIsRejectedOrIneffective() = withSourceDock { sys ->
        for (reject in listOf(true, false)) {
            val calls = mutableListOf<String>()
            val action = UsbCharging.reset(sys, false, {
                calls.add("swap")
                if (reject) throw java.io.IOException("swap rejected")
            }, { calls.add(it.name) })
            assertEquals(listOf("swap", "port0"), calls)
            assertTrue(action.contains("reconnect"))
        }
    }

    @Test fun doesNotDisconnectWhenThePowerSwapCompletesDespiteATimeout() = withSourceDock { sys ->
        val action = UsbCharging.reset(sys, false, {
            sys.resolve("usbpd/usbpd0/current_pr").writeText("sink")
            throw java.io.IOException("timeout")
        }, { fail("Power role already recovered") })
        assertEquals("USB power role swap", action)
    }

    @Test fun rechecksSafetyAndRolesBeforeReconnecting() = withSourceDock { sys ->
        for ((path, changed) in mapOf(
            "power_supply/battery/input_suspend" to "1", "power_supply/battery/status" to "Charging",
            "power_supply/usb/moisture_detected" to "1", "usbpd/usbpd0/current_dr" to "ufp",
            "typec/port0/power_role" to "source [sink]", "typec/port0/port_type" to "dual [source] sink"
        )) {
            val file = sys.resolve(path)
            val original = file.readText()
            assertThrows(IllegalStateException::class.java) {
                UsbCharging.reset(sys, false, { file.writeText(changed) }, { fail("Unsafe reconnect") })
            }
            file.writeText(original)
        }
    }

    @Test fun refusesUnrelatedControllersAndNonPdPeripherals() = withSourceDock { sys ->
        fun rejected() {
            assertThrows(IllegalStateException::class.java) {
                UsbCharging.reset(sys, false, { fail("Unsafe swap") }, { fail("Unsafe reconnect") })
            }
        }
        val second = sys.resolve("typec/port1")
        second.mkdir()
        rejected()
        second.delete()
        sys.resolve("power_supply/usb/pd_active").writeText("0")
        sys.resolve("typec/port0-partner/supports_usb_power_delivery").writeText("no")
        rejected()
        val adapter = sys.resolve("net/eth0/device")
        adapter.parentFile!!.mkdirs()
        val nic = sys.resolve("devices/usb1/1-1/1-1:1.0").apply { mkdirs() }
        Files.createSymbolicLink(adapter.toPath(), nic.toPath())
        rejected()
        adapter.delete()
        val hub = sys.resolve("devices/usb1/1-1/1-1.3/1-1.3:1.0").apply { mkdirs() }
        Files.createSymbolicLink(adapter.toPath(), hub.toPath())
        assertTrue(UsbCharging.reset(sys, false, {}, {}).contains("reconnect"))
        sys.resolve("power_supply/usb/pd_active").writeText("1")
        sys.resolve("typec/port0/device").apply { delete(); mkdir() }
        rejected()
    }

    @Test fun onlyResetsWeakChargingWhenTheLiveInputIsStillLimited() = withSourceDock { sys ->
        val pd = sys.resolve("usbpd/usbpd0")
        val usb = sys.resolve("power_supply/usb")
        val limit = usb.resolve("current_max")
        val reset = pd.resolve("hard_reset").apply { createNewFile() }
        sys.resolve("power_supply/battery/status").writeText("Charging")
        limit.writeText("100000")
        assertThrows(IllegalStateException::class.java) { UsbCharging.reset(sys, true) }
        pd.resolve("current_pr").writeText("sink")
        usb.resolve("present").writeText("1")
        assertThrows(IllegalStateException::class.java) { UsbCharging.reset(sys) }
        for (value in listOf("0", "100001", "1800000")) {
            limit.writeText(value)
            assertThrows(IllegalStateException::class.java) { UsbCharging.reset(sys, true) }
        }
        assertEquals("", reset.readText())
        limit.writeText("100000")
        assertEquals("USB PD reset", UsbCharging.reset(sys, true))
        assertEquals("1\n", reset.readText())
        reset.delete()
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
