import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:iroh_adb/control.dart';
import 'package:iroh_adb/main.dart';
import 'package:iroh_adb/root_setup.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  late Map<String, dynamic> state;
  late String rootResult;
  late List<String> calls;
  bool managerFails = false;

  setUp(() {
    rootResult = 'denied';
    managerFails = false;
    calls = [];
    state = {
      'deviceId': 'a' * 64,
      'root': false,
      'peers': [],
      'rootAccess': {
        'status': 'unchecked',
        'magiskInstalled': true,
        'manualGrant': true,
        'pending': false,
      },
    };
    TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, (call) async {
          calls.add(call.method);
          final access = state['rootAccess'] as Map;
          switch (call.method) {
            case 'checkRoot':
              if (call.arguments == true) access['pending'] = true;
              access['status'] = rootResult;
              if (rootResult == 'granted' && access['pending'] == true) {
                state['root'] = true;
                access['pending'] = false;
              }
            case 'disableRoot':
              state['root'] = false;
              access['pending'] = false;
            case 'openRootManager':
              if (managerFails) {
                throw PlatformException(
                  code: 'not_found',
                  message: 'Magisk could not be opened.',
                );
              }
              return null;
          }
          return jsonEncode(state);
        });
  });
  tearDown(
    () => TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger
        .setMockMethodCallHandler(Control.channel, null),
  );

  Future<void> open(WidgetTester tester) async {
    await tester.pumpWidget(
      MaterialApp(home: RootSetupPage(initialState: state)),
    );
    await tester.pumpAndSettle();
  }

  testWidgets(
    'denied Magisk access guides the user without claiming recovery',
    (tester) async {
      await open(tester);
      expect(find.text('Allow Iroh ADB in Magisk'), findsOneWidget);
      expect(find.textContaining('Tap Grant Superuser'), findsOneWidget);
      expect(find.text('Automatic recovery is enabled'), findsNothing);
      expect(state['root'], isFalse);
      await tester.ensureVisible(find.text('Open Magisk'));
      await tester.tap(find.text('Open Magisk'));
      await tester.pumpAndSettle();
      expect(calls.where((c) => c == 'openRootManager'), hasLength(1));
      rootResult = 'granted';
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
      tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
      await tester.pumpAndSettle();
      expect(find.text('Automatic recovery is enabled'), findsOneWidget);
      expect(state['root'], isTrue);
      expect(calls.where((c) => c == 'checkRoot'), hasLength(2));
      await tester.pumpWidget(const SizedBox());
    },
  );

  testWidgets('returning without a grant still offers setup', (tester) async {
    await open(tester);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.paused);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(state['root'], isFalse);
    expect(find.text('Allow Iroh ADB in Magisk'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('missing root and timeout each have actionable guidance', (
    tester,
  ) async {
    rootResult = 'unavailable';
    await open(tester);
    expect(
      find.textContaining('Installing a root-manager app alone'),
      findsOneWidget,
    );
    expect(find.text('Open Magisk'), findsNothing);
    rootResult = 'timeout';
    await tester.ensureVisible(find.text('Check again'));
    await tester.tap(find.text('Check again'));
    await tester.pumpAndSettle();
    expect(find.text('The root request timed out'), findsOneWidget);
    expect(state['root'], isFalse);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('manager launch failures stay in the setup flow', (tester) async {
    managerFails = true;
    await open(tester);
    await tester.ensureVisible(find.text('Open Magisk'));
    await tester.tap(find.text('Open Magisk'));
    await tester.pumpAndSettle();
    expect(find.text('Magisk could not be opened.'), findsOneWidget);
    expect(state['root'], isFalse);
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('pending setup survives returning after app process recreation', (
    tester,
  ) async {
    (state['rootAccess'] as Map)['pending'] = true;
    rootResult = 'granted';
    await tester.pumpWidget(const IrohAdbApp());
    await tester.pumpAndSettle();
    expect(state['root'], isTrue);
    expect(calls, contains('checkRoot'));
    await tester.pumpWidget(const SizedBox());
  });

  testWidgets('revoked access is shown when returning to the main screen', (
    tester,
  ) async {
    state['root'] = true;
    await tester.pumpWidget(const IrohAdbApp());
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('Automatic ADB recovery'),
      400,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('Root access was denied · tap to repair'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
  testWidgets('modem root grant does not enable ADB recovery', (tester) async {
    rootResult = 'granted';
    await tester.pumpWidget(
      MaterialApp(home: RootSetupPage(initialState: state, adbRecovery: false)),
    );
    await tester.pumpAndSettle();
    expect(find.text('Root access is ready for modem control'), findsOneWidget);
    expect(state['root'], isFalse);
    expect((state['rootAccess'] as Map)['pending'], isFalse);
    await tester.pumpWidget(const SizedBox());
  });
}
