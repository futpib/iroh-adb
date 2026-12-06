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
2. Run `iroh-adb identity` and add that public ID under **Trusted
   computers** in the Android app.
3. Enable network ADB on the phone, then select **Start remote access**.
4. Copy the phone's connection command and run it on the computer:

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

On Android 16 or later, open **Modem** under **Keep available**. Enable
**Ethernet**, **Hotspot**, or both. Automatic recovery requires a root grant to
Iroh ADB; the app opens its root setup screen when access is needed. Android's
own tethering settings remain available for manual use without granting root.

For Ethernet, connect the dock's host USB-C plug to the phone, its power input
to a USB-C PD charger, and Ethernet to the router's WAN port. For hotspot,
connect clients directly or configure a router to join the phone's Wi-Fi as
its internet uplink. Hotspot defaults to 5 GHz with a generated WPA2 password;
its settings offer Automatic and 2.4 GHz for other devices or regions. The
connection QR code includes the network name and password. Changing settings
while enabled restarts only the hotspot. Android chooses the actual Wi-Fi
standard; the app reports its observed frequency, standard, and client count.
Hotspot and Ethernet can coexist where supported by the device.

One foreground service checks both outputs every 15 seconds, restores missing
tethering with separate one-minute retry cooldowns, and waits for disconnected
docks to return. It enables mobile data and disables client Wi-Fi, preventing
the phone from joining its own downstream network. Hotspot idle shutdown is
disabled. Android provides DHCP, DNS, and routing for both outputs.

After two minutes without Android-validated cellular internet while hotspot
is enabled or an enabled Ethernet adapter is attached, one shared watchdog
briefly disables and re-enables mobile data. Further retries are spaced at
least five minutes apart. Recovery can end active data sessions; coverage and
carrier availability still determine whether internet access can return.
Turning off either output leaves the other output and Iroh running. Turning
both off stops modem recovery, leaving mobile data on and client Wi-Fi off.

**Start after reboot** applies to both Iroh and modem recovery. Settings use
device-protected storage; boot receivers resume enabled services when this
option is on. Package updates resume enabled services regardless of that
option. Keep the battery-optimization exemption enabled for unattended use.
Android force-stop requires opening and enabling the app again. The battery
card reports charge and temperature; charging control can pause charging even
with external power connected. The app does not override charging limits.

The bounded root helper invokes Android's tethering and Wi-Fi APIs from the
installed APK. Hotspot credentials pass over standard input, never shell
arguments. It does not install a Magisk module or edit routing/firewall rules.
Automatic mode requires Android 16 for public tethered-interface observation.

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
flutter build apk --debug --target-platform android-arm64
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
cargo fmt --all --check
flutter analyze
flutter test
shellcheck scripts/*.sh
```

For an x86_64 Android build, set `IROH_ADB_ABIS=x86_64` and select
`--target-platform android-x64`. Native artifacts and APKs are not committed.
Local APKs use development signing unless the release signing environment
variables described below are supplied.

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
