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
}
