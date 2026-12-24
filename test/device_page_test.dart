import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/control.dart';
import 'package:iroh_adb/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> state;
  late List<Map<String, dynamic>> saved;
  Completer<void>? saving;
  setUp(() {
    saving = null;
    state = {
      'deviceId': 'a' * 64,
      'enabled': false,
      'running': false,
      'boot': true,
      'root': false,
      'port': 5555,
      'peers': [],
      'network': 'Offline',
    };
    saved = [];
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, (call) async {
          if (call.method == 'save') {
            final changes =
                jsonDecode(call.arguments as String) as Map<String, dynamic>;
            saved.add(changes);
            await saving?.future;
            state = {...state, ...changes};
          }
          return jsonEncode(state);
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, null),
  );

  testWidgets('remote access cannot start without a trusted computer', (
    tester,
  ) async {
    await tester.pumpWidget(const IrohAdbApp());
    await tester.pumpAndSettle();
    final button = tester.widget<FilledButton>(
      find.widgetWithText(FilledButton, 'Start remote access'),
    );
    expect(button.onPressed, isNull);
    expect(saved, isEmpty);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets(
    'an enabled tunnel shows who is connected and stays easy to stop',
    (tester) async {
      tester.view.physicalSize = const Size(500, 800);
      tester.view.devicePixelRatio = 1.25;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      state.addAll({
        'appName': 'Iroh ADB Dev',
        'network': 'Wi-Fi',
        'enabled': true,
        'running': true,
        'active': 2,
        'activePeers': ['b' * 64],
        'peers': [
          {'name': 'Laptop', 'id': 'b' * 64},
          {'name': 'Desktop', 'id': 'c' * 64},
        ],
      });
      await tester.pumpWidget(const IrohAdbApp());
      await tester.pumpAndSettle();
      expect(find.text('Iroh ADB Dev'), findsOneWidget);
      expect(find.text('Remote access is on'), findsOneWidget);
      expect(find.text('2 active ADB tunnels · Wi-Fi'), findsOneWidget);
      expect(find.text('Connected via Iroh · Laptop'), findsOneWidget);
      await tester.drag(find.byType(ListView), const Offset(0, -900));
      await tester.pumpAndSettle();
      expect(find.text('Remote access is on').hitTestable(), findsNothing);
      saving = Completer<void>();
      await tester.tap(find.text('Stop remote access'));
      await tester.pump();
      expect(
        find.text('Stopping remote access…').hitTestable(),
        findsOneWidget,
      );
      expect(saved.single, {'enabled': false});
      saving!.complete();
      await tester.pumpAndSettle();
      await tester.tap(find.text('Start remote access'));
      await tester.pumpAndSettle();
      expect(saved.last, {'enabled': true});
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'waiting, available and off are distinct even with notifications hidden',
    (tester) async {
      state.addAll({
        'network': 'Wi-Fi',
        'enabled': true,
        'running': true,
        'notificationsEnabled': false,
        'peers': [
          {'name': 'Laptop', 'id': 'b' * 64},
        ],
      });
      await tester.pumpWidget(const IrohAdbApp());
      await tester.pumpAndSettle();
      expect(find.text('Remote access is on'), findsOneWidget);
      expect(find.text('Waiting for ADB on port 5555'), findsOneWidget);
      expect(find.text('Open notification settings'), findsOneWidget);
      state.addAll({'adbReady': true, 'relayReady': true});
      await tester.pump(const Duration(seconds: 3));
      await tester.pumpAndSettle();
      expect(find.text('Ready for trusted computers · Wi-Fi'), findsOneWidget);
      expect(find.textContaining('Connected via Iroh'), findsNothing);
      await tester.tap(find.text('Stop remote access'));
      await tester.pumpAndSettle();
      expect(find.text('Remote access is off'), findsOneWidget);
      expect(find.text('Open notification settings'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('invalid peer IDs stay in the form and are never saved', (
    tester,
  ) async {
    await tester.pumpWidget(const IrohAdbApp());
    await tester.pumpAndSettle();
    await tester.ensureVisible(find.byTooltip('Add computer'));
    await tester.tap(find.byTooltip('Add computer'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextFormField).at(0), 'Laptop');
    await tester.enterText(find.byType(TextFormField).at(1), 'invalid');
    await tester.tap(find.text('Trust').last);
    await tester.pumpAndSettle();
    expect(find.text('Enter the full 64-character ID'), findsOneWidget);
    expect(saved, isEmpty);
    await tester.enterText(find.byType(TextFormField).at(1), 'B' * 64);
    await tester.tap(find.text('Trust').last);
    await tester.pumpAndSettle();
    expect((saved.single['peers'] as List).single, {
      'name': 'Laptop',
      'id': 'b' * 64,
    });
    await tester.pumpWidget(const SizedBox());
  });
}
