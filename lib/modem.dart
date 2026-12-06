import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:qr_flutter/qr_flutter.dart';

import 'control.dart';
import 'modem_access.dart';
import 'root_setup.dart';
import 'ui.dart';

String sharingSummary(Map data, String mode) {
  final hotspot = mode == 'hotspot';
  if (data['enabled'] != true) {
    return hotspot
        ? 'Share internet over Wi-Fi'
        : 'Share internet through an Ethernet adapter';
  }
  return switch (data['state']) {
    'sharing' =>
      hotspot
          ? 'Sharing internet over Wi-Fi'
          : 'Sharing internet over Ethernet',
    'waiting_dock' => 'Waiting for a USB-C Ethernet adapter',
    'waiting_mobile' => 'Waiting for mobile internet · retrying automatically',
    'waiting_internet' => 'Waiting for an internet upstream',
    'error' => 'Recovery needs attention',
    _ => hotspot ? 'Restoring hotspot…' : 'Restoring Ethernet tethering…',
  };
}

String modemSummary(Map data) {
  final modes = [
    if ((data['ethernet'] as Map?)?['enabled'] == true) 'Ethernet',
    if ((data['hotspot'] as Map?)?['enabled'] == true) 'Hotspot',
  ];
  return modes.isEmpty
      ? 'Share internet over Ethernet or Wi-Fi'
      : '${modes.join(' + ')} · automatic recovery enabled';
}

String wifiQrPayload(String ssid, String password) {
  String escape(String value) =>
      value.replaceAllMapped(RegExp(r'[\\;,:\"]'), (match) => '\\${match[0]}');
  return 'WIFI:T:WPA;S:${escape(ssid)};P:${escape(password)};;';
}

String? hotspotNameError(String? value) =>
    value == null || value.trim().isEmpty || utf8.encode(value).length > 32
    ? 'Use 1–32 UTF-8 bytes for the name'
    : null;

String? hotspotPasswordError(String? value) =>
    value == null || !RegExp(r'^[\x20-\x7e]{8,63}$').hasMatch(value)
    ? 'Use 8–63 printable ASCII characters'
    : null;

int hotspotChannel(int frequency) {
  if (frequency == 2484) return 14;
  if (frequency >= 2412 && frequency <= 2472) return (frequency - 2407) ~/ 5;
  if (frequency >= 5160 && frequency <= 5885) return (frequency - 5000) ~/ 5;
  return 0;
}

class ModemPage extends StatefulWidget {
  const ModemPage({super.key, required this.initialState});
  final Map<String, dynamic> initialState;
  @override
  State<ModemPage> createState() => _ModemPageState();
}

class _ModemPageState extends State<ModemPage> with WidgetsBindingObserver {
  final control = Control();
  late Map<String, dynamic> data = widget.initialState;
  Timer? timer;
  bool busy = false;
  bool polling = false;
  String? error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    refresh();
    timer = Timer.periodic(const Duration(seconds: 3), (_) => refresh());
  }

  @override
  void dispose() {
    timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) refresh();
  }

  Future<void> refresh() async {
    if (busy || polling) return;
    polling = true;
    try {
      final value = await control.snapshot();
      if (mounted && !busy) setState(() => data = value);
    } catch (failure) {
      if (mounted) setState(() => error = failure.toString());
    } finally {
      polling = false;
    }
  }

  Future<void> perform(Future<Map<String, dynamic>> Function() action) async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      final value = await action();
      if (mounted) setState(() => data = value);
    } catch (failure) {
      if (mounted) {
        setState(
          () => error = failure is PlatformException
              ? failure.message
              : failure.toString(),
        );
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> toggle(String mode, bool enabled) => perform(() async {
    final access = (data['modem'] as Map?)?['access'] ?? 'manual';
    if (enabled &&
        (access == 'manual' ||
            (access == 'shizuku' &&
                ((data['modem'] as Map?)?['shizuku'] as Map?)?['granted'] !=
                    true))) {
      await openAccess();
      return control.snapshot();
    }
    if (enabled &&
        access == 'root' &&
        (data['rootAccess'] as Map?)?['status'] != 'granted') {
      await Navigator.push<void>(
        context,
        MaterialPageRoute(
          builder: (_) => RootSetupPage(initialState: data, adbRecovery: false),
        ),
      );
      final value = await control.snapshot();
      if (!mounted || (value['rootAccess'] as Map?)?['status'] != 'granted') {
        return value;
      }
    }
    return control.setModem(mode, enabled);
  });

  Future<void> openAccess() async {
    await Navigator.push<void>(
      context,
      MaterialPageRoute(builder: (_) => ModemAccessPage(initialState: data)),
    );
    await refresh();
  }

  Future<void> editHotspot() async {
    if ((data['hotspot'] as Map?)?['supported'] == true) {
      await perform(control.refreshHotspot);
      if (!mounted) return;
    }
    final hotspot = data['hotspot'] as Map? ?? {};
    final name = TextEditingController(
      text: hotspot['ssid'] as String? ?? 'Iroh Modem',
    );
    final password = TextEditingController(
      text: hotspot['password'] as String? ?? '',
    );
    var band = hotspot['band'] as String? ?? 'auto';
    var channel = (hotspot['channel'] as num?)?.toInt() ?? 0;
    List<int> channels() =>
        ((hotspot['channels'] as Map?)?[band] as List? ?? [])
            .whereType<num>()
            .map((value) => value.toInt())
            .where((value) => value > 0)
            .toSet()
            .toList()
          ..sort();
    var reveal = false;
    final form = GlobalKey<FormState>();
    final value = await showDialog<Map<String, dynamic>>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, setDialogState) => AlertDialog(
          title: const Text('Hotspot settings'),
          content: SingleChildScrollView(
            child: Form(
              key: form,
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  TextFormField(
                    controller: name,
                    decoration: const InputDecoration(
                      labelText: 'Network name',
                    ),
                    validator: hotspotNameError,
                  ),
                  const SizedBox(height: 16),
                  TextFormField(
                    controller: password,
                    obscureText: !reveal,
                    enableSuggestions: false,
                    autocorrect: false,
                    decoration: InputDecoration(
                      labelText: 'Password',
                      suffixIcon: IconButton(
                        tooltip: reveal ? 'Hide password' : 'Show password',
                        onPressed: () => setDialogState(() => reveal = !reveal),
                        icon: Icon(
                          reveal ? Icons.visibility_off : Icons.visibility,
                        ),
                      ),
                    ),
                    validator: hotspotPasswordError,
                  ),
                  const SizedBox(height: 16),
                  DropdownButtonFormField<String>(
                    initialValue: band,
                    decoration: const InputDecoration(labelText: 'Wi-Fi band'),
                    items: const [
                      DropdownMenuItem(
                        value: '5',
                        child: Text('5 GHz · faster nearby'),
                      ),
                      DropdownMenuItem(
                        value: 'auto',
                        child: Text('Automatic · 2.4 or 5 GHz'),
                      ),
                      DropdownMenuItem(
                        value: '2.4',
                        child: Text('2.4 GHz · longer range'),
                      ),
                    ],
                    onChanged: (value) => setDialogState(() {
                      band = value ?? 'auto';
                      channel = 0;
                    }),
                  ),
                  const SizedBox(height: 16),
                  DropdownButtonFormField<int>(
                    key: ValueKey('hotspot-channel-$band'),
                    initialValue: channel,
                    isExpanded: true,
                    decoration: const InputDecoration(labelText: 'Channel'),
                    items: [
                      const DropdownMenuItem(
                        value: 0,
                        child: Text('Automatic'),
                      ),
                      for (final value in channels())
                        DropdownMenuItem(
                          value: value,
                          child: Text('Channel $value'),
                        ),
                      if (channel != 0 && !channels().contains(channel))
                        DropdownMenuItem(
                          value: channel,
                          enabled: false,
                          child: Text('Channel $channel · unavailable'),
                        ),
                    ],
                    onChanged: band == 'auto'
                        ? null
                        : (value) => setDialogState(() => channel = value ?? 0),
                    validator: (value) =>
                        value != 0 && !channels().contains(value)
                        ? 'Choose Automatic or an available channel'
                        : null,
                  ),
                  const SizedBox(height: 8),
                  Text(
                    band == 'auto'
                        ? 'Choose a Wi-Fi band to select a fixed channel.'
                        : channels().isEmpty
                        ? 'Enable Hotspot once, then reopen settings to discover this phone’s available channels.'
                        : 'Available channels come from Android. A fixed channel helps routers reconnect to this hotspot.',
                  ),
                  const SizedBox(height: 16),
                  const Text(
                    'WPA2 password protection. The hotspot stays on when no devices are connected.',
                  ),
                  if (hotspot['enabled'] == true) ...[
                    const SizedBox(height: 12),
                    const Text(
                      'Saving restarts the hotspot. Connected devices will need to reconnect.',
                    ),
                  ],
                ],
              ),
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('Cancel'),
            ),
            FilledButton(
              onPressed: () {
                if (form.currentState!.validate()) {
                  Navigator.pop(context, {
                    'ssid': name.text,
                    'password': password.text,
                    'band': band,
                    'channel': channel,
                  });
                }
              },
              child: const Text('Save'),
            ),
          ],
        ),
      ),
    );
    // Wait for the dialog route to finish using its text controllers.
    await Future<void>.delayed(const Duration(milliseconds: 300));
    name.dispose();
    password.dispose();
    if (value != null && mounted) {
      await perform(() => control.saveHotspot(value));
    }
  }

  void shareHotspot() {
    final hotspot = data['hotspot'] as Map;
    showDialog<void>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Connect to hotspot'),
        content: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              SizedBox(
                width: 240,
                height: 240,
                child: QrImageView(
                  data: wifiQrPayload(hotspot['ssid'], hotspot['password']),
                  backgroundColor: Colors.white,
                  padding: const EdgeInsets.all(16),
                ),
              ),
              const SizedBox(height: 16),
              SelectableText(hotspot['ssid']),
              const SizedBox(height: 8),
              SelectableText(hotspot['password'], style: mono),
              if (hotspot['enabled'] != true)
                const Padding(
                  padding: EdgeInsets.only(top: 12),
                  child: Text('Enable Hotspot to connect.'),
                ),
            ],
          ),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context),
            child: const Text('Done'),
          ),
        ],
      ),
    );
  }

  Widget sharingCard(String mode, String title, IconData icon) {
    final output = data[mode] as Map? ?? {};
    final manual = (data['modem'] as Map?)?['access'] == 'manual';
    return Card(
      child: Column(
        children: [
          if (manual)
            ListTile(
              leading: Icon(icon),
              title: Text(title),
              subtitle: const Text('Open Android tethering settings'),
              trailing: const Icon(Icons.open_in_new),
              onTap: busy
                  ? null
                  : () => perform(() async {
                      await control.tetheringSettings();
                      return control.snapshot();
                    }),
            )
          else
            SwitchListTile(
              secondary: Icon(icon),
              title: Text(title),
              subtitle: Text(sharingSummary(output, mode)),
              value: output['enabled'] == true,
              onChanged: busy || output['supported'] != true
                  ? null
                  : (value) => toggle(mode, value),
            ),
          if ((output['error'] as String? ?? '').isNotEmpty)
            Padding(
              padding: const EdgeInsets.fromLTRB(20, 0, 20, 16),
              child: Text(
                output['error'],
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final hotspot = data['hotspot'] as Map? ?? {};
    final modem = data['modem'] as Map? ?? {};
    final automatic =
        hotspot['supported'] == true &&
        (modem['access'] == 'root' || modem['access'] == 'shizuku');
    final active =
        (data['ethernet'] as Map?)?['enabled'] == true ||
        hotspot['enabled'] == true;
    final frequency = (hotspot['frequency'] as num?)?.toInt() ?? 0;
    final actualChannel = hotspotChannel(frequency);
    final channelWidth = (hotspot['channelWidth'] as num?)?.toInt() ?? 0;
    final requestedChannel = (hotspot['channel'] as num?)?.toInt() ?? 0;
    final bandLabel = switch (hotspot['band']) {
      '2.4' => '2.4 GHz',
      'auto' => 'Automatic band',
      _ => '5 GHz',
    };
    final standard = switch (hotspot['wifiStandard']) {
      4 => 'Wi-Fi 4',
      5 => 'Wi-Fi 5',
      6 => 'Wi-Fi 6',
      8 => 'Wi-Fi 7',
      _ => 'Wi-Fi',
    };
    return Scaffold(
      appBar: AppBar(title: const Text('Modem')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
        children: [
          const Text(
            'Share this phone’s internet with other devices. Enable Ethernet, Hotspot, or both.',
          ),
          const SizedBox(height: 16),
          sharingCard('ethernet', 'Ethernet', Icons.settings_ethernet),
          sharingCard('hotspot', 'Hotspot', Icons.wifi_tethering),
          Card(
            child: ListTile(
              title: const Text('Modem access'),
              subtitle: Text(modemAccessLabel(data)),
              trailing: const Icon(Icons.chevron_right),
              onTap: busy ? null : openAccess,
            ),
          ),
          if (busy) const LinearProgressIndicator(),
          if ((data['ethernet'] as Map?)?['supported'] != true)
            const Text(
              'Automatic modem recovery requires Android 16 or later with Shizuku or root. Manual tethering is available in Android settings.',
            ),
          if (error != null)
            Padding(
              padding: const EdgeInsets.all(12),
              child: Text(
                error!,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            ),
          if (!automatic)
            TextButton(
              onPressed: control.tetheringSettings,
              child: const Text('Configure hotspot in Android settings'),
            ),
          if (automatic) const SectionHeading('Hotspot connection'),
          if (automatic)
            Card(
              child: Column(
                children: [
                  ListTile(
                    title: Text(hotspot['ssid'] as String? ?? 'Iroh Modem'),
                    subtitle: Text(
                      '$bandLabel · ${requestedChannel == 0 ? 'automatic channel' : 'channel $requestedChannel'} · WPA2',
                    ),
                    trailing: const Icon(Icons.edit_outlined),
                    onTap: busy ? null : editHotspot,
                  ),
                  if (hotspot['enabled'] == true)
                    ListTile(
                      leading: const Icon(Icons.devices),
                      title: Text(
                        hotspot['clients'] == null
                            ? 'Checking connected devices…'
                            : '${hotspot['clients']} connected devices',
                      ),
                      subtitle: Text(
                        hotspot['statusError'] as String? ??
                            (frequency > 0
                                ? '$standard · ${actualChannel == 0 ? '' : 'channel $actualChannel · '}${channelWidth == 0 ? '' : '$channelWidth MHz wide · '}$frequency MHz'
                                : 'Waiting for hotspot radio'),
                      ),
                    ),
                  if (hotspot['enabled'] == true &&
                      requestedChannel != 0 &&
                      actualChannel != 0 &&
                      actualChannel != requestedChannel)
                    Padding(
                      padding: const EdgeInsets.fromLTRB(20, 0, 20, 16),
                      child: Text(
                        'Requested channel $requestedChannel; Android is using channel $actualChannel. Choose another channel or Automatic.',
                        style: TextStyle(
                          color: Theme.of(context).colorScheme.error,
                        ),
                      ),
                    ),
                  ListTile(
                    leading: const Icon(Icons.qr_code),
                    title: const Text('Show connection QR code'),
                    trailing: const Icon(Icons.chevron_right),
                    onTap: busy || hotspot['password'] == null
                        ? null
                        : shareHotspot,
                  ),
                ],
              ),
            ),
          const SectionHeading('Continuous operation'),
          Card(
            child: ListTile(
              leading: const Icon(Icons.cell_tower),
              title: Text(
                !active
                    ? 'Automatic recovery is off'
                    : (modem['upstream'] as String? ?? '').isNotEmpty
                    ? 'Upstream: ${modem['upstream']}'
                    : 'Waiting for an internet upstream',
              ),
              subtitle: Text(
                (modem['error'] as String? ?? '').isNotEmpty ? modem['error'] : 'Android selects the available tethering upstream. Configure mobile-data controls in Modem access.',
              ),
            ),
          ),
          Card(
            child: ListTile(
              leading: Icon(
                modem['powered'] == true ? Icons.power : Icons.battery_std,
              ),
              title: Text(
                'Battery ${modem['battery'] ?? '—'}% · ${modem['temperature'] ?? '—'} °C',
              ),
              subtitle: Text(
                modem['powered'] == true
                    ? 'External power detected'
                    : 'Charging paused or external power unavailable',
              ),
            ),
          ),
          const Padding(
            padding: EdgeInsets.all(16),
            child: Text(
              'Automatic recovery keeps enabled sharing modes available and retries after cable or network interruptions. Mobile-data control and Wi-Fi disconnection are optional. Hotspot stays on without clients. The phone is never rebooted.',
            ),
          ),
          Card(
            child: Column(
              children: [
                SwitchListTile(
                  title: const Text('Start after reboot'),
                  subtitle: const Text(
                    'Resume enabled Iroh and modem services before the first unlock.',
                  ),
                  value: data['boot'] == true,
                  onChanged: busy
                      ? null
                      : (value) => perform(
                          () => control.save({...data, 'boot': value}),
                        ),
                ),
                ListTile(
                  title: const Text('Background operation'),
                  subtitle: Text(
                    data['batteryExempt'] == true
                        ? 'Battery optimization is disabled'
                        : 'Allow continuous operation while the screen is off',
                  ),
                  trailing: const Icon(Icons.chevron_right),
                  onTap: control.batterySettings,
                ),
              ],
            ),
          ),
          const Padding(
            padding: EdgeInsets.all(16),
            child: Text(
              'Connect the dock’s Ethernet port to your router’s WAN port. For a wireless uplink, configure the router to join this phone’s hotspot. Switching off one sharing mode leaves the other running.',
            ),
          ),
          TextButton(
            onPressed: control.tetheringSettings,
            child: const Text('Open Android tethering settings'),
          ),
        ],
      ),
    );
  }
}
