# Verification

Tested on 2026-12-05. These results describe the initial implementation, not a
long-term availability guarantee.

## Physical phone

Target: POCO F4 / `munch`, Android 16, LineageOS
`23.2-20261109-NIGHTLY-munch`. Rooted debugging was disabled and `su` was absent.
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

The phone was left with mobile data enabled and Wi-Fi disabled, matching the
initial network settings. Standard network ADB and the Iroh service remain
enabled. This computer runs the companion with USB recovery enabled.

## UI and automated checks

- Android 35 x86_64 emulator using hardware-accelerated native Xorg: rendered
  the app, added a trusted computer through the form, accepted the notification
  permission, started remote access, and reached the ready state. The physical
  phone's UI could not be inspected because it remained password-locked.
- Five Rust tests passed: persistent identity/corruption handling, fail-closed
  configuration, a real Iroh transport carrying a 1 MiB payload with half-close,
  rejection of untrusted peers before TCP access, and a reachability probe when
  no ADB listener exists.
- Two Flutter widget tests, Flutter analysis, Rust Clippy with warnings denied,
  Rust formatting, shellcheck, and systemd unit verification passed.
- ARM64 and x86_64 development APKs, ARM64 release APK, and release desktop CLI
  built successfully. APKs currently use development signing.

## Limits

- A reboot without an authorized USB host cannot restore a missing TCP ADB
  listener through the non-root app alone. Iroh still starts independently.
- Physical cable unplug/replug and an extended unattended soak remain untested.
  Host USB detach simulations did not establish a reliable disconnected state
  and are not counted as passing cable tests.
- Root recovery is optional and has not been tested on a rooted device.
- Paired Wireless debugging/TLS is not the transport used here. Existing
  wireless-debugging settings are preserved.
- Cellular reconnection and tethering recovery are not implemented by this app.

Raw local receipts and screenshots are kept in the ignored `artifacts/`
directory. Temporary emulator instances, native-display authorization copies,
and display changes were cleaned up after testing.
