import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/control.dart';
import 'package:iroh_adb/modem_access.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> data;
  late List<String> calls;
  late List<Map<String, dynamic>> saved;
  setUp(() {
    calls = [];
    saved = [];
    data = {
      'root': false,
      'modem': <String, dynamic>{
        'access': 'manual',
        'disconnectWifi': false,
        'enableData': false,
        'retryData': false,
        'shizuku': {
          'installed': true,
          'running': true,
          'supported': true,
          'granted': false,
        },
      },
    };
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, (call) async {
          calls.add(call.method);
          if (call.method == 'saveModemOptions') {
            final request =
                jsonDecode(call.arguments as String) as Map<String, dynamic>;
            saved.add(request);
            (data['modem'] as Map).addAll(request);
          }
          if (call.method == 'requestShizuku') {
            ((data['modem'] as Map)['shizuku'] as Map)['granted'] = true;
            return null;
          }
          return jsonEncode(data);
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, null),
  );

  Future<void> open(WidgetTester tester) async {
    await tester.pumpWidget(
      MaterialApp(home: ModemAccessPage(initialState: data)),
    );
    await tester.pumpAndSettle();
  }

  testWidgets(
    'preparing Shizuku does not change the active method or request root',
    (tester) async {
      await open(tester);
      await tester.tap(find.byType(DropdownButtonFormField<String>));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Shizuku · no root required').last);
      await tester.pumpAndSettle();
      expect(saved, isEmpty);
      await tester.ensureVisible(find.text('Allow Shizuku access'));
      await tester.tap(find.text('Allow Shizuku access'));
      await tester.pumpAndSettle();
      expect(calls, contains('requestShizuku'));
      expect(calls, isNot(contains('checkRoot')));
      expect((data['modem'] as Map)['access'], 'manual');
      await tester.ensureVisible(find.text('Use this method'));
      await tester.tap(find.text('Use this method'));
      await tester.pumpAndSettle();
      expect(saved.single['access'], 'shizuku');
      expect(saved.single['disconnectWifi'], isFalse);
      expect(saved.single['enableData'], isFalse);
      expect(saved.single['retryData'], isFalse);
      expect(data['root'], isFalse);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('mobile recovery is independent of Wi-Fi and data enabling', (
    tester,
  ) async {
    (data['modem'] as Map)['access'] = 'shizuku';
    await open(tester);
    await tester.scrollUntilVisible(find.text('Retry mobile data'), 300);
    await tester.tap(find.text('Retry mobile data'));
    await tester.pumpAndSettle();
    expect(saved.single['retryData'], isTrue);
    expect(saved.single['disconnectWifi'], isFalse);
    expect(saved.single['enableData'], isFalse);
    expect(calls, isNot(contains('checkRoot')));
    await tester.pumpWidget(const SizedBox());
  });

  for (final access in ['manual', 'shizuku']) {
    testWidgets('$access keeps GRO workaround off without requesting root', (
      tester,
    ) async {
      (data['modem'] as Map)['access'] = access;
      await open(tester);
      await tester.scrollUntilVisible(find.text('Disable Ethernet GRO'), 300);
      final toggle = tester.widget<SwitchListTile>(
        find.ancestor(
          of: find.text('Disable Ethernet GRO'),
          matching: find.byType(SwitchListTile),
        ),
      );
      expect(toggle.value, isFalse);
      expect(toggle.onChanged, isNull);
      expect(saved, isEmpty);
      expect(calls, isNot(contains('checkRoot')));
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('GRO workaround is opt in and leaves mobile options unchanged', (
    tester,
  ) async {
    (data['modem'] as Map)['access'] = 'root';
    data['rootAccess'] = {'status': 'granted'};
    await open(tester);
    await tester.scrollUntilVisible(find.text('Disable Ethernet GRO'), 300);
    await tester.tap(find.text('Disable Ethernet GRO'));
    await tester.pumpAndSettle();
    expect(saved.single['disableEthernetGro'], isTrue);
    expect(saved.single['disconnectWifi'], isFalse);
    expect(saved.single['enableData'], isFalse);
    expect(saved.single['retryData'], isFalse);
    expect(data['root'], isFalse);
    (data['modem'] as Map)['groError'] =
        'Ethernet GRO workaround failed: ethtool unavailable';
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.textContaining('ethtool unavailable'));
    expect(find.textContaining('ethtool unavailable'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('switching to Shizuku disables GRO enforcement', (tester) async {
    (data['modem'] as Map).addAll(<String, dynamic>{
      'access': 'root',
      'disableEthernetGro': true,
      'recoverUsbDock': true,
      'recoverCharging': true,
    });
    ((data['modem'] as Map)['shizuku'] as Map)['granted'] = true;
    data['rootAccess'] = {'status': 'granted'};
    await open(tester);
    await tester.tap(find.byType(DropdownButtonFormField<String>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Shizuku · no root required').last);
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.text('Use this method'));
    await tester.tap(find.text('Use this method'));
    await tester.pumpAndSettle();
    expect(saved.single['access'], 'shizuku');
    expect(saved.single['disableEthernetGro'], isFalse);
    expect(saved.single['recoverUsbDock'], isFalse);
    expect(saved.single['recoverCharging'], isFalse);
    expect(calls, isNot(contains('checkRoot')));
    await tester.pumpWidget(const SizedBox());
  });

  for (final access in ['manual', 'shizuku', 'root']) {
    testWidgets('charging recovery requires verified root ($access)', (
      tester,
    ) async {
      (data['modem'] as Map)['access'] = access;
      await open(tester);
      final label = find.text('Recover USB dock charging');
      await tester.scrollUntilVisible(label, 300);
      final toggle = tester.widget<SwitchListTile>(
        find.ancestor(of: label, matching: find.byType(SwitchListTile)),
      );
      expect(toggle.value, isFalse);
      expect(toggle.onChanged, isNull);
      expect(calls, isNot(contains('checkRoot')));
      expect(saved, isEmpty);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('dock charging is independent and shows the latest result', (
    tester,
  ) async {
    (data['modem'] as Map)['access'] = 'root';
    data['rootAccess'] = {'status': 'granted'};
    await open(tester);
    final label = find.text('Recover USB dock charging');
    await tester.scrollUntilVisible(label, 300);
    await tester.tap(label);
    await tester.pumpAndSettle();
    expect(saved.single['recoverCharging'], isTrue);
    expect(saved.single['recoverUsbDock'], isNot(true));
    expect(saved.single['disableEthernetGro'], isNot(true));
    expect(saved.single['retryData'], isFalse);
    (data['modem'] as Map).addAll(<String, dynamic>{
      'chargingStatus': 'Monitoring battery.',
      'chargingEvent': 'Charging resumed at 53%.',
    });
    data['rootAccess'] = {'status': 'unchecked'};
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(
      find.textContaining('Monitoring battery.\nCharging resumed'),
      findsOneWidget,
    );
    await tester.tap(label);
    await tester.pumpAndSettle();
    expect(saved.last['recoverCharging'], isFalse);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'USB dock recovery is opt in and independent of GRO and mobile data',
    (tester) async {
      (data['modem'] as Map)['access'] = 'root';
      data['rootAccess'] = {'status': 'granted'};
      await open(tester);
      await tester.scrollUntilVisible(
        find.text('Recover USB dock after reboot'),
        300,
      );
      final toggle = tester.widget<SwitchListTile>(
        find.ancestor(
          of: find.text('Recover USB dock after reboot'),
          matching: find.byType(SwitchListTile),
        ),
      );
      expect(toggle.value, isFalse);
      await tester.tap(find.text('Recover USB dock after reboot'));
      await tester.pumpAndSettle();
      expect(saved.single['recoverUsbDock'], isTrue);
      expect(saved.single['disableEthernetGro'], isNot(true));
      expect(saved.single['retryData'], isFalse);
      expect(data['root'], isFalse);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('USB dock recovery cannot be enabled through Shizuku', (
    tester,
  ) async {
    (data['modem'] as Map)['access'] = 'shizuku';
    await open(tester);
    await tester.scrollUntilVisible(
      find.text('Recover USB dock after reboot'),
      300,
    );
    final toggle = tester.widget<SwitchListTile>(
      find.ancestor(
        of: find.text('Recover USB dock after reboot'),
        matching: find.byType(SwitchListTile),
      ),
    );
    expect(toggle.onChanged, isNull);
    expect(calls, isNot(contains('checkRoot')));
    expect(saved, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });
}
