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
  late List<String> calls;
  setUp(() {
    fail = false;
    calls = [];
    requests = [];
    data = {
      'boot': true,
      'enabled': true,
      'rootAccess': {'status': 'granted'},
      'modem': <String, dynamic>{
        'access': 'root',
        'disconnectWifi': false,
        'enableData': false,
        'retryData': false,
        'powered': false,
        'battery': 98,
        'temperature': 32.0,
      },
      'hotspot': <String, dynamic>{
        'supported': true,
        'enabled': false,
        'state': 'off',
        'ssid': 'Test modem',
        'password': 'test-password',
        'band': '5',
        'channels': {
          '2.4': [1, 6, 11],
          '5': [36, 40, 44, 48],
        },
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
          calls.add(call.method);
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
          } else if (call.method == 'saveHotspot') {
            final request =
                jsonDecode(call.arguments as String) as Map<String, dynamic>;
            requests.add(request);
            (data['hotspot'] as Map).addAll(request);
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
      expect(find.text('Sharing internet over Ethernet'), findsNothing);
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
    expect(find.text('Sharing internet over Ethernet'), findsNothing);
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
    expect(find.text('Sharing internet over Wi-Fi'), findsNothing);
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

  Future<void> settings(WidgetTester tester) async {
    await open(tester);
    await tester.ensureVisible(find.text('Test modem'));
    await tester.tap(find.text('Test modem'));
    await tester.pumpAndSettle();
  }

  Future<void> save(WidgetTester tester) async {
    await tester.tap(find.text('Save'));
    await tester.pumpAndSettle();
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpAndSettle();
  }

  testWidgets('fixed channel is saved and restored when settings reopen', (
    tester,
  ) async {
    await settings(tester);
    await tester.ensureVisible(find.byType(DropdownButtonFormField<int>));
    await tester.tap(find.byType(DropdownButtonFormField<int>));
    await tester.pumpAndSettle();
    expect(find.text('Channel 149'), findsNothing);
    await tester.tap(find.text('Channel 40').last);
    await tester.pumpAndSettle();
    await save(tester);
    expect(requests.single, {
      'ssid': 'Test modem',
      'password': 'test-password',
      'band': '5',
      'channel': 40,
    });
    expect(find.text('5 GHz · channel 40 · WPA2'), findsOneWidget);
    await tester.tap(find.text('Test modem'));
    await tester.pumpAndSettle();
    expect(
      tester
          .widget<DropdownButtonFormField<int>>(
            find.byType(DropdownButtonFormField<int>),
          )
          .initialValue,
      40,
    );
    await tester.tap(find.text('Cancel'));
    await tester.pumpAndSettle();
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpWidget(const SizedBox());
  });

  for (final band in ['2.4', 'auto']) {
    testWidgets('switching to $band clears a channel from the previous band', (
      tester,
    ) async {
      (data['hotspot'] as Map)['channel'] = 40;
      await settings(tester);
      await tester.ensureVisible(find.byType(DropdownButtonFormField<String>));
      await tester.tap(find.byType(DropdownButtonFormField<String>));
      await tester.pumpAndSettle();
      await tester.tap(
        find
            .text(
              band == 'auto'
                  ? 'Automatic · 2.4 or 5 GHz'
                  : '2.4 GHz · longer range',
            )
            .last,
      );
      await tester.pumpAndSettle();
      await save(tester);
      expect(requests.single['channel'], 0);
      expect(requests.single['band'], band);
      await tester.pumpWidget(const SizedBox());
    });
  }

  testWidgets('unavailable saved channel can be replaced with Automatic', (
    tester,
  ) async {
    (data['hotspot'] as Map)['channel'] = 149;
    await settings(tester);
    await save(tester);
    expect(requests, isEmpty);
    expect(
      find.text('Choose Automatic or an available channel'),
      findsOneWidget,
    );
    await tester.ensureVisible(find.byType(DropdownButtonFormField<int>));
    await tester.tap(find.byType(DropdownButtonFormField<int>));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Automatic').last);
    await tester.pumpAndSettle();
    await save(tester);
    expect(requests.single['channel'], 0);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('missing capability data keeps Automatic usable', (tester) async {
    (data['hotspot'] as Map).remove('channels');
    await settings(tester);
    expect(find.textContaining('Enable Hotspot once'), findsOneWidget);
    await save(tester);
    expect(requests.single['channel'], 0);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('actual channel mismatch is visible', (tester) async {
    (data['hotspot'] as Map).addAll(<String, dynamic>{
      'enabled': true,
      'channel': 40,
      'frequency': 5240,
      'channelWidth': 80,
      'wifiStandard': 6,
      'clients': 0,
    });
    await open(tester);
    await tester.scrollUntilVisible(
      find.textContaining('Requested channel 40;'),
      100,
    );
    expect(
      find.text('Wi-Fi 6 · channel 48 · 80 MHz wide · 5240 MHz'),
      findsOneWidget,
    );
    expect(find.textContaining('Android is using channel 48'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets(
    'manual mode does not request root or advertise unused credentials',
    (tester) async {
      (data['modem'] as Map)['access'] = 'manual';
      (data['rootAccess'] as Map)['status'] = 'unavailable';
      await open(tester);
      expect(find.text('Test modem'), findsNothing);
      await tester.tap(find.text('Hotspot'));
      await tester.pumpAndSettle();
      expect(calls, contains('tetheringSettings'));
      expect(calls, isNot(contains('checkRoot')));
      expect(requests, isEmpty);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('Shizuku starts sharing without a root request', (tester) async {
    (data['modem'] as Map).addAll(<String, dynamic>{
      'access': 'shizuku',
      'shizuku': {'granted': true, 'uid': 2000},
    });
    (data['rootAccess'] as Map)['status'] = 'unavailable';
    await open(tester);
    await tester.tap(find.text('Hotspot'));
    await tester.pumpAndSettle();
    expect(requests.single, {'mode': 'hotspot', 'enabled': true});
    expect(calls, isNot(contains('checkRoot')));
    expect(data['root'], isNot(true));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('stopped Shizuku offers setup without falling back to root', (
    tester,
  ) async {
    (data['modem'] as Map).addAll(<String, dynamic>{
      'access': 'shizuku',
      'shizuku': {'granted': false, 'running': false},
    });
    await open(tester);
    await tester.tap(find.text('Hotspot'));
    await tester.pumpAndSettle();
    expect(find.textContaining('Install and start Shizuku'), findsOneWidget);
    expect(calls, isNot(contains('checkRoot')));
    expect(requests, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });
}
