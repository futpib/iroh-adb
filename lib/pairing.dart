import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:qr_flutter/qr_flutter.dart';

import 'control.dart';
import 'ui.dart';

Future<void> showDeviceQr(BuildContext context, String id) => showDialog<void>(
  context: context,
  builder: (context) => AlertDialog(
    title: const Text('Device QR code'),
    content: SingleChildScrollView(
      child: SizedBox(
        width: 320,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            AspectRatio(
              aspectRatio: 1,
              child: QrImageView(
                data: 'iroh-adb:device:$id',
                backgroundColor: Colors.white,
                padding: const EdgeInsets.all(28),
                semanticsLabel: 'Iroh ADB device QR code',
              ),
            ),
            const SizedBox(height: 16),
            const Text('Scan from a trusted computer with'),
            const SelectableText('iroh-adb connect --qr', style: mono),
            const SizedBox(height: 12),
            SelectableText(id, style: mono),
          ],
        ),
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

class TrustComputerDialog extends StatefulWidget {
  const TrustComputerDialog({super.key, required this.trustedIds});
  final Set<String> trustedIds;

  @override
  State<TrustComputerDialog> createState() => _TrustComputerDialogState();
}

class _TrustComputerDialogState extends State<TrustComputerDialog> {
  final form = GlobalKey<FormState>();
  final id = TextEditingController();
  final validId = RegExp(r'^[0-9a-f]{64}$');
  String name = '';
  String? scanError;
  bool scanning = false;

  @override
  void dispose() {
    id.dispose();
    super.dispose();
  }

  Future<void> scan({required bool fromImage}) async {
    FocusScope.of(context).unfocus();
    setState(() {
      scanning = true;
      scanError = null;
    });
    try {
      final data = await Control().scanComputerQr(fromImage: fromImage);
      if (!mounted || data == null) return;
      const prefix = 'iroh-adb:computer:';
      final key = data.startsWith(prefix)
          ? data.substring(prefix.length).toLowerCase()
          : '';
      if (!validId.hasMatch(key)) {
        setState(
          () => scanError = 'Scan a computer QR code from iroh-adb identity.',
        );
        return;
      }
      id.text = key;
    } on PlatformException catch (error) {
      if (mounted) setState(() => scanError = error.message ?? 'Scan failed.');
    } finally {
      if (mounted) setState(() => scanning = false);
    }
  }

  void trust() {
    if (form.currentState!.validate()) {
      Navigator.pop(context, {
        'name': name.trim(),
        'id': id.text.trim().toLowerCase(),
      });
    }
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Trust a computer'),
    content: Form(
      key: form,
      child: SizedBox(
        width: 400,
        child: SingleChildScrollView(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            mainAxisSize: MainAxisSize.min,
            children: [
              const Text('On your computer, run'),
              const SelectableText('iroh-adb identity --qr', style: mono),
              const SizedBox(height: 12),
              FilledButton.tonalIcon(
                onPressed: scanning ? null : () => scan(fromImage: false),
                icon: const Icon(Icons.qr_code_scanner),
                label: const Text('Scan QR code'),
              ),
              TextButton.icon(
                onPressed: scanning ? null : () => scan(fromImage: true),
                icon: const Icon(Icons.image_outlined),
                label: const Text('Open QR image'),
              ),
              if (scanError != null)
                Text(
                  scanError!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error),
                ),
              const SizedBox(height: 12),
              TextFormField(
                onChanged: (value) => name = value,
                decoration: const InputDecoration(labelText: 'Name'),
                validator: (value) => value == null || value.trim().isEmpty
                    ? 'Enter a name'
                    : null,
              ),
              const SizedBox(height: 12),
              TextFormField(
                controller: id,
                onChanged: (_) {
                  if (scanError != null) setState(() => scanError = null);
                },
                style: mono,
                decoration: const InputDecoration(
                  labelText: 'Computer ID',
                  hintText: 'Scan or paste the public ID',
                ),
                minLines: 2,
                maxLines: 4,
                autocorrect: false,
                autovalidateMode: AutovalidateMode.onUserInteraction,
                validator: (value) {
                  final key = value?.trim().toLowerCase() ?? '';
                  if (!validId.hasMatch(key)) {
                    return 'Enter the full 64-character ID';
                  }
                  if (widget.trustedIds.contains(key)) {
                    return 'This computer is already trusted';
                  }
                  return null;
                },
              ),
              const SizedBox(height: 12),
              const Text(
                'Check the ID before trusting this computer. Android also checks its ADB authorization.',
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
        onPressed: scanning ? null : trust,
        child: const Text('Trust'),
      ),
    ],
  );
}
