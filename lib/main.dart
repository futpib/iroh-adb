import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'control.dart';
import 'adb_authorization.dart';
import 'modem.dart';
import 'root_setup.dart';
import 'ui.dart';

void main() => runApp(const IrohAdbApp());

class IrohAdbApp extends StatelessWidget {
  const IrohAdbApp({super.key});
  @override
  Widget build(BuildContext context) => MaterialApp(
    title: 'Iroh ADB',
    debugShowCheckedModeBanner: false,
    theme: appTheme(Brightness.light),
    darkTheme: appTheme(Brightness.dark),
    themeMode: ThemeMode.dark,
    home: const DevicePage(),
  );
}

class DevicePage extends StatefulWidget {
  const DevicePage({super.key});
  @override
  State<DevicePage> createState() => _DevicePageState();
}

class _DevicePageState extends State<DevicePage> with WidgetsBindingObserver {
  final control = Control();
  Map<String, dynamic>? state;
  String? error;
  Timer? timer;
  bool busy = false;
  bool? pendingAccess;
  bool polling = false;
  bool rootPageOpen = false;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    refresh(checkAccess: true);
    timer = Timer.periodic(const Duration(seconds: 3), (_) => refresh());
  }

  @override
  void dispose() {
    timer?.cancel();
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState lifecycle) {
    if (lifecycle == AppLifecycleState.resumed && !rootPageOpen) {
      refresh(checkAccess: true);
    }
  }

  Future<void> refresh({bool checkAccess = false}) async {
    if (polling || busy) return;
    final before = state;
    polling = true;
    try {
      var value = await control.snapshot();
      final access = value['rootAccess'] as Map? ?? {};
      if (checkAccess &&
          (value['root'] == true ||
              access['pending'] == true ||
              ((value['modem'] as Map?)?['access'] == 'root' &&
                  ((value['ethernet'] as Map?)?['enabled'] == true ||
                      (value['hotspot'] as Map?)?['enabled'] == true)))) {
        value = await control.checkRoot();
      }
      if (mounted && !busy && identical(state, before)) {
        setState(() {
          state = value;
        });
      }
    } catch (failure) {
      if (mounted && !busy && identical(state, before)) {
        setState(() {
          error = failure.toString();
        });
      }
    } finally {
      polling = false;
    }
  }

  Future<void> save(Map<String, dynamic> changes) async {
    if (state == null || busy) return;
    setState(() {
      busy = true;
      pendingAccess = changes['enabled'] as bool?;
      error = null;
    });
    try {
      final value = await control.save(changes);
      if (mounted) {
        setState(() {
          state = value;
        });
      }
    } catch (failure) {
      if (mounted) {
        setState(() {
          error = failure is PlatformException
              ? failure.message
              : failure.toString();
        });
      }
    } finally {
      if (mounted) {
        setState(() {
          busy = false;
          pendingAccess = null;
        });
      }
    }
  }

  List<Map<String, dynamic>> get peers => (state?['peers'] as List? ?? [])
      .map((p) => Map<String, dynamic>.from(p))
      .toList();

  Future<void> setupRoot() async {
    rootPageOpen = true;
    await Navigator.push<void>(
      context,
      MaterialPageRoute(builder: (_) => RootSetupPage(initialState: state!)),
    );
    rootPageOpen = false;
    await refresh();
  }

  Future<void> addPeer() async {
    var name = '';
    var id = '';
    final form = GlobalKey<FormState>();
    final value = await showDialog<Map<String, dynamic>>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Trust a computer'),
        content: Form(
          key: form,
          child: SizedBox(
            width: 400,
            child: SingleChildScrollView(
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  const Text('On your computer, run:'),
                  const SizedBox(height: 8),
                  const SelectableText('iroh-adb identity', style: mono),
                  const SizedBox(height: 20),
                  TextFormField(
                    onChanged: (value) => name = value,
                    decoration: const InputDecoration(labelText: 'Name'),
                    validator: (value) => value == null || value.trim().isEmpty
                        ? 'Enter a name'
                        : null,
                  ),
                  const SizedBox(height: 12),
                  TextFormField(
                    onChanged: (value) => id = value,
                    minLines: 2,
                    maxLines: 3,
                    autocorrect: false,
                    decoration: const InputDecoration(labelText: 'Computer ID'),
                    validator: (value) {
                      final key = value?.trim().toLowerCase() ?? '';
                      if (!RegExp(r'^[0-9a-f]{64}$').hasMatch(key)) {
                        return 'Enter the full 64-character ID';
                      }
                      if (peers.any((peer) => peer['id'] == key)) {
                        return 'This computer is already trusted';
                      }
                      return null;
                    },
                  ),
                  const SizedBox(height: 12),
                  const Text(
                    'Only trusted computers can open this tunnel. Android also checks their ADB authorization.',
                  ),
                ],
              ),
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
                  'name': name.trim(),
                  'id': id.trim().toLowerCase(),
                });
              }
            },
            child: const Text('Trust'),
          ),
        ],
      ),
    );
    if (value != null) {
      await save({
        'peers': [...peers, value],
      });
    }
  }

  Future<void> removePeer(Map<String, dynamic> peer) async {
    final approved = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text('Remove ${peer['name']}?'),
        content: Text(
          (state?['adbAuthorizations'] as Map?)?[peer['id']] != null
              ? 'The tunnel closes this computer’s connections. Its managed ADB key is also revoked using root. All ADB sessions briefly disconnect; other computers keep their authorizations and can reconnect.'
              : 'The tunnel closes this computer’s connections and removes its Iroh trust. ADB grants approved separately in Android can be revoked in Developer options.',
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Remove'),
          ),
        ],
      ),
    );
    if (approved == true) {
      final remaining = peers.where((p) => p['id'] != peer['id']).toList();
      await save({'peers': remaining, if (remaining.isEmpty) 'enabled': false});
    }
  }

  Future<void> editPort() async {
    var value = '${state!['port']}';
    final form = GlobalKey<FormState>();
    final port = await showDialog<int>(
      context: context,
      builder: (context) => AlertDialog(
        title: const Text('Phone ADB port'),
        content: Form(
          key: form,
          child: TextFormField(
            initialValue: value,
            onChanged: (text) => value = text,
            keyboardType: TextInputType.number,
            decoration: const InputDecoration(labelText: 'Port'),
            validator: (text) {
              final value = int.tryParse(text ?? '');
              return value == null || value < 1 || value > 65535
                  ? 'Enter a port from 1 to 65535'
                  : null;
            },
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
                Navigator.pop(context, int.parse(value));
              }
            },
            child: const Text('Save'),
          ),
        ],
      ),
    );
    if (port != null) await save({'port': port});
  }

  Future<void> copy(String value) async {
    await Clipboard.setData(ClipboardData(text: value));
    if (mounted) {
      ScaffoldMessenger.of(context)
          .showSnackBar(const SnackBar(content: Text('Copied')));
    }
  }

  @override
  Widget build(BuildContext context) {
    final data = state;
    final enabled = data?['enabled'] == true;
    return Scaffold(
      bottomNavigationBar: data == null
          ? null
          : SafeArea(
              minimum: const EdgeInsets.fromLTRB(20, 8, 20, 12),
              child: FilledButton.icon(
                onPressed: busy || (!enabled && peers.isEmpty)
                    ? null
                    : () => save({'enabled': !enabled}),
                icon: Icon(enabled ? Icons.stop : Icons.play_arrow),
                label: Text(switch (pendingAccess) {
                  false => 'Stopping remote access…',
                  true => 'Starting remote access…',
                  null =>
                    enabled ? 'Stop remote access' : 'Start remote access',
                }),
              ),
            ),
      appBar: AppBar(
        title: Text(data?['appName'] as String? ?? 'Iroh ADB'),
        actions: [
          IconButton(
            onPressed: refresh,
            tooltip: 'Refresh',
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: data == null
          ? Center(
              child: error == null
                  ? const CircularProgressIndicator()
                  : Padding(
                      padding: const EdgeInsets.all(24),
                      child: SelectableText(error!),
                    ),
            )
          : RefreshIndicator(
              onRefresh: refresh,
              child: ListView(
                padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
                children: content(data),
              ),
            ),
    );
  }

  List<Widget> content(Map<String, dynamic> data) {
    final enabled = data['enabled'] == true;
    final running = data['running'] == true;
    final ready = data['adbReady'] == true;
    final connected = data['relayReady'] == true;
    final rootAccess = data['rootAccess'] as Map? ?? {};
    final id = data['deviceId'] as String? ?? '';
    final active = data['active'] as int? ?? 0;
    final activeIds = (data['activePeers'] as List? ?? []).toSet();
    final names = peers
        .where((peer) => activeIds.contains(peer['id']))
        .map((peer) => peer['name'])
        .join(', ');
    final network = data['network'] ?? 'Offline';
    final colors = Theme.of(context).colorScheme;
    final title = switch (pendingAccess) {
      false => 'Stopping remote access…',
      true => 'Starting remote access…',
      null => enabled ? 'Remote access is on' : 'Remote access is off',
    };
    final detail = !enabled
        ? peers.isEmpty
              ? 'Add a trusted computer to get started.'
              : 'This app is closed to remote connections.'
        : active > 0
        ? '$active active ADB ${active == 1 ? 'tunnel' : 'tunnels'} · $network'
        : !running
        ? 'Starting Iroh…'
        : network == 'Offline'
        ? 'Waiting for a network'
        : !ready
        ? 'Waiting for ADB on port ${data['port']}'
        : !connected
        ? 'Connecting to Iroh · $network'
        : 'Ready for trusted computers · $network';
    return [
      Card(
        color: enabled ? colors.tertiaryContainer : null,
        child: Padding(
          padding: const EdgeInsets.all(20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(
                    enabled
                        ? Icons.screen_share_outlined
                        : Icons.stop_screen_share_outlined,
                    size: 28,
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Semantics(
                      liveRegion: true,
                      child: Text(
                        title,
                        style: Theme.of(context).textTheme.titleLarge,
                      ),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              if (pendingAccess == null) ...[
                Text(detail, style: Theme.of(context).textTheme.titleMedium),
                if (enabled && names.isNotEmpty)
                  Text('Connected via Iroh · $names'),
                const SizedBox(height: 8),
              ],
              Text(
                enabled
                    ? 'Trusted computers with ADB approval can control this device. Stop closes this app’s tunnels only.'
                    : 'USB and network ADB have separate controls.',
              ),
              if (enabled && data['notificationsEnabled'] == false) ...[
                const SizedBox(height: 8),
                const Text('Android is hiding the remote access notification.'),
                TextButton(
                  onPressed: () async {
                    try {
                      await control.notificationSettings();
                    } on PlatformException catch (failure) {
                      if (mounted) setState(() => error = failure.message);
                    }
                  },
                  child: const Text('Open notification settings'),
                ),
              ],
            ],
          ),
        ),
      ),
      if (error != null || (data['error'] as String? ?? '').isNotEmpty)
        Card(
          color: Theme.of(context).colorScheme.errorContainer,
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: SelectableText(error ?? data['error'] as String),
          ),
        ),
      if (enabled &&
          !ready &&
          (data['root'] == true || rootAccess['pending'] == true) &&
          [
            'denied',
            'unavailable',
            'timeout',
            'error',
          ].contains(rootAccess['status']))
        Card(
          child: ListTile(
            leading: const Icon(Icons.key_outlined),
            title: const Text('ADB recovery needs attention'),
            subtitle: Text(rootRecoverySummary(data)),
            trailing: const Icon(Icons.chevron_right),
            onTap: busy ? null : setupRoot,
          ),
        ),
      const SectionHeading('This device'),
      Card(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'The same ID on Wi-Fi, mobile data, and after reboot.',
              ),
              const SizedBox(height: 12),
              SelectableText(id, style: mono),
              Align(
                alignment: Alignment.centerRight,
                child: TextButton.icon(
                  onPressed: () => copy(id),
                  icon: const Icon(Icons.copy, size: 18),
                  label: const Text('Copy ID'),
                ),
              ),
            ],
          ),
        ),
      ),
      SectionHeading(
        'Trusted computers',
        trailing: IconButton(
          onPressed: busy ? null : addPeer,
          tooltip: 'Add computer',
          icon: const Icon(Icons.add),
        ),
      ),
      if (peers.isEmpty)
        const Card(
          child: ListTile(
            leading: Icon(Icons.computer),
            title: Text('No trusted computers'),
            subtitle: Text('Access is denied until you add a computer.'),
          ),
        ),
      for (final peer in peers)
        Card(
          child: ListTile(
            leading: Icon(
              activeIds.contains(peer['id'])
                  ? Icons.screen_share_outlined
                  : Icons.computer,
              semanticLabel: activeIds.contains(peer['id'])
                  ? 'Connected via Iroh'
                  : null,
            ),
            title: Text(peer['name']),
            onTap: busy
                ? null
                : () async {
                    await Navigator.push<void>(
                      context,
                      MaterialPageRoute(
                        builder: (_) => AdbAuthorizationPage(
                          initialState: data,
                          peer: peer,
                        ),
                      ),
                    );
                    await refresh();
                  },
            subtitle: Text(
              peer['id'],
              style: mono,
              maxLines: 2,
              overflow: TextOverflow.ellipsis,
            ),
            trailing: IconButton(
              onPressed: busy ? null : () => removePeer(peer),
              tooltip: 'Remove computer',
              icon: const Icon(Icons.close),
            ),
          ),
        ),
      const SectionHeading('Keep available'),
      Card(
        child: Column(
          children: [
            ListTile(
              title: const Text('Modem'),
              subtitle: Text(modemSummary(data)),
              trailing: const Icon(Icons.chevron_right),
              onTap: busy
                  ? null
                  : () async {
                      rootPageOpen = true;
                      await Navigator.push<void>(
                        context,
                        MaterialPageRoute(
                          builder: (_) => ModemPage(initialState: data),
                        ),
                      );
                      rootPageOpen = false;
                      await refresh();
                    },
            ),
            SwitchListTile(
              title: const Text('Start after reboot'),
              subtitle: const Text(
                'Resume enabled services before the first unlock.',
              ),
              value: data['boot'] == true,
              onChanged: busy ? null : (value) => save({'boot': value}),
            ),
            ListTile(
              title: const Text('Automatic ADB recovery'),
              subtitle: Text(rootRecoverySummary(data)),
              trailing: const Icon(Icons.chevron_right),
              onTap: busy ? null : setupRoot,
            ),
            ListTile(
              title: const Text('Background operation'),
              subtitle: Text(
                data['batteryExempt'] == true
                    ? 'Battery optimization is disabled'
                    : 'Allow continuous access while the screen is off',
              ),
              trailing: const Icon(Icons.chevron_right),
              onTap: control.batterySettings,
            ),
            ListTile(
              title: const Text('Phone ADB port'),
              subtitle: Text(
                'Port ${data['port']} · shares normal network ADB',
              ),
              trailing: const Icon(Icons.edit_outlined),
              onTap: busy ? null : editPort,
            ),
          ],
        ),
      ),
      if (!ready)
        Card(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text(
                  'No root needed for the tunnel. Enable network ADB separately; it stays available directly and through Iroh. After reboot, an authorized USB host can restore ADB automatically.',
                ),
                const SizedBox(height: 8),
                TextButton(
                  onPressed: control.developerSettings,
                  child: const Text('Open developer settings'),
                ),
              ],
            ),
          ),
        ),
      const SectionHeading('Connect from your computer'),
      Card(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              SelectableText('iroh-adb connect $id', style: mono),
              const SizedBox(height: 12),
              const Text(
                'The desktop companion reconnects ADB after outages. Add --usb-serial PHONE_SERIAL for non-root recovery after reboot while attached to an authorized USB host. A long interruption may end an active shell.',
              ),
              Align(
                alignment: Alignment.centerRight,
                child: TextButton.icon(
                  onPressed: () => copy('iroh-adb connect $id'),
                  icon: const Icon(Icons.copy, size: 18),
                  label: const Text('Copy command'),
                ),
              ),
            ],
          ),
        ),
      ),
    ];
  }
}
