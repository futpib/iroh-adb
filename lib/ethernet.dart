import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'control.dart';
import 'root_setup.dart';
import 'ui.dart';

String ethernetSummary(Map data) {
  if (data['enabled'] != true) {
    return 'Share mobile internet through a USB-C dock';
  }
  return switch (data['state']) {
    'sharing' => 'Sharing mobile internet over Ethernet',
    'waiting_dock' => 'Waiting for a USB-C Ethernet adapter',
    'waiting_mobile' => 'Waiting for mobile internet · retrying automatically',
    'error' => 'Recovery needs attention',
    _ => 'Restoring Ethernet tethering…',
  };
}

class EthernetPage extends StatefulWidget {
  const EthernetPage({super.key, required this.initialState});
  final Map<String, dynamic> initialState;
  @override
  State<EthernetPage> createState() => _EthernetPageState();
}

class _EthernetPageState extends State<EthernetPage>
    with WidgetsBindingObserver {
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
      if (mounted) setState(() => data = value);
    } catch (failure) {
      if (mounted) setState(() => error = failure.toString());
    } finally {
      polling = false;
    }
  }

  Future<void> toggle(bool enabled) async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      if (enabled && (data['rootAccess'] as Map?)?['status'] != 'granted') {
        await Navigator.push<void>(
          context,
          MaterialPageRoute(builder: (_) => RootSetupPage(initialState: data)),
        );
        final value = await control.snapshot();
        if (!mounted) return;
        setState(() => data = value);
        if ((value['rootAccess'] as Map?)?['status'] != 'granted') return;
      }
      final value = await control.setEthernet(enabled);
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

  @override
  Widget build(BuildContext context) {
    final modem = data['ethernet'] as Map? ?? {};
    final enabled = modem['enabled'] == true;
    final supported = modem['supported'] == true;
    final message = error ?? (modem['error'] as String?);
    return Scaffold(
      appBar: AppBar(title: const Text('Ethernet modem')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
        children: [
          const Text(
            'Share this phone’s mobile internet through a USB-C Ethernet dock. Connect the dock’s Ethernet port to your router’s WAN/Internet port.',
          ),
          const SizedBox(height: 16),
          Card(
            child: SwitchListTile(
              title: const Text('Keep Ethernet internet available'),
              subtitle: Text(ethernetSummary(modem)),
              value: enabled,
              onChanged: busy || !supported ? null : toggle,
            ),
          ),
          if (busy) const LinearProgressIndicator(),
          if (!supported)
            const Text(
              'Automatic Ethernet recovery requires Android 16 or later and root access. You can enable tethering manually in Android settings.',
            ),
          if (message != null && message.isNotEmpty)
            Card(
              color: Theme.of(context).colorScheme.errorContainer,
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Text(message),
              ),
            ),
          const SectionHeading('Continuous operation'),
          Card(
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text(
                    'While enabled, phone Wi-Fi is turned off and mobile data is enabled. The service restores missing Ethernet tethering and retries when the dock is reconnected.',
                  ),
                  const SizedBox(height: 12),
                  const Text(
                    'After two minutes without working mobile internet, it briefly switches mobile data off and on. Further mobile retries are spaced at least five minutes apart. Active data sessions may disconnect during recovery. The phone is never rebooted.',
                  ),
                  const SizedBox(height: 12),
                  const Text(
                    'Turning this off stops Ethernet tethering. Mobile data stays on and phone Wi-Fi stays off.',
                  ),
                ],
              ),
            ),
          ),
          Card(
            child: ListTile(
              leading: Icon(
                modem['powered'] == true ? Icons.power : Icons.power_off,
              ),
              title: Text(
                modem['powered'] == true
                    ? 'External power connected'
                    : 'Phone is running on battery',
              ),
              subtitle: Text(
                modem['powered'] == true
                    ? 'Battery ${modem['battery']}% · ${modem['temperature']} °C'
                    : 'Connect a USB-C PD charger to the dock’s power input. Battery ${modem['battery']}% · ${modem['temperature']} °C',
              ),
            ),
          ),
          Card(
            child: Column(
              children: [
                SwitchListTile(
                  title: const Text('Start after reboot'),
                  subtitle: const Text(
                    'Resume enabled Iroh and Ethernet services before the first unlock.',
                  ),
                  value: data['boot'] == true,
                  onChanged: busy
                      ? null
                      : (value) async {
                          try {
                            final updated = await control.save({
                              ...data,
                              'boot': value,
                            });
                            if (mounted) setState(() => data = updated);
                          } catch (failure) {
                            if (mounted) {
                              setState(() => error = failure.toString());
                            }
                          }
                        },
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
          TextButton(
            onPressed: control.tetheringSettings,
            child: const Text('Open Android tethering settings'),
          ),
        ],
      ),
    );
  }
}
