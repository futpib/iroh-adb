import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'control.dart';
import 'root_setup.dart';
import 'ui.dart';

String modemAccessLabel(Map data) =>
    switch ((data['modem'] as Map?)?['access']) {
      'root' => 'Root · optional',
      'shizuku' =>
        (((data['modem'] as Map?)?['shizuku'] as Map?)?['granted'] == true)
            ? 'Shizuku · no root required'
            : 'Shizuku · start or allow access',
      _ => 'Android settings · no root required',
    };

class ModemAccessPage extends StatefulWidget {
  const ModemAccessPage({super.key, required this.initialState});
  final Map<String, dynamic> initialState;
  @override
  State<ModemAccessPage> createState() => _ModemAccessPageState();
}

class _ModemAccessPageState extends State<ModemAccessPage>
    with WidgetsBindingObserver {
  final control = Control();
  late Map<String, dynamic> data = widget.initialState;
  String? selection;
  Timer? timer;
  bool busy = false;
  bool polling = false;
  String? error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    timer = Timer.periodic(const Duration(seconds: 2), (_) => refresh());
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

  Future<void> perform(Future<void> Function() action) async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await action();
    } catch (failure) {
      if (mounted) {
        setState(
          () => error = failure is PlatformException
              ? failure.message
              : failure.toString(),
        );
      }
    } finally {
      if (mounted) {
        setState(() => busy = false);
        await refresh();
      }
    }
  }

  Future<void> save(String key, Object value) => perform(() async {
    data = await control.saveModemOptions({
      ...?data['modem'] as Map<String, dynamic>?,
      key: value,
      if (key == 'access' && value != 'root') 'disableEthernetGro': false,
      if (key == 'access' && value != 'root') 'recoverUsbDock': false,
      if (key == 'access' && value != 'root') 'recoverCharging': false,
    });
  });

  @override
  Widget build(BuildContext context) {
    final modem = data['modem'] as Map? ?? {};
    final current = modem['access'] as String? ?? 'manual';
    final access = selection ?? current;
    final shizuku = modem['shizuku'] as Map? ?? {};
    final chargingStatus = modem['chargingStatus'] as String? ?? '';
    final chargingEvent = modem['chargingEvent'] as String? ?? '';
    bool canToggleRootOption(String key) =>
        !busy &&
        current == 'root' &&
        access == current &&
        ((data['rootAccess'] as Map?)?['status'] == 'granted' ||
            modem[key] == true);
    return Scaffold(
      appBar: AppBar(title: const Text('Modem access')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
        children: [
          const Text(
            'Remote ADB works without root. Choose how to control tethering; permissions apply only to the features you enable.',
          ),
          const SizedBox(height: 20),
          DropdownButtonFormField<String>(
            initialValue: access,
            key: ValueKey(access),
            isExpanded: true,
            decoration: const InputDecoration(labelText: 'Control method'),
            items: const [
              DropdownMenuItem(
                value: 'manual',
                child: Text('Android settings · manual'),
              ),
              DropdownMenuItem(
                value: 'shizuku',
                child: Text('Shizuku · no root required'),
              ),
              DropdownMenuItem(value: 'root', child: Text('Root · optional')),
            ],
            onChanged: busy
                ? null
                : (value) {
                    if (value != null) setState(() => selection = value);
                  },
          ),
          if (busy) const LinearProgressIndicator(),
          if (error != null)
            Padding(
              padding: const EdgeInsets.all(12),
              child: Text(
                error!,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            ),
          const SizedBox(height: 16),
          if (access == 'manual') ...[
            const Text(
              'Enable tethering and choose hotspot settings in Android. Iroh ADB does not change Wi-Fi or mobile data in this mode. Automatic modem recovery needs Shizuku or root on Android 16 or later.',
            ),
            TextButton(
              onPressed: () => perform(control.tetheringSettings),
              child: const Text('Open Android tethering settings'),
            ),
          ],
          if (access == 'shizuku') ...[
            Text(
              shizuku['granted'] == true
                  ? 'Access granted · ${shizuku['uid'] == 2000 ? 'ADB shell (non-root)' : 'Shizuku service'}'
                  : shizuku['running'] == true
                  ? 'Allow Iroh ADB to use Shizuku.'
                  : 'Install and start Shizuku, then return here to allow Iroh ADB.',
            ),
            const SizedBox(height: 12),
            const Text(
              'Shizuku can start through Wireless debugging on Android 11+, or an authorized USB computer. Non-root startup must be repeated after every reboot. Device manufacturers may restrict some commands; failures are shown here without switching to root.',
            ),
            TextButton(
              onPressed: busy ? null : () => perform(control.openShizuku),
              child: Text(
                shizuku['installed'] == true ? 'Open Shizuku' : 'Get Shizuku',
              ),
            ),
            FilledButton(
              onPressed: busy || shizuku['supported'] != true
                  ? null
                  : () => perform(control.requestShizuku),
              child: const Text('Allow Shizuku access'),
            ),
          ],
          if (access == 'root') ...[
            const Text(
              'Use any compatible su root manager. Root can resume modem recovery after reboot without an external helper. Granting modem access does not enable automatic ADB recovery.',
            ),
            FilledButton(
              onPressed: busy
                  ? null
                  : () => perform(() async {
                      await Navigator.push<void>(
                        context,
                        MaterialPageRoute(
                          builder: (_) => RootSetupPage(
                            initialState: data,
                            adbRecovery: false,
                          ),
                        ),
                      );
                    }),
              child: const Text('Set up root access'),
            ),
          ],
          if (access != current)
            FilledButton(
              onPressed: busy ? null : () => save('access', access),
              child: const Text('Use this method'),
            ),
          const SectionHeading('Mobile modem options'),
          const Text(
            'Off by default. Android chooses the tethering upstream. Enabling these options can interrupt this phone’s existing connections.',
          ),
          for (final option in const [
            (
              'disconnectWifi',
              'Disconnect client Wi-Fi',
              'Keep the phone from joining other Wi-Fi networks while sharing. Hotspot stays available.',
            ),
            (
              'enableData',
              'Enable mobile data',
              'Turn mobile data on when modem recovery starts.',
            ),
            (
              'retryData',
              'Retry mobile data',
              'After two minutes without working internet, briefly restart mobile data. Wait at least five minutes between retries.',
            ),
          ])
            SwitchListTile(
              title: Text(option.$2),
              subtitle: Text(option.$3),
              value: modem[option.$1] == true,
              onChanged: busy || current == 'manual' || access != current
                  ? null
                  : (value) => save(option.$1, value),
            ),
          const Padding(
            padding: EdgeInsets.all(16),
            child: Text(
              'Turning these options off stops enforcement. It does not undo previous Wi-Fi or mobile-data changes. The phone is never rebooted.',
            ),
          ),
          const SectionHeading('Dock charging'),
          SwitchListTile(
            title: const Text('Recover USB dock charging'),
            subtitle: const Text(
              'With Ethernet or Hotspot enabled, retry USB Power Delivery if the battery keeps draining below 55%. Requires root and a compatible dock. Can briefly disconnect Ethernet and other USB devices.',
            ),
            value: modem['recoverCharging'] == true,
            onChanged: canToggleRootOption('recoverCharging')
                ? (value) => save('recoverCharging', value)
                : null,
          ),
          if (modem['recoverCharging'] == true)
            Padding(
              padding: const EdgeInsets.all(16),
              child: Text(
                [
                  chargingStatus.isEmpty
                      ? 'Waiting for automatic Ethernet or Hotspot recovery.'
                      : chargingStatus,
                  if (chargingEvent.isNotEmpty) chargingEvent,
                ].join('\n'),
              ),
            ),
          const SectionHeading('Ethernet compatibility'),
          SwitchListTile(
            title: const Text('Recover USB dock after reboot'),
            subtitle: const Text(
              'Optional root workaround for docks that boot into charging-only mode. Tries one USB role reset per boot when no USB devices are detected, then restores automatic negotiation. Can interrupt a USB connection.',
            ),
            value: modem['recoverUsbDock'] == true,
            onChanged: canToggleRootOption('recoverUsbDock')
                ? (value) => save('recoverUsbDock', value)
                : null,
          ),
          if (modem['recoverUsbDock'] == true)
            Padding(
              padding: const EdgeInsets.all(16),
              child: Text(
                (modem['dockError'] as String? ?? '').isNotEmpty
                    ? modem['dockError'] as String
                    : (modem['dockStatus'] as String? ?? '').isNotEmpty
                    ? modem['dockStatus'] as String
                    : 'Waiting for automatic Ethernet recovery. Start after reboot must be enabled for unattended recovery.',
              ),
            ),
          SwitchListTile(
            title: const Text('Disable Ethernet GRO'),
            subtitle: const Text(
              'Optional workaround for Ethernet forwarding crashes on some kernels. Requires root modem access. May increase CPU use.',
            ),
            value: modem['disableEthernetGro'] == true,
            onChanged: canToggleRootOption('disableEthernetGro')
                ? (value) => save('disableEthernetGro', value)
                : null,
          ),
          if (modem['disableEthernetGro'] == true)
            Padding(
              padding: const EdgeInsets.all(16),
              child: Text(
                (modem['groError'] as String? ?? '').isNotEmpty
                    ? modem['groError'] as String
                    : (modem['groInterfaces'] as List? ?? []).isNotEmpty
                    ? 'GRO disabled on ${(modem['groInterfaces'] as List).join(', ')}.'
                    : 'Waiting for automatic Ethernet recovery and a connected adapter.',
              ),
            ),
          const Padding(
            padding: EdgeInsets.all(16),
            child: Text(
              'Reapplied while automatic Ethernet recovery is enabled, including after adapter reconnects and reboots with Start after reboot enabled. Turning this off stops enforcement; reconnect or reboot to restore the adapter’s default. Other modem modes work without root.',
            ),
          ),
        ],
      ),
    );
  }
}
