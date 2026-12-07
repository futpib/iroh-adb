import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'control.dart';
import 'ui.dart';

class AdbAuthorizationPage extends StatefulWidget {
  const AdbAuthorizationPage({
    super.key,
    required this.initialState,
    required this.peer,
  });
  final Map<String, dynamic> initialState;
  final Map<String, dynamic> peer;

  @override
  State<AdbAuthorizationPage> createState() => _AdbAuthorizationPageState();
}

class _AdbAuthorizationPageState extends State<AdbAuthorizationPage> {
  final control = Control();
  final keyInput = TextEditingController();
  late Map<String, dynamic> data = widget.initialState;
  bool busy = false;
  String? error;

  @override
  void initState() {
    super.initState();
    keyInput.text = record?['key'] as String? ?? '';
  }

  Map? get record =>
      (data['adbAuthorizations'] as Map?)?[widget.peer['id']] as Map?;

  @override
  void dispose() {
    keyInput.dispose();
    super.dispose();
  }

  Future<void> perform(String action) async {
    if (action == 'revoke') {
      final approved = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Revoke ADB authorization?'),
          content: Text(
            'Android will briefly disconnect all ADB sessions, then forget the ADB key for ${widget.peer['name']}. Other computers keep their authorizations and can reconnect. Iroh trust remains, but this computer will require a new ADB approval. Internet tethering stays active.',
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('Cancel'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('Revoke'),
            ),
          ],
        ),
      );
      if (approved != true || !mounted) return;
    }
    setState(() {
      busy = true;
      error = null;
    });
    try {
      final value = await control.adbAuthorization(
        action,
        widget.peer['id'] as String,
        key: keyInput.text.trim(),
      );
      if (mounted) {
        setState(() {
          data = value;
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
      try {
        final value = await control.snapshot();
        if (mounted) {
          setState(() {
            data = value;
          });
        }
      } catch (_) {}
    } finally {
      if (mounted) {
        setState(() {
          busy = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final saved = record;
    return Scaffold(
      appBar: AppBar(title: Text('${widget.peer['name']} · ADB')),
      body: ListView(
        padding: const EdgeInsets.fromLTRB(20, 8, 20, 32),
        children: [
          const Text(
            'Iroh trust is saved. Android separately authorizes this computer’s ADB key.',
          ),
          const SectionHeading('Without root'),
          const Text(
            'Connect from the computer, unlock the phone and approve Android’s debugging prompt with Always allow from this computer selected. Android saves that grant across reboots. Developer options can revoke debugging authorizations.',
          ),
          TextButton(
            onPressed: busy ? null : control.developerSettings,
            child: const Text('Open Developer options'),
          ),
          const SectionHeading('Manage this key with root'),
          const Text(
            'Optional. On this computer, run the following and paste only the public key. Keep the connection running while approving it here.',
          ),
          const SizedBox(height: 12),
          const SelectableText('cat ~/.android/adbkey.pub', style: mono),
          const SizedBox(height: 8),
          SelectableText(
            'iroh-adb connect ${data['deviceId'] ?? ''}',
            style: mono,
          ),
          const SizedBox(height: 16),
          TextField(
            controller: keyInput,
            enabled: !busy && saved == null,
            minLines: 3,
            maxLines: 5,
            autocorrect: false,
            enableSuggestions: false,
            decoration: const InputDecoration(
              labelText: 'ADB public key',
              helperText: 'adbkey.pub only; never paste your private key',
            ),
          ),
          const SizedBox(height: 12),
          if (saved != null) ...[
            SelectableText('Fingerprint: ${saved['fingerprint']}', style: mono),
            const SizedBox(height: 12),
            Text(switch (saved['state']) {
              'authorized' =>
                'Last check: Android saved this authorization across reboots.',
              'not_authorized' => 'Android has not authorized this key, or its grant was revoked or expired.',
              _ =>
                'Key recorded; Android authorization still needs confirmation.',
            }),
            if (saved['checkedAt'] is num)
              Text(
                'Checked ${DateTime.fromMillisecondsSinceEpoch((saved['checkedAt'] as num).toInt()).toLocal()}',
              ),
          ],
          if (busy) const LinearProgressIndicator(),
          if (error != null || (saved?['error'] as String? ?? '').isNotEmpty)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 12),
              child: Text(
                error ?? saved!['error'] as String,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
            ),
          const SizedBox(height: 12),
          FilledButton(
            onPressed: busy ? null : () => perform('authorize'),
            child: const Text('Approve and remember key'),
          ),
          if (saved != null) ...[
            TextButton(
              onPressed: busy ? null : () => perform('status'),
              child: const Text('Check Android authorization'),
            ),
            TextButton(
              onPressed: busy ? null : () => perform('revoke'),
              child: const Text('Revoke ADB key'),
            ),
          ],
          const SizedBox(height: 12),
          const Text(
            'These actions request root. Android owns the grant and its expiration policy. Revoking here or in Android is respected; Iroh ADB never automatically reauthorizes a saved key. Removing this trusted computer also revokes a key managed here.',
          ),
        ],
      ),
    );
  }
}
