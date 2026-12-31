import 'dart:io';

import 'package:Kelivo/core/providers/settings_provider.dart';
import 'package:Kelivo/theme/palettes.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:xml/xml.dart';

String plistString(String path, String key) {
  final document = XmlDocument.parse(File(path).readAsStringSync());
  final dictionary = document.rootElement.getElement('dict')!;
  final entries = dictionary.childElements.toList();
  final index = entries.indexWhere(
    (element) => element.name.local == 'key' && element.innerText == key,
  );
  if (index < 0) throw StateError('Missing plist key: $path:$key');
  return entries[index + 1].innerText;
}

void main() {
  test('VantaCode is a built-in OpenAI-compatible provider', () {
    final provider = ProviderConfig.defaultsFor('VantaCode');
    expect(SettingsProvider.isBuiltInProvider('VantaCode'), isTrue);
    expect(provider.name, 'VantaCode');
    expect(provider.baseUrl, 'https://vanta.loc.cc/v1');
    expect(provider.providerType, ProviderKind.openai);
    expect(provider.chatPath, '/chat/completions');
    expect(provider.useResponseApi, isFalse);
    expect(provider.enabled, isFalse);
    expect(provider.apiKey, isEmpty);
    expect(provider.models, isEmpty);
  });

  test('VantaCode default palette follows Android brand colors', () {
    final palette = ThemePalettes.defaultPalette;
    expect(palette.light.primary, const Color(0xFF2563EB));
    expect(palette.dark.primary, const Color(0xFF60A5FA));
  });

  test('iOS application uses the VantaCode name and shared container', () {
    const info = 'ios/Runner/Info.plist';
    expect(plistString(info, 'CFBundleDisplayName'), 'VantaCode');
    expect(plistString(info, 'CFBundleName'), 'VantaCode');
    expect(plistString(info, 'KelivoShareAppGroup'), 'group.com.vantacode.ios');
  });

  test('all iOS targets use independent bundle identifiers', () {
    final project = File(
      'ios/Runner.xcodeproj/project.pbxproj',
    ).readAsStringSync();
    final identifiers = RegExp(r'PRODUCT_BUNDLE_IDENTIFIER = ([^;]+);')
        .allMatches(project)
        .map((match) => match.group(1)!)
        .toSet();
    expect(identifiers, {
      'com.vantacode.ios',
      'com.vantacode.ios.RunnerTests',
      'com.vantacode.ios.ShareExtension',
      'com.vantacode.ios.GenerationActivityExtension',
    });
    expect(project, isNot(contains('5WN7Y88J52')));
    expect(project, isNot(contains('CQD34Y5L42')));
  });

  test('application and share extension use the same App Group', () {
    for (final path in [
      'ios/Runner/Runner.entitlements',
      'ios/ShareExtension/ShareExtension.entitlements',
    ]) {
      final content = File(path).readAsStringSync();
      expect(content, contains('<string>group.com.vantacode.ios</string>'));
      expect(content, isNot(contains('group.psyche.kelivo')));
    }
  });

  test('iOS URL handlers have an independent callback scheme', () {
    final info = File('ios/Runner/Info.plist').readAsStringSync();
    expect(info, contains('<string>vantacode</string>'));
    expect(info, contains('<string>com.vantacode.ios</string>'));
    expect(info, isNot(contains('<string>kelivo</string>')));
    expect(info, isNot(contains('<string>psyche.kelivo</string>')));
  });

  test('sharing and Live Activity callbacks use the registered scheme', () {
    final share = File(
      'ios/IncomingShare/IncomingShareInbox.swift',
    ).readAsStringSync();
    final activity = File(
      'ios/GenerationActivityExtension/GenerationActivityExtension.swift',
    ).readAsStringSync();
    final receiver = File(
      'ios/Runner/MobileBackgroundHandler.swift',
    ).readAsStringSync();
    expect(share, contains('vantacode://share'));
    expect(activity, contains('components.scheme = "vantacode"'));
    expect(receiver, contains('url.scheme == "vantacode"'));
  });

  test('OAuth uses the iOS callback while preserving the Android callback', () {
    final callbacks = File(
      'lib/core/services/auth/oauth_callback_io.dart',
    ).readAsStringSync();
    expect(callbacks, contains("scheme: 'com.vantacode.ios'"));
    expect(callbacks, contains("scheme: 'psyche.kelivo'"));
  });

  test('upstream licenses and iSH sandbox sources are retained', () {
    for (final path in [
      'LICENSE',
      'ios/sandbox/NOTICE',
      'ios/sandbox/ensure_artifacts.sh',
      'ios/Runner/Workspace/WorkspacePlugin.swift',
    ]) {
      expect(File(path).existsSync(), isTrue, reason: path);
    }
  });
}
