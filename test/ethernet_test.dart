import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/control.dart';
import 'package:iroh_adb/ethernet.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> data;
  late List<bool> requests;
  bool fail = false;
  setUp(() {
    fail = false;
    requests = [];
    data = {
      'boot': true,
      'enabled': true,
      'rootAccess': {'status': 'granted'},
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
          if (call.method == 'setEthernet') {
            requests.add(call.arguments as bool);
            if (fail) {
              throw PlatformException(
                code: 'ethernet',
                message: 'Root access was denied',
              );
            }
            (data['ethernet'] as Map)['enabled'] = call.arguments;
            (data['ethernet'] as Map)['state'] = call.arguments == true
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
    await tester.pumpWidget(
      MaterialApp(home: EthernetPage(initialState: data)),
    );
    await tester.pumpAndSettle();
  }

  testWidgets(
    'enable waits for native result and does not claim internet is ready',
    (tester) async {
      await open(tester);
      await tester.tap(find.text('Keep Ethernet internet available'));
      await tester.pumpAndSettle();
      expect(requests, [true]);
      expect(find.text('Restoring Ethernet tethering…'), findsOneWidget);
      expect(find.text('Sharing mobile internet over Ethernet'), findsNothing);
      await tester.tap(find.text('Keep Ethernet internet available'));
      await tester.pumpAndSettle();
      expect(requests, [true, false]);
      expect(data['enabled'], isTrue);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('root failure leaves Ethernet recovery disabled and actionable', (
    tester,
  ) async {
    fail = true;
    await open(tester);
    await tester.tap(find.text('Keep Ethernet internet available'));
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
      find.text('Phone is running on battery'),
      300,
    );
    expect(find.text('Phone is running on battery'), findsOneWidget);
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
        find.textContaining('Automatic Ethernet recovery requires Android 16'),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
}
