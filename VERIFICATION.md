# Verification

Tested on 2026-12-05 and 2026-12-06. These results are point-in-time checks,
not a long-term availability guarantee.

## Physical phone

Target: POCO F4 / `munch`, Android 16, LineageOS
`23.2-20261109-NIGHTLY-munch`. During the initial 2026-12-05 checks,
rooted debugging was disabled and `su` was absent.
The app's root helper remained disabled. Android ADB authentication remained
enabled (`ro.adb.secure=1`).

- Authenticated Iroh reachability succeeded over mobile data, home Wi-Fi, and
  after returning to mobile data, using the same persistent phone identity.
- Actual ADB shell commands over Iroh returned the phone's serial and shell UID
  2000. Direct Wi-Fi ADB and Iroh ADB worked simultaneously against the same
  standard port-5555 listener. No loopback-only phone binding was configured.
- Disabling both Wi-Fi and mobile data made ADB unavailable. Restoring mobile
  data recovered ADB without restarting the companion. The initial measured
  recovery was about 36 seconds. The companion now also explicitly clears its
  own stale offline transport before retrying, without affecting other devices.
- With no ADB recovery host enabled, the Iroh endpoint returned about 45 seconds
  after a real phone reboot while Android still reported `RUNNING_LOCKED`.
  This establishes Iroh recovery, not availability of the ADB daemon itself.
- With `--usb-serial` enabled, a second real reboot recovered full ADB shell
  access over Iroh in about 42 seconds. The boot ID changed, the computer
  automatically issued `adb tcpip 5555`, and Android remained `RUNNING_LOCKED`.
  The app, ADB shell, and recovery all operated without root.
- The release APK was installed over the development APK while the phone was
  locked. Its service restarted automatically, kept the same identity, and
  the release desktop companion reconnected ADB after the old transport timed
  out. The reboot timing above was measured with the development APK; the
  release APK was tested through package replacement and actual ADB commands.
- A 2 MiB random file was pushed and pulled over Iroh using the release APK
  and release CLI on mobile data. SHA-256 matched; the complete round trip took
  about 36 seconds. Temporary files were removed from both devices.
- The installed Linux user service restarted its release companion after an
  intentional SIGKILL; ADB access returned automatically.

The initial checks left mobile data enabled and Wi-Fi disabled, matching the
initial network settings, with USB recovery enabled in the desktop companion.

## Root setup on the physical phone (2026-12-06)

Installed release APK 0.1.1 on the same POCO F4 with Magisk 31.1 (31100).
The actual installed boot partition matched the saved LineageOS boot image
before patching. Only active `boot_b` was flashed; the original image and
previous Magisk data were backed up outside this repository. The old LSPosed
module and Zygisk were disabled. Temporary LineageOS rooted debugging was
turned off again; ordinary ADB reports UID 2000 and `su -c id` reports UID 0.

- With Iroh ADB's Magisk grant absent, opening **Automatic ADB recovery** in
  Iroh ADB showed the Magisk instructions and left recovery disabled.
- **Open Magisk** opened the actual Superuser tab. Returning without granting
  access automatically checked again and kept setup pending; it did not report
  success or enable the recovery helper.
- Following the app's instructions to grant Iroh ADB access and returning to
  Iroh ADB automatically ran a root command from the app, showed the success
  screen, and enabled recovery. The pending flag was cleared in device-protected
  storage. Both the denied and success screens were visually inspected.
- **Background operation** opened Android's permission dialog, and accepting
  it changed the app's status to battery optimization disabled.
- With the desktop companion's `--usb-serial` option removed, `adb usb`
  deliberately removed TCP ADB. The phone's root helper restored port 5555;
  a real ADB shell over Iroh returned as UID 2000 after 6.43 seconds. Logcat
  recorded the app restoring network ADB with root. The listener remained
  `*:5555`, its address override remained empty, and ADB authentication stayed on.
- A real reboot requested through Iroh recovered full ADB access over mobile
  data with the USB recovery helper still disabled. A changed boot ID and
  `RUNNING_LOCKED` established recovery before the first unlock; the app's log
  recorded restoring port 5555 with root. Recovery elapsed time was not measured:
  the initiating `adb reboot` command timed out after the phone disconnected.
  Subsequent Iroh shell commands returned UID 2000 and `su -c id` returned UID 0.

The phone now has root recovery, boot startup, and the battery exemption enabled.
Mobile data remains on and Wi-Fi remains off. The desktop companion runs without
`--usb-serial`, so it cannot mask a failure of phone-side ADB recovery.

## Ethernet modem on the physical phone (2026-12-06)

Installed release APK 0.1.2 on the same rooted POCO F4. A USB-C dock with a
Realtek RTL8153 Ethernet controller connects to the phone; its Ethernet cable
connects to a second RTL8153 on the laptop. A wall charger powers the dock.
No router configuration was changed. The laptop's Wi-Fi remained available,
so all downstream internet checks explicitly bound traffic to its Ethernet
interface, `enp44s0u2`.

- Android supplied a DHCP lease and DNS service to the laptop. A DNS query to
  the phone's Ethernet gateway returned answers, and Ethernet-bound HTTPS
  returned HTTP 200. A 5,000,000-byte download completed at about 9.8 MB/s;
  this short transfer is not a maximum-throughput benchmark.
- Android's tethering state and offload flows showed `eth0` downstream and
  `rmnet_data1` upstream, later `rmnet_data3` after mobile reconnection.
  Telephony reported `NR_NSA` and a secondary NR physical
  channel, establishing active 5G NSA rather than relying on the status icon.
- Enabling **Keep Ethernet internet available** through the actual app UI
  started the separate foreground service and displayed the sharing state.
  The physical screen and external-power status were visually inspected.
- Stopping Android Ethernet tethering while leaving app recovery enabled
  produced an actual `UNAVAILABLE` to `TETHERED` transition in Android's log.
  The app requested recovery and Ethernet-bound HTTPS returned after 4.78
  seconds without reconfiguring the client.
- Disabling mobile data through direct Ethernet ADB left `mobile_data2=0`
  through the 122-second sample. The phone's watchdog restored it and
  Ethernet-bound HTTPS succeeded after 127.5 seconds. No host command restored
  mobile data. The app displayed the waiting state during the outage; Iroh ADB
  also reconnected afterward.
- Replacing the installed APK resumed both enabled services from persisted
  settings. Turning Ethernet mode off stopped tethering and its foreground
  service while the Iroh foreground service remained active. Turning it back
  on restored internet access.
- Reconnecting the dock with its wall charger attached changed Android from
  discharging to externally powered and charging. USB power-supply `online`
  became 1; the phone reported 100% battery and approximately 33.6 degrees C.
  This first replug occurred while modem mode was off and does not establish
  automatic cable recovery.
- A second physical dock unplug/replug with modem mode enabled was captured
  continuously: laptop carrier dropped, Ethernet-bound HTTPS failed, and the
  phone's Ethernet interface index changed from 22 to 23. The app restored
  tethering and the laptop automatically reacquired its DHCP lease. HTTPS
  returned about 28 seconds after the first recorded disconnected sample
  (about 18 seconds after the first carrier-up sample), without any manual
  recovery command. Charging remained active after reconnection. Iroh ADB
  recovered too. Ordinary authenticated network ADB succeeded through a fresh
  host ADB server against the same port-5555 listener; its old direct transport
  in the original host server remained stale/offline after the replug.

No phone reboot was performed for this feature. Its locked-boot receiver and
device-protected settings are implemented, but a real reboot of the Ethernet
service remains untested. Earlier ADB reboot results above do not establish
Ethernet recovery after reboot.

## USB dock charging recovery (2026-12-20 UTC)

On a physical POCO F4 with LineageOS 23.2, Android recorded a missed
charging cycle followed by a battery shutdown. The history showed the
normal 70% cutoff and a fall through the usual 59% restart point to 0%.
It did not identify which component failed to resume charging.

The root helper rejected a healthy battery. A temporary test harness then
called the same reset code with a simulated discharging status. The remaining
readings and the USB PD controller came from the phone. The test left Android's
battery state and charge limit alone.

- USB input fell to zero. Android reported charging again in about two seconds.
  The dock returned to its 9 V contract in about seven seconds.
- The Ethernet adapter re-enumerated. Carrier returned in about nine seconds.
  The original interface-bound ping lost 49 of 55 replies. A fresh Ethernet
  ping succeeded. Hotspot and cellular pings each received all 55 replies.
- The ARM64 release build was installed in place with recovery enabled.
  Iroh ADB reconnected before unlock. Both foreground services were active,
  the watchdog reported charging, and Ethernet and hotspot were tethered.
  Fresh Ethernet, hotspot and cellular checks each received all five replies.

The sustained discharge trigger, cooldown and outcome reporting were exercised
in JVM tests. A repeat of the original charging failure and automatic boot from
power-off remain untested.

## USB power reversal on the physical phone (2026-12-23)

The POCO F4 reached its 70% limit. The previous kernel log showed a USB
undervoltage interrupt, a detach and a new connection with the dock as the
power sink. The phone continued supplying power through its usual recharge
threshold. The previous watchdog recorded a skipped reset at 1% because the
phone was the source. Android recorded a battery shutdown at 0%. These logs
do not identify the cause of the voltage drop.

- A supervised test at 25% briefly made the phone supply power. It returned
  to the sink role within seconds, before the two-minute watchdog trigger.
  The older boot workaround also attempted a role change during reconnection.
  Ethernet disappeared and the USB driver remained in a data-role swap.
  Android reported charging with a 100 mA input limit while the battery
  fell to 23%. All 13 hotspot pings and 8 of 11 mobile pings succeeded
  during the initial test.
- A manual shell reboot at 23% stalled during restart. The phone was moved
  to a direct charger. Android subsequently reported the shell reboot and
  resumed charging from 22%. The app does not initiate reboots.
- The updated root helper skipped the live power-only charger. A temporary
  harness on the same phone used real port identity and battery safety
  readings, with simulated roles and writes to private files. It exercised
  a successful power swap, a refused swap followed by a sink reconnect and
  restoration of automatic negotiation, a 100 mA reset and a data-only boot
  request. The two-minute trigger and charge counter checks ran in JVM tests.
- The ARM64 build with version code 9 was installed over Iroh. All 50
  phone-to-hotspot-client pings succeeded across the update. The installed
  APK matched the local SHA-256 digest and both foreground services resumed.
  Four HTTPS requests over mobile data succeeded. The 70% charge limit
  remained enabled and both the battery percentage and stored charge rose
  on the direct charger.

Automatic recovery from a sustained reversal, Ethernet on the revised boot
path and a cold start on charger insertion remain unverified on the dock.

## UI and automated checks

- Android 35 x86_64 emulator using hardware-accelerated native Xorg: rendered
  the app, added a trusted computer through the form, accepted the notification
  permission, started remote access, and reached the ready state. During those
  initial checks the physical phone's UI was password-locked; the 0.1.1 setup
  flow was subsequently inspected on the unlocked physical phone as described above.
- Five Rust tests passed: persistent identity/corruption handling, fail-closed
  configuration, a real Iroh transport carrying a 1 MiB payload with half-close,
  rejection of untrusted peers before TCP access, and a reachability probe when
  no ADB listener exists.
- Two Flutter widget tests, Flutter analysis, Rust Clippy with warnings denied,
  Rust formatting, shellcheck, and systemd unit verification passed.
- ARM64 and x86_64 development APKs, ARM64 release APK, and release desktop CLI
  built successfully. APKs currently use development signing.
- For 0.1.1, eight Flutter tests and Flutter analysis passed, and the ARM64
  release APK built and was installed on the physical phone. The six additional
  tests cover denied access, returning with and without a grant, missing root,
  timeout, manager-launch failure, pending setup after process recreation, and
  revoked access on returning to the main screen. Missing-root, timeout, and
  older root-manager popup behavior were not exercised on this rooted phone.
- For 0.1.2, all twelve Flutter tests, Flutter analysis, Dart formatting, and
  `git diff --check` passed. The ARM64 release APK built and was installed.
  The new widget tests cover enabling without prematurely claiming internet
  access, native failure, visible mobile/power outages, and the manual fallback
  on older Android versions. Rust was unchanged for this feature.

## Limits

- A reboot without an authorized USB host cannot restore a missing TCP ADB
  listener through the non-root app alone. Iroh still starts independently.
- An extended unattended soak remains untested. The physical dock replug result
  above covers Ethernet modem recovery; earlier USB ADB detach simulations did
  not establish a reliable disconnected state and are not counted as cable tests.
- Root recovery is optional; the physical root-manager flow was tested with
  Magisk 31.1. Other root managers were not physically tested.
- Paired Wireless debugging/TLS is not the transport used here. Existing
  wireless-debugging settings are preserved.
- Ethernet recovery requires Android 16 or later and root. It cannot restore
  internet during a carrier outage, missing coverage, or a hardware failure.
  Sustained charging under heavy traffic and extended unattended operation
  have not been measured.

Raw local receipts and screenshots are kept in the ignored `artifacts/`
directory. Temporary emulator instances, native-display authorization copies,
and display changes were cleaned up after testing.
