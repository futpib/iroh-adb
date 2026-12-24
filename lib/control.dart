import 'dart:convert';

import 'package:flutter/services.dart';

class Control {
  static const channel = MethodChannel('io.github.futpib.iroh_adb/control');
  Future<Map<String, dynamic>> snapshot() async =>
      jsonDecode(await channel.invokeMethod<String>('snapshot') ?? '{}');
  Future<Map<String, dynamic>> save(Map<String, dynamic> value) async =>
      jsonDecode(
        await channel.invokeMethod<String>('save', jsonEncode(value)) ?? '{}',
      );
  Future<String?> scanComputerQr({required bool fromImage}) =>
      channel.invokeMethod<String>('scanComputerQr', fromImage);
  Future<void> batterySettings() => channel.invokeMethod('batterySettings');
  Future<void> notificationSettings() =>
      channel.invokeMethod('notificationSettings');
  Future<void> developerSettings() => channel.invokeMethod('developerSettings');
  Future<Map<String, dynamic>> adbAuthorization(
    String action,
    String peerId, {
    String key = '',
  }) async => jsonDecode(
    await channel.invokeMethod<String>(
          'adbAuthorization',
          jsonEncode({'action': action, 'peerId': peerId, 'key': key}),
        ) ??
        '{}',
  );
  Future<Map<String, dynamic>> checkRoot({bool setup = false}) async =>
      jsonDecode(
        await channel.invokeMethod<String>('checkRoot', setup) ?? '{}',
      );
  Future<Map<String, dynamic>> disableRoot() async =>
      jsonDecode(await channel.invokeMethod<String>('disableRoot') ?? '{}');
  Future<void> openRootManager() => channel.invokeMethod('openRootManager');
  Future<Map<String, dynamic>> setModem(String mode, bool enabled) async =>
      jsonDecode(
        await channel.invokeMethod<String>(
              'setModem',
              jsonEncode({'mode': mode, 'enabled': enabled}),
            ) ??
            '{}',
      );
  Future<Map<String, dynamic>> saveHotspot(Map<String, dynamic> value) async =>
      jsonDecode(
        await channel.invokeMethod<String>('saveHotspot', jsonEncode(value)) ??
            '{}',
      );
  Future<Map<String, dynamic>> refreshHotspot() async =>
      jsonDecode(await channel.invokeMethod<String>('refreshHotspot') ?? '{}');
  Future<void> tetheringSettings() => channel.invokeMethod('tetheringSettings');
  Future<void> openShizuku() => channel.invokeMethod('openShizuku');
  Future<void> requestShizuku() => channel.invokeMethod('requestShizuku');
  Future<Map<String, dynamic>> saveModemOptions(
    Map<String, dynamic> value,
  ) async => jsonDecode(
    await channel.invokeMethod<String>('saveModemOptions', jsonEncode(value)) ??
        '{}',
  );
}
