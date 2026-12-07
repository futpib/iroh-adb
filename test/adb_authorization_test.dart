import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/adb_authorization.dart';
import 'package:iroh_adb/control.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> data;
  late List<Map<String, dynamic>> actions;
  String? failure;
  final peer = {'id': 'b' * 64, 'name': 'Laptop'};
  setUp(() {
    data = {'deviceId': 'a' * 64, 'adbAuthorizations': <String, dynamic>{}};
    actions = [];
    failure = null;
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, (call) async {
          if (call.method == 'adbAuthorization') {
            final action =
                jsonDecode(call.arguments as String) as Map<String, dynamic>;
            actions.add(action);
            if (failure != null) {
              throw PlatformException(code: 'authorization', message: failure);
            }
            if (action['action'] == 'revoke') {
              (data['adbAuthorizations'] as Map).remove(peer['id']);
            } else {
              (data['adbAuthorizations'] as Map)[peer['id']] = {
                'key': action['key'],
                'fingerprint': 'AA:BB',
                'state': action['action'] == 'status'
                    ? 'not_authorized'
                    : 'authorized',
              };
            }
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
      MaterialApp(
        home: AdbAuthorizationPage(initialState: data, peer: peer),
      ),
    );
    await tester.pumpAndSettle();
  }

  testWidgets(
    'opening rootless instructions never requests root or grants a key',
    (tester) async {
      await open(tester);
      expect(find.text('Without root'), findsOneWidget);
      expect(actions, isEmpty);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'approval submits only the explicitly selected peer and public key',
    (tester) async {
      await open(tester);
      await tester.enterText(find.byType(TextField), ' public-key laptop ');
      await tester.scrollUntilVisible(
        find.text('Approve and remember key'),
        300,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.tap(find.text('Approve and remember key'));
      await tester.pumpAndSettle();
      expect(actions.single, {
        'action': 'authorize',
        'peerId': peer['id'],
        'key': 'public-key laptop',
      });
      expect(
        find.textContaining('Android saved this authorization'),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'failed approval stays visible without claiming an Android grant',
    (tester) async {
      failure = 'Android did not save this key. Connect the computer first.';
      await open(tester);
      await tester.scrollUntilVisible(
        find.text('Approve and remember key'),
        300,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.tap(find.text('Approve and remember key'));
      await tester.pumpAndSettle();
      expect(find.text(failure!), findsOneWidget);
      expect(find.textContaining('Last check: Android saved'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets(
    'recorded keys are checked without reauthorizing and revocation is explicit',
    (tester) async {
      (data['adbAuthorizations'] as Map)[peer['id']] = {
        'key': 'public-key laptop',
        'fingerprint': 'AA:BB',
        'state': 'authorized',
      };
      await open(tester);
      expect(actions, isEmpty);
      await tester.scrollUntilVisible(
        find.text('Check Android authorization'),
        300,
        scrollable: find.byType(Scrollable).first,
      );
      await tester.tap(find.text('Check Android authorization'));
      await tester.pumpAndSettle();
      expect(actions.single['action'], 'status');
      expect(find.textContaining('revoked or expired'), findsOneWidget);
      await tester.ensureVisible(find.text('Revoke ADB key'));
      await tester.tap(find.text('Revoke ADB key'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Cancel'));
      await tester.pumpAndSettle();
      expect(actions, hasLength(1));
      await tester.tap(find.text('Revoke ADB key'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Revoke').last);
      await tester.pumpAndSettle();
      expect(actions.last['action'], 'revoke');
      expect((data['adbAuthorizations'] as Map), isEmpty);
      await tester.pump(const Duration(seconds: 10));
      expect(actions, hasLength(2));
      await tester.pumpWidget(const SizedBox());
    },
  );
}
