import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/control.dart';
import 'package:iroh_adb/main.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> state;
  late List<Map<String, dynamic>> saved;
  setUp(() {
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
            state = Map<String, dynamic>.from(
              jsonDecode(call.arguments as String),
            );
            saved.add(state);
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
