# Iroh ADB

Reach an Android phone by a persistent public key, across Wi-Fi, mobile data,
Ethernet, and network outages. The phone runs an Iroh endpoint; the desktop
companion exposes a local TCP port and reconnects ordinary ADB after failures.

The Android app uses Flutter and Material 3, a Kotlin foreground service, and a
Rust transport, following the patterns in `iroh-ssh-android` and `zondd`.

[<img src="https://raw.githubusercontent.com/ImranR98/Obtainium/main/assets/graphics/badge_obtainium.png" height="80" alt="Get it on Obtainium">](https://apps.obtainium.imranr.dev/redirect?r=obtainium://add/https://github.com/futpib/iroh-adb)

## Screenshots

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="240" alt="Iroh ADB ready for connections with a trusted computer and a persistent device ID">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="240" alt="Initial setup with remote access disabled until a trusted computer is added">
</p>

Captured from the running app on an Android emulator.

## Android downloads and updates

Install `app-release.apk` from [GitHub Releases](https://github.com/futpib/iroh-adb/releases).
The APK supports ARM64 and x86_64 devices running Android 8.0 or later.
To track updates in Obtainium, use the badge above or add
`https://github.com/futpib/iroh-adb` as the app source. No APK filter is needed.
Downloads become available after the first **Build APK** release is published.

Install the desktop companion separately using the instructions below.

## Desktop installation

On Arch Linux, install the [`iroh-adb-git`](https://aur.archlinux.org/packages/iroh-adb-git)
package from the AUR:

```sh
paru -S iroh-adb-git
```

The package includes the Linux companion, the ADB setup script, and the systemd
user service. Install the Android app separately on the phone.

To build the companion from source:

```sh
cargo build --release --bin iroh-adb
install -Dm755 target/release/iroh-adb ~/.local/bin/iroh-adb
```

Ensure `~/.local/bin` is in your `PATH` when using a source installation.

## Connect

1. [Install the desktop companion](#desktop-installation).
2. Run `iroh-adb identity` on the computer. In the app, open **Trusted
   computers → + → Scan QR code** and point the camera at the terminal.
   You can also paste the 64-character computer ID. Check the ID, give the
   computer a name, and tap **Trust**.
3. Enable network ADB on the phone, then select **Start remote access**.
4. On the computer, run the connection command shown in the app,
   or use the device QR code as described below.

   ```sh
   iroh-adb connect PHONE_DEVICE_ID
   adb -s 127.0.0.1:5556 shell
   ```

The companion defaults to local port 5556 and ADB server port 5037. Use
`--listen 127.0.0.1:PORT` or `--adb-server-port PORT` to change them.
`--no-auto-adb` leaves ADB connection management to the caller.

Use `iroh-adb probe PHONE_DEVICE_ID` to check authenticated Iroh reachability
without requiring a running ADB listener. A successful probe establishes the
network path and trusted-peer check, not ADB shell access.

Each endpoint has a persistent key. The computer stores its key in
`$XDG_CONFIG_HOME/iroh-adb`, or `~/.config/iroh-adb`, with mode 0600. The phone
stores its key in private device-protected storage so it is available before
first unlock. Android backup is disabled. Treat those private keys as
credentials; only share the public IDs displayed by the app and CLI.

### QR codes

- **Computer to Android.** `iroh-adb identity` shows the computer QR code in
  a terminal and prints just the public ID when piped. Use `iroh-adb identity --qr`
  to force QR output. To pair without camera access, run
  `iroh-adb identity --qr-file computer.png`, transfer that file to the Android
  device, and choose **Open QR image** in the same dialog.
- **Android to computer.** Under **This device**, tap **Show QR code**. Run
  `iroh-adb connect --qr` to scan it with a webcam, or
  `iroh-adb connect --qr device.png` to read a screenshot. Both forms work
  with `iroh-adb probe` too. Desktop scanning needs the optional ZBar tools
  (`zbarcam` for the webcam and `zbarimg` for images).

The codes contain only a role and public ID (`iroh-adb:computer:ID` or
`iroh-adb:device:ID`). The app reads them locally and requests camera access
only when you choose to scan. Scanning fills the ID field. Trust still requires
confirmation, remote access has its own switch, and Android checks ADB
authorization separately.

## Check and stop remote access

The main screen shows whether remote access is on, whether ADB is ready,
and which trusted computers have an open tunnel. A single computer can hold
several tunnels. A tunnel means the computer reached the device’s ADB listener.
Android still checks its ADB authorization. Probes do not count as tunnels.

Use **Stop remote access** at the bottom of the main screen or in the Android
notification. The button stays visible as you scroll. Stopping closes this
app’s tunnels and keeps them off until you select **Start remote access**.
It leaves USB debugging, direct network ADB, and other installed builds alone.
Allow notifications to see the access indicator outside the app.

## ADB setup and reboot behavior

The app runs without root. Enable Android's network ADB through an already
authorized USB connection, or reuse an existing TCP listener. Ordinary network
ADB and Iroh work simultaneously: the app connects to the same listener locally
and does not change its bindings or disable USB or wireless debugging. Android's
normal ADB host authorization still applies.

Connect USB and run:

```sh
ADB_SERVER_PORT=5037 scripts/setup-adb.sh PHONE_SERIAL
```

With the AUR package, use `/usr/share/iroh-adb/setup-adb.sh` in place of
`scripts/setup-adb.sh`.

The script keeps an existing listener unchanged. Otherwise, it runs
`adb tcpip 5555`, which enables standard authenticated network ADB for the
current boot without root. Select the matching port in the app if your existing
listener uses another port. To disable this TCP listener later, run `adb usb`.

For unattended **non-root** reboots while attached to an authorized USB host,
run the desktop companion with the phone's USB serial:

```sh
iroh-adb connect PHONE_DEVICE_ID --usb-serial PHONE_USB_SERIAL
```

The companion checks that specific USB device every five seconds and enables
TCP ADB when it is missing. It preserves existing listeners and works across
USB disconnection/reconnection. ADB traffic still travels through Iroh, so
unplugging USB does not end remote access. The host must have already been
authorized by Android and must remain running. Use `--usb-adb-port PORT` if the
app uses a port other than 5555. Stop this recovery mode before deliberately
disabling TCP ADB with `adb usb`.

After reboot without an authorized USB recovery host, Iroh starts automatically,
but a regular Android app cannot
enable a missing ADB TCP listener by itself. If the ROM does not restore
network ADB, repeat USB setup. Android's paired Wireless debugging uses a
separate TLS listener and depends on Wi-Fi; it does not provide this app's
unattended cellular-only reboot recovery. This version uses the standard
`adb tcpip` listener, and leaves existing paired Wireless debugging untouched.

For unattended phone reboots without a USB recovery host, open **Automatic ADB
recovery** under **Keep available**. Iroh ADB requests root and verifies that
its own process can run a command as UID 0 before enabling recovery. Root
requests run separately from tunnel health checks and have a 30-second timeout.

On [Magisk 31.1 and later](https://github.com/topjohnwu/Magisk/releases/tag/v31.1),
access must be granted ahead of time; Magisk no longer shows a request popup.
Iroh ADB explains the steps and its **Open Magisk** button
opens the Superuser tab. Tap **Grant Superuser**, find **Iroh ADB**, and allow it.
Returning to Iroh ADB automatically verifies access and completes setup.
Unfinished setup survives app process recreation. Other root managers can show
their usual request dialog, or be opened manually to allow Iroh ADB.

Recovery restores the TCP listener when missing, with a one-minute retry
cooldown. It is disabled by default, leaves existing address bindings unchanged,
and does not restart a healthy listener. The app shows denied, missing, or
timed-out root access separately from tunnel status, and checks again when
returning to the app. **Turn off recovery** stops the helper without disabling
normal ADB or revoking the root-manager grant. LineageOS's **Rooted debugging**
alone gives root to ADB, not to Android apps, and does not satisfy this requirement.

**Start after reboot** resumes an enabled tunnel through Android Direct Boot.
It does not remove a SIM PIN or unlock credential-encrypted user files. Grant
the app its requested battery-optimization exemption for unattended use.
An explicit Android force-stop remains an intentional stop and requires
opening the app again.

Tap a **Trusted computer** to manage its ADB authorization. Without root, connect
the computer and select **Always allow from this computer** in Android's debugging
prompt. Android stores that authorization across reboots. With optional root,
paste the computer's `~/.android/adbkey.pub` and choose **Approve and remember key**
while its connection request is pending. The app uses Android's authorization
service and verifies both key stores; it never edits `adb_keys` directly.
**Check Android authorization** refreshes the last verified state. **Revoke ADB key**
briefly stops Android debugging before removing that grant, then restores the
previous debugging settings. This prevents late disconnect events from restoring
the revoked key. Other ADB sessions reconnect using their existing grants; internet
tethering stays active. Removing a trusted computer also revokes a key managed here
and requires root for that operation.
Android's own revocation and expiration policy remain effective: stored keys are
never automatically reauthorized. An ADB grant made outside this app can be revoked
in Android Developer options. Only public keys are stored in device-protected app
settings; private keys stay on the computer.

## Run the companion continuously on Linux

For a source installation, install the supplied user service:

```sh
install -Dm644 contrib/iroh-adb.service ~/.config/systemd/user/iroh-adb.service
```

The AUR package already installs the user service. For either installation,
create its configuration directory:

```sh
mkdir -p ~/.config/iroh-adb
```

Create `~/.config/iroh-adb/client.env` with your public phone ID and options:

```ini
IROH_DEVICE_ID=PHONE_DEVICE_ID
IROH_ADB_OPTIONS="--usb-serial PHONE_USB_SERIAL"
```

Omit the USB option if this host is remote. Add `--adb-server-port PORT` if you
use a separate ADB server. The source-installed service includes the usual
Android SDK location in `PATH`; adjust it if your `adb` is installed elsewhere.
The AUR service uses the packaged `/usr/bin/adb`. Then run:

```sh
systemctl --user daemon-reload
systemctl --user enable --now iroh-adb.service
journalctl --user -u iroh-adb.service
```

The service restarts the companion if it exits. User services start at login;
enable user lingering separately if this host must recover before login.

## Network recovery

The Kotlin service watches Android's default network, link properties, and
network capabilities, and debounces these events into Iroh's
`Endpoint::network_change()`. It does not pin the process to a Wi-Fi network
or recreate its identity on handoff. Iroh provides encrypted direct paths and
relay fallback. The notification distinguishes missing network, missing ADB,
and relay connectivity.

The foreground service holds a partial wake lock while enabled, restarts via
`START_STICKY` after ordinary process loss, and uses device-protected state for
locked boot. It supervises endpoint startup and the optional root ADB helper.
The desktop checks ADB every five seconds, clears its own stale offline
transport, and allows each connection attempt up to 30 seconds before retrying.
It leaves unauthorized connections waiting for Android's confirmation and
does not disconnect unrelated ADB devices. An active shell may survive a short handoff; a long outage or
phone reboot can end it. New ADB transports are recreated automatically when
the phone and its ADB listener return.

The service remains reachable through any network that permits Iroh's direct
or relay traffic. When the phone has no usable network, remote recovery is
impossible: tethering and modem recovery must run locally on the phone. This
application includes an optional phone-side modem service for that recovery.

## Modem: Ethernet and hotspot

Open **Modem → Modem access** to choose how tethering is controlled. The Iroh
ADB tunnel does not require root, and modem access does not enable automatic
ADB recovery.

- **Android settings** is the default. Configure and enable tethering in the
  phone's own settings; Iroh ADB does not request privileged access or change
  the phone's radios. This works with the ROM's own tethering features on any
  supported Android version.
- **Shizuku** provides automatic modem control without rooting the phone on
  Android 16 or later. Install and start [Shizuku](https://shizuku.rikka.app/guide/setup/),
  select it in Modem access, and tap **Allow Shizuku access**. It can start
  through Wireless debugging or an authorized ADB computer. Non-root Shizuku
  needs starting again after each reboot; the app shows missing access and
  retries when it returns. OEM restrictions on shell commands may limit features.
- **Root** is optional, using a compatible `su` manager. It supports unattended
  modem recovery after reboot. The app requests and verifies access from its
  setup screen. Magisk-specific instructions appear only when it is detected.

Choose **Use this method** after preparing access. An active modem can switch
between authorized Shizuku and root without stopping tethering. Switch off
managed Ethernet and Hotspot before returning to manual control. A failure in
Shizuku never silently falls back to root. Existing modem installations retain
their selected hotspot settings and previous root/cellular recovery behavior.

For automatic control, enable **Ethernet**, **Hotspot**, or both. Android reports
the tethered interface types; there is no hardcoded adapter name, phone model,
router address, country, or trusted-computer identity. Ethernet waits for an
adapter to return. Hotspot stays on without clients. Both can coexist where
supported by the phone. Android supplies DHCP, DNS, and routing.

Hotspot settings include an editable network name, saved WPA2 password,
Automatic/2.4/5 GHz band selection, and Automatic or a supported fixed channel.
The password is generated once for a new configuration and retained across
service restarts and reboots unless you change it.
New configurations default to automatic band and channel selection. The channel
list comes from Android, including its country/driver restrictions. If the list
is unavailable, enable Hotspot once and reopen settings. Saved selections are
reapplied during recovery and service startup. Unsupported channels are rejected
before stopping an existing hotspot when Android's channel list is available.
The app reports the actual channel, channel width, Wi-Fi standard, and client
count, including a mismatch if Android selects a different channel. Driver
channel selection is restricted to the requested channel where supported,
retaining automatic bandwidth selection. Fixed channels are also stored as
explicit Android channels, preventing automatic band selection from adding a
2.4 GHz fallback to a saved 5 GHz channel. Changing settings while enabled
restarts only the hotspot. The connection QR code uses the saved credentials;
manual mode directs users to Android's settings rather than displaying an
unapplied configuration.

Android selects the tethering upstream. **Modem access** offers independent,
saved options to disconnect client Wi-Fi, enable mobile data, and retry failed
mobile data. All three default off on new installations, allowing Wi-Fi
upstreams on phones that support concurrent Wi-Fi client and hotspot use.
Turning an option off stops enforcement without reversing previous changes.
Do not connect the phone back to its own downstream network.

The foreground service checks enabled outputs every 15 seconds and uses
separate one-minute retry cooldowns. If mobile-data retries are enabled, it
briefly restarts mobile data after two minutes without validated internet,
with at least five minutes between attempts. It does not reset mobile data
while another validated tethering upstream works. Retries can interrupt active
sessions. Coverage, carrier policy, and hardware still determine availability.
The app never reboots the phone. Turning off one output leaves the other and
Iroh running.

**Modem access → Disable Ethernet GRO** is an optional workaround for kernel
crashes while forwarding aggregated Ethernet packets. It defaults off and is
available only with root modem access; manual tethering, Shizuku, and the Iroh
tunnel remain usable without root. The phone must provide `ethtool`. The service
disables only receive aggregation on Android-reported tethered Ethernet
interfaces and verifies the result. It checks again every 15 seconds, reapplies
after adapter reconnects, and resumes before unlock after reboot when automatic
Ethernet recovery and **Start after reboot** are enabled. Failures appear in
Modem access without stopping normal tethering recovery. This can increase CPU
use and does not address every cause of connection loss. Disabling the option
or switching away from root stops enforcement; reconnecting the adapter or
rebooting restores its driver default.

**Modem access → Recover USB dock after reboot** is a separate, opt-in root
workaround for USB-C docks that remain in charging/device mode after boot. With
automatic Ethernet recovery enabled, it waits at least 30 seconds after boot,
checks that no USB peripherals are already enumerated and that the phone has no
active USB data connection to a computer, then requests the USB host data role.
It leaves the power role alone. On phones with a USB PD controller it waits
for an explicit contract with a data-capable power supply. It also waits through
brief Ethernet interruptions and pending charging recovery.

This can interrupt USB data. The service attempts one role change per boot.
Toggle the option off and on to retry. Enable **Start after reboot** for
unattended recovery. Manual and Shizuku modes never run this workaround.

**Modem access → Recover USB dock charging** is off by default. With root
and automatic Ethernet or Hotspot recovery enabled, the service watches for
at least two minutes of discharge below 55%. The level must also fall during
that interval, except at 1%. Recovery depends on which way power is flowing.

- If the phone is supplying power to the dock, it requests a power role swap
  that keeps USB data connected. If the dock refuses and the phone is still
  supplying power, the service rechecks the battery and port, then reconnects
  USB in the receiving role. It restores automatic negotiation after two seconds,
  with an independent eight-second fallback if the helper is interrupted.
- If the phone is already receiving power, it requests a USB Power Delivery
  hard reset. Some controllers report charging while the battery drains.
  In that case the service also requires falling stored charge and a live
  USB input limit of 100 mA or less.

The reconnect and hard reset can briefly interrupt Ethernet and other USB
devices. Attempts are at least 15 minutes apart. Modem access shows the latest
action and whether charging resumed within two minutes. When the battery
charge counter is available, it must increase to confirm recovery.

Recovery requires one compatible `/sys/class/usbpd` controller and the USB host
data role. Power role changes also require a matching dual-role USB-C port and
a connected PD partner or a USB hub with an Ethernet adapter. Missing controls,
suspended charging, moisture, an unhealthy battery or a battery temperature
outside 10–40 °C prevent a reset. The app leaves charge limits and thermal
protection in place.
It cannot restore lost mains power or run while Android is off. On devices
that implement [off-mode charging](https://source.android.com/docs/core/architecture/bootloader/fastbootd#off-mode-charging),
booting when power returns is a separate bootloader setting that requires
direct fastboot access.

**Start after reboot** resumes enabled services using device-protected settings.
Non-root Shizuku must be restarted separately. Package updates resume enabled
services regardless of the boot option. Keep the battery-optimization exemption
enabled for unattended use. Android force-stop requires opening the app again.
The battery card reports charge and temperature; charging limits remain under
Android/OEM control and are not tied to a particular phone or percentage.

For a wired router uplink, connect the Ethernet adapter to the router's WAN port
and use a powered USB-C dock if the phone supports charging while hosting USB.
For a wireless uplink, configure the router as a client of the phone's hotspot.
Neither a particular dock nor a particular router is required.

The bounded helper calls Android's tethering and Wi-Fi APIs from the installed
APK. Shizuku exposes only the app's fixed modem actions, restricted to its UID.
Hotspot credentials pass through Binder and standard input, never shell arguments.
No Magisk module, routing rules, or firewall edits are installed. Automatic
modem control currently requires Android 16; older phones retain non-root Iroh
ADB and Android's manual tethering controls.

## Access control

Only explicitly trusted Iroh peer identities can reach the phone's local ADB
socket. An empty list fails closed. Revoking a computer restarts the server,
closing existing tunnels. ADB's own host authorization remains enabled.
The desktop companion listens on loopback only; the phone keeps its normal
network ADB listener available. Iroh's trusted-peer list governs the Iroh path,
while direct network ADB continues to use Android's host authorization.
The protocol does not expose a general
TCP proxy or accept a client-selected destination.

The phone bounds connection setup to resist resource exhaustion:

- QUIC Retry before TLS work; at most 8 simultaneous handshakes, each with a
  10-second deadline. Incoming attempts share a burst of 40 and refill at
  20 per second, including Retry exchanges. Excess attempts are dropped.
- At most 16 admitted connections in total and 4 per trusted identity,
  including incomplete tunnel setup. Each trusted identity also has a burst
  of 8 new connections, refilling at one per second. Unknown identities never
  get a per-peer allocation or reach ADB.
- A 15-second deadline for stream, header, backend connection, and probe
  completion. Closed connections release their slots even if ADB is silent.
- One bidirectional stream per connection, no unidirectional streams or
  datagrams, and 4 MiB send and receive windows per connection. ADB multiplexes
  shells, file transfers, and scrcpy over its transport as usual.

These limits apply to new connections; active tunnels have no application
idle deadline. Per-computer limits use authenticated identities, not IP
addresses, so network handoffs and shared carrier addresses do not trigger IP
bans. The companion bounds its local tasks and shares retry backoff across
ADB reconnect attempts: 1, 2, 4, 8, 16, then 30 seconds, resetting after a
successful tunnel setup. An untrusted-computer rejection waits 30 seconds
immediately. Retry messages are emitted only when a network attempt fails.

This is application resource protection, not a guarantee of availability
during a distributed attack. An attacker can still saturate the internet
connection or consume shared admission capacity. Direct network ADB is
outside these Iroh limits and retains Android's own authentication.

## Build and test

Use Flutter 3.47.5, JDK 17, Rust, `cargo-ndk`, the Android ARM64 Rust target,
and Android NDK 30.0.16248370. The Gradle build runs the native build script.

```sh
flutter pub get
scripts/build-apk.sh
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
cargo fmt --all --check
flutter analyze
flutter test
(cd android && ./gradlew :app:testDebugUnitTest -Ptarget-platform=android-arm64)
shellcheck scripts/*.sh
```

For an x86_64 Android build, set `IROH_ADB_ABIS=x86_64` and select
`--target-platform android-x64`. Native artifacts and APKs are not committed.
Debug, profile, and locally signed development APKs install as **Iroh ADB Dev**
(`io.github.futpib.iroh_adb.dev`). Only release builds with `KEYSTORE_PATH` set
use **Iroh ADB** (`io.github.futpib.iroh_adb`), the GitHub release package.
The two apps have independent device IDs, trusted computers, and remote access
controls. Stopping one leaves the other running. An older development install
using the unsuffixed package keeps its existing data and signing requirements.
The new development app starts with a fresh identity.

The APK build script uses the same automatic version calculation as CI and
Iroh SSH Android's `YY.MM.DD.HH.MM+code` format (UTC). It reads published release
tags from GitHub with `curl`/`jq` and passes the date and next release code to Flutter. No version
file needs bumping: `pubspec.yaml` is only a fixed bootstrap floor. Repeated
local builds between releases use the same candidate code; `adb install -r`
can replace them. Release codes advance after publication. Set `FLUTTER` to a
Flutter executable if it is not on PATH. Forks can set `IROH_ADB_RELEASE_REPOSITORY`
to their own `owner/repository` (CI also recognizes `GITHUB_REPOSITORY`). Extra arguments are passed to
`flutter build apk`.

Transport tests cover a real loopback Iroh connection, a 1 MiB payload,
half-close delivery, and rejection of an untrusted identity before TCP access.
They also exercise connection limits, stalled setup expiry, slot reclamation,
continued service to another trusted computer, and shared reconnect backoff.
To check the installed phone's admission limit with an already trusted identity:

```sh
IROH_ADB_TEST_PHONE=PHONE_DEVICE_ID \
IROH_ADB_TEST_STATE="$HOME/.config/iroh-adb" \
cargo test --test phone -- --ignored
```

This briefly occupies that computer's setup slots, closes only its test
connections, then verifies a new probe without restarting the app or phone.
UI tests check that access cannot start without a peer and malformed IDs
cannot be saved. These tests do not establish physical phone handoff or reboot
behavior; those require testing the installed app on the target phone.

## Publishing Android releases

Like `iroh-ssh-android`, **Actions → Build APK → Run workflow** on `master`
publishes a dated GitHub release for Obtainium. It runs the Rust and Flutter
checks, builds one APK containing both supported architectures, and uploads
`app-release.apk` and `SHA256SUMS`. Each release's Android version code exceeds
both the version in `pubspec.yaml` and all existing release-tag build numbers.

Configure one repository Actions secret before the first run:

- `KEYSTORE_BASE64`: the base64-encoded release keystore.

The signing configuration defaults to keystore/key password `android` and
alias `release`, matching `iroh-ssh-android`. No other destination secrets are
needed.

To reuse the signing key from `futpib/iroh-ssh-android`:

1. Create a short-lived fine-grained GitHub personal access token owned by
   `futpib`, limited to the `iroh-adb` repository, with repository **Secrets:
   Read and write** permission.
2. In `iroh-ssh-android` under **Settings → Secrets and variables → Actions**,
   save it as `IROH_ADB_SECRETS_TOKEN`. Enter the token directly in GitHub.
3. In that source repository, run **Actions → Copy signing credentials to
   iroh-adb → Run workflow** on `master`. The action copies `KEYSTORE_BASE64`
   directly into the destination's encrypted secret storage.
   It does not print the keystore or upload it as an artifact.
4. Confirm the copy run succeeded and `KEYSTORE_BASE64` appears in
   `iroh-adb`, then delete `IROH_ADB_SECRETS_TOKEN` from the source repository
   and revoke the temporary token.
5. Run **Build APK** on `iroh-adb`'s `master`. The workflow verifies the APK's
   signature and both native architectures, retains the APK and checksum as
   a workflow artifact, and publishes them as a GitHub release.

GitHub's secret API exposes metadata, not stored values, so the copy runs in
the source repository where Actions can access the existing keystore. The
default `GITHUB_TOKEN` cannot write another repository's secrets; the temporary
token needs only destination-secret access, not source-code write access.

Keep the same signing key for all releases so Android can install updates.
The workflow refuses to publish without `KEYSTORE_BASE64`. For a local signed
build, supply `KEYSTORE_PATH`; optionally override `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, and `KEY_PASSWORD` in the build environment. The key password
defaults to the keystore password. An existing development install can
only be updated in place by an APK signed with its original key; changing keys
requires reinstalling and setting up the app again.

## References

- [Iroh](https://github.com/n0-computer/iroh)
- [Android Direct Boot](https://developer.android.com/privacy-and-security/direct-boot)
- [ADB listener configuration](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/daemon/main.cpp)

Licensed under GPL-3.0-or-later. See `LICENSE` and `NOTICE`.
