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
  Future<void> batterySettings() => channel.invokeMethod('batterySettings');
  Future<void> developerSettings() => channel.invokeMethod('developerSettings');
  Future<Map<String, dynamic>> checkRoot({bool setup = false}) async =>
      jsonDecode(
        await channel.invokeMethod<String>('checkRoot', setup) ?? '{}',
      );
  Future<Map<String, dynamic>> disableRoot() async =>
      jsonDecode(await channel.invokeMethod<String>('disableRoot') ?? '{}');
  Future<void> openRootManager() => channel.invokeMethod('openRootManager');
  Future<Map<String, dynamic>> setEthernet(bool enabled) async => jsonDecode(
    await channel.invokeMethod<String>('setEthernet', enabled) ?? '{}',
  );
  Future<void> tetheringSettings() => channel.invokeMethod('tetheringSettings');
}
