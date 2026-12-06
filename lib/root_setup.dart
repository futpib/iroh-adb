import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'control.dart';

String rootRecoverySummary(Map<String, dynamic> data) {
  final access = data['rootAccess'] as Map? ?? {};
  if (data['root'] == true) {
    return switch (access['status']) {
      'granted' => 'Enabled · root access verified',
      'denied' => 'Root access was denied · tap to repair',
      'unavailable' => 'Root is unavailable · tap to repair',
      'timeout' || 'error' => 'Could not verify root · tap to retry',
      'checking' => 'Checking root access…',
      _ => 'Configured · tap to verify root access',
    };
  }
  if (access['pending'] == true) {
    return switch (access['status']) {
      'unavailable' => 'Root is unavailable · view other options',
      'timeout' => 'Root request timed out · tap to retry',
      'checking' => 'Checking root access…',
      _ => 'Finish granting root access',
    };
  }
  return 'Set up recovery after a reboot or ADB failure';
}

class RootSetupPage extends StatefulWidget {
  const RootSetupPage({
    super.key,
    required this.initialState,
    this.adbRecovery = true,
  });
  final Map<String, dynamic> initialState;
  final bool adbRecovery;

  @override
  State<RootSetupPage> createState() => _RootSetupPageState();
}

class _RootSetupPageState extends State<RootSetupPage>
    with WidgetsBindingObserver {
  final control = Control();
  late Map<String, dynamic> data = widget.initialState;
  bool checking = false;
  bool opening = false;
  String? error;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    check(setup: true);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) check();
  }

  Future<void> check({bool setup = false}) async {
    if (checking) return;
    setState(() {
      checking = true;
      error = null;
    });
    try {
      final value = await control.checkRoot(setup: setup && widget.adbRecovery);
      if (mounted) setState(() => data = value);
    } catch (failure) {
      if (mounted) setState(() => error = describe(failure));
    } finally {
      if (mounted) setState(() => checking = false);
    }
  }

  String describe(Object failure) => failure is PlatformException
      ? failure.message ?? 'Could not check root access. Try again.'
      : failure.toString();

  Future<void> openManager() async {
    setState(() {
      opening = true;
      error = null;
    });
    try {
      await control.openRootManager();
    } catch (failure) {
      if (mounted) setState(() => error = describe(failure));
    } finally {
      if (mounted) setState(() => opening = false);
    }
  }

  Future<void> disable() async {
    try {
      if (widget.adbRecovery) await control.disableRoot();
      if (mounted) Navigator.pop(context);
    } catch (failure) {
      if (mounted) setState(() => error = describe(failure));
    }
  }

  @override
  Widget build(BuildContext context) {
    final access = data['rootAccess'] as Map? ?? {};
    final status = access['status'] as String? ?? 'unchecked';
    final granted =
        status == 'granted' && (!widget.adbRecovery || data['root'] == true);
    final magisk = access['magiskInstalled'] == true;
    final manual = access['manualGrant'] == true;
    final unavailable = status == 'unavailable';
    final title = checking
        ? 'Checking root access…'
        : switch (status) {
            'granted' =>
              widget.adbRecovery
                  ? 'Automatic recovery is enabled'
                  : 'Root access is ready for modem control',
            'unavailable' => 'This phone has no usable root access',
            'timeout' => 'The root request timed out',
            'denied' =>
              manual
                  ? 'Allow Iroh ADB in Magisk'
                  : 'Root access was not granted',
            _ => 'Root access needs attention',
          };
    return Scaffold(
      appBar: AppBar(
        title: Text(
          widget.adbRecovery ? 'Automatic ADB recovery' : 'Modem root access',
        ),
      ),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
        children: [
          Text(
            widget.adbRecovery
                ? 'Let this phone restore network ADB after a reboot or failure, even without a USB-connected computer.'
                : 'Root is one optional way to control tethering. This grants modem access without enabling automatic ADB recovery. Shizuku and manual Android settings are also available.',
          ),
          const SizedBox(height: 20),
          Card(
            child: Padding(
              padding: const EdgeInsets.all(20),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  if (checking)
                    const Padding(
                      padding: EdgeInsets.only(bottom: 16),
                      child: LinearProgressIndicator(),
                    )
                  else
                    Padding(
                      padding: const EdgeInsets.only(bottom: 12),
                      child: Icon(
                        granted
                            ? Icons.check_circle_outline
                            : Icons.key_outlined,
                        size: 32,
                      ),
                    ),
                  Text(title, style: Theme.of(context).textTheme.titleLarge),
                  const SizedBox(height: 12),
                  Text(
                    checking
                        ? 'If your root manager asks, allow Iroh ADB. This check can take up to 30 seconds.'
                        : granted
                        ? widget.adbRecovery
                              ? 'Iroh ADB successfully ran as root. It will restore a missing ADB listener and retry after failures. Normal network ADB remains available.'
                              : 'Iroh ADB successfully ran as root. Return to Modem to choose which sharing and recovery features to enable.'
                        : unavailable
                        ? 'Installing a root-manager app alone does not root a phone. You can keep using Iroh without root and let an authorized USB computer restore ADB after reboots.'
                        : manual
                        ? 'Magisk 31.1 and later require you to grant access in Magisk. They do not show a root-request popup.'
                        : 'Allow Iroh ADB in your root manager, then return here. If you dismissed the request, use Check again.',
                  ),
                ],
              ),
            ),
          ),
          if (!checking && !granted && !unavailable && magisk) ...[
            Card(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Grant access in Magisk',
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                    const SizedBox(height: 12),
                    Text(
                      manual
                          ? '1. Open Magisk below. Its Superuser tab will open.\n\n2. Tap Grant Superuser at the bottom right, then find Iroh ADB and turn on its switch.\n\n3. Return to Iroh ADB. Access is checked automatically.'
                          : '1. Open Magisk and find Iroh ADB in Superuser.\n\n2. Allow access, then return here. We will check it automatically.',
                    ),
                    const SizedBox(height: 16),
                    SizedBox(
                      width: double.infinity,
                      child: FilledButton.icon(
                        onPressed: opening ? null : openManager,
                        icon: const Icon(Icons.open_in_new),
                        label: const Text('Open Magisk'),
                      ),
                    ),
                  ],
                ),
              ),
            ),
          ],
          if (!checking && !granted && !unavailable && !magisk)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 12),
              child: Text(
                'Open your root manager from the app launcher and allow Iroh ADB in its Superuser screen. Then return here for an automatic check.',
              ),
            ),
          if (error != null)
            Card(
              color: Theme.of(context).colorScheme.errorContainer,
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Text(error!),
              ),
            ),
          if (widget.adbRecovery && granted && data['enabled'] != true)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 12),
              child: Text(
                'Start remote access on the main screen to activate recovery.',
              ),
            ),
          if (granted && data['boot'] != true)
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 12),
              child: Text(
                'Turn on Start after reboot on the main screen to resume recovery when the phone restarts.',
              ),
            ),
          if (granted && !checking)
            FilledButton(
              onPressed: () => Navigator.pop(context),
              child: const Text('Done'),
            )
          else
            OutlinedButton.icon(
              onPressed: checking ? null : () => check(setup: true),
              icon: const Icon(Icons.refresh),
              label: const Text('Check again'),
            ),
          const SizedBox(height: 8),
          TextButton(
            onPressed: checking ? null : disable,
            child: Text(
              widget.adbRecovery && data['root'] == true
                  ? 'Turn off recovery'
                  : 'Continue without root',
            ),
          ),
        ],
      ),
    );
  }
}
