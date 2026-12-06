import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/control.dart';
import 'package:iroh_adb/modem.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> data;
  late List<Map<String, dynamic>> requests;
  bool fail = false;
  setUp(() {
    fail = false;
    requests = [];
    data = {
      'boot': true,
      'enabled': true,
      'rootAccess': {'status': 'granted'},
      'modem': {'powered': false, 'battery': 98, 'temperature': 32.0},
      'hotspot': {
        'supported': true,
        'enabled': false,
        'state': 'off',
        'ssid': 'Test modem',
        'password': 'test-password',
        'band': '5',
      },
      'ethernet': {
        'supported': true,
        'enabled': false,
        'state': 'off',
        'powered': false,
        'battery': 98,
        'temperature': 32.0,
      },
    };
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, (call) async {
          if (call.method == 'setModem') {
            final request =
                jsonDecode(call.arguments as String) as Map<String, dynamic>;
            requests.add(request);
            if (fail) {
              throw PlatformException(
                code: 'ethernet',
                message: 'Root access was denied',
              );
            }
            (data[request['mode']] as Map)['enabled'] = request['enabled'];
            (data[request['mode']] as Map)['state'] = request['enabled'] == true
                ? 'starting'
                : 'off';
          }
          return jsonEncode(data);
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, null),
  );

  Future<void> open(WidgetTester tester) async {
    await tester.pumpWidget(MaterialApp(home: ModemPage(initialState: data)));
    await tester.pumpAndSettle();
  }

  testWidgets(
    'enable waits for native result and does not claim internet is ready',
    (tester) async {
      await open(tester);
      await tester.tap(find.text('Ethernet'));
      await tester.pumpAndSettle();
      expect(requests, [
        {'mode': 'ethernet', 'enabled': true},
      ]);
      expect(find.text('Restoring Ethernet tethering…'), findsOneWidget);
      expect(find.text('Sharing mobile internet over Ethernet'), findsNothing);
      await tester.tap(find.text('Ethernet'));
      await tester.pumpAndSettle();
      expect(requests.map((r) => r['enabled']), [true, false]);
      expect(data['enabled'], isTrue);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('root failure leaves Ethernet recovery disabled and actionable', (
    tester,
  ) async {
    fail = true;
    await open(tester);
    await tester.tap(find.text('Ethernet'));
    await tester.pumpAndSettle();
    expect(find.text('Root access was denied'), findsOneWidget);
    expect((data['ethernet'] as Map)['enabled'], isFalse);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('mobile outage and missing external power remain visible', (
    tester,
  ) async {
    (data['ethernet'] as Map)['enabled'] = true;
    (data['ethernet'] as Map)['state'] = 'waiting_mobile';
    await open(tester);
    expect(
      find.text('Waiting for mobile internet · retrying automatically'),
      findsOneWidget,
    );
    await tester.scrollUntilVisible(
      find.text('Charging paused or external power unavailable'),
      300,
    );
    expect(
      find.text('Charging paused or external power unavailable'),
      findsOneWidget,
    );
    expect(find.text('Sharing mobile internet over Ethernet'), findsNothing);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'older Android versions offer manual tethering without enabling recovery',
    (tester) async {
      (data['ethernet'] as Map)['supported'] = false;
      await open(tester);
      final toggle = tester.widget<SwitchListTile>(
        find.byType(SwitchListTile).first,
      );
      expect(toggle.onChanged, isNull);
      expect(requests, isEmpty);
      expect(
        find.textContaining('Automatic modem recovery requires Android 16'),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('hotspot toggles do not stop Ethernet or remote access', (
    tester,
  ) async {
    (data['ethernet'] as Map)['enabled'] = true;
    (data['ethernet'] as Map)['state'] = 'sharing';
    await open(tester);
    await tester.tap(find.text('Hotspot'));
    await tester.pumpAndSettle();
    expect(requests.single, {'mode': 'hotspot', 'enabled': true});
    expect(find.text('Restoring hotspot…'), findsOneWidget);
    expect(find.text('Sharing mobile internet over Wi-Fi'), findsNothing);
    await tester.tap(find.text('Hotspot'));
    await tester.pumpAndSettle();
    expect(requests.last, {'mode': 'hotspot', 'enabled': false});
    expect((data['ethernet'] as Map)['enabled'], isTrue);
    expect(data['enabled'], isTrue);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('invalid hotspot password is not saved', (tester) async {
    await open(tester);
    await tester.ensureVisible(find.text('Test modem'));
    await tester.tap(find.text('Test modem'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).at(1), 'short');
    await tester.tap(find.text('Save'));
    await tester.pumpAndSettle();
    expect(find.text('Use 8–63 printable ASCII characters'), findsOneWidget);
    expect(requests, isEmpty);
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpWidget(const SizedBox());
  });

  test(
    'hotspot name validation counts UTF-8 bytes and QR escapes separators',
    () {
      expect(hotspotNameError('猫' * 11), isNotNull);
      expect(hotspotNameError('猫' * 10), isNull);
      expect(hotspotPasswordError('a' * 64), isNotNull);
      expect(hotspotPasswordError('password猫'), isNotNull);
      expect(
        wifiQrPayload('a;b:c', r'p\ass;word'),
        r'WIFI:T:WPA;S:a\;b\:c;P:p\\ass\;word;;',
      );
    },
  );
}
