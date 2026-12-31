import 'dart:convert';

import 'package:Kelivo/core/providers/settings_provider.dart';
import 'package:Kelivo/features/provider/pages/provider_detail_page.dart';
import 'package:Kelivo/features/provider/pages/providers_page.dart';
import 'package:Kelivo/features/provider/widgets/provider_base_url_field.dart';
import 'package:Kelivo/l10n/app_localizations.dart';
import 'package:Kelivo/shared/widgets/ios_switch.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:provider/provider.dart';

import '../support/business_test_harness.dart';

Future<SettingsProvider> _mountProviders(
  WidgetTester tester, {
  Map<String, Object?> initial = const {},
}) async {
  tester.view.physicalSize = const Size(400, 900);
  tester.view.devicePixelRatio = 1;
  addTearDown(tester.view.reset);

  late SettingsProvider settings;
  await tester.runAsync(() async {
    final storage = await createBusinessTestHarness(initial: initial);
    settings = SettingsProvider(storage.preferences);
    addTearDown(() async {
      await tester.pumpWidget(const SizedBox.shrink());
      settings.dispose();
    });
    await settings.loaded;
  });

  await tester.pumpWidget(
    ChangeNotifierProvider<SettingsProvider>.value(
      value: settings,
      child: MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        locale: const Locale('en'),
        home: const ProvidersPage(),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return settings;
}

void main() {
  testWidgets(
    'fresh iOS install shows VantaCode first and disabled without seeding it',
    (tester) async {
      final settings = await _mountProviders(tester);
      final row = find.byKey(const ValueKey('VantaCode'));

      expect(settings.providerConfigs.containsKey('VantaCode'), isFalse);
      expect(row, findsOneWidget);
      final l10n = AppLocalizations.of(tester.element(row))!;
      expect(
        find
            .descendant(of: row, matching: find.text('VantaCode'))
            .hitTestable(),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: row,
          matching: find.text(l10n.providersPageDisabledStatus),
        ),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: find.byKey(const ValueKey('row-0')),
          matching: find.text('VantaCode'),
        ),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
    },
    variant: TargetPlatformVariant.only(TargetPlatform.iOS),
  );

  testWidgets(
    'VantaCode opens its OpenAI-compatible defaults from the iOS provider list',
    (tester) async {
      final settings = await _mountProviders(tester);
      await tester.tap(find.text('VantaCode'));
      await tester.pumpAndSettle();

      expect(find.byType(ProviderDetailPage), findsOneWidget);
      final page = tester.widget<ProviderDetailPage>(
        find.byType(ProviderDetailPage),
      );
      expect(page.keyName, 'VantaCode');
      final field = tester.widget<ProviderBaseUrlField>(
        find.byType(ProviderBaseUrlField),
      );
      expect(field.editor.controller.text, 'https://vanta.loc.cc/v1');
      expect(field.defaultBaseUrl, 'https://vanta.loc.cc/v1');
      expect(field.config.baseUrl, 'https://vanta.loc.cc/v1');
      expect(field.config.providerType, ProviderKind.openai);
      expect(field.config.chatPath, '/chat/completions');
      expect(field.config.useResponseApi, isFalse);
      expect(field.config.enabled, isFalse);
      expect(field.config.apiKey, isEmpty);
      expect(field.config.models, isEmpty);
      final l10n = AppLocalizations.of(
        tester.element(find.byType(ProviderDetailPage)),
      )!;
      final enabledSwitch = tester.widget<IosSwitch>(
        find.byWidgetPredicate(
          (widget) =>
              widget is IosSwitch &&
              widget.semanticLabel == l10n.providerDetailPageEnabledTitle,
        ),
      );
      expect(enabledSwitch.value, isFalse);
      expect(settings.providerConfigs.containsKey('VantaCode'), isFalse);
      expect(tester.takeException(), isNull);
    },
    variant: TargetPlatformVariant.only(TargetPlatform.iOS),
  );

  testWidgets(
    'saved VantaCode configuration appears once and keeps the saved order',
    (tester) async {
      final saved = ProviderConfig.defaultsFor('VantaCode').copyWith(
        name: 'My VantaCode',
        enabled: true,
        baseUrl: 'https://example.test/v1',
        apiKey: 'test-key',
        useResponseApi: true,
        models: const ['model-a'],
      );
      final settings = await _mountProviders(
        tester,
        initial: {
          'provider_configs_v1': jsonEncode({'VantaCode': saved.toJson()}),
          'providers_order_v1': ['OpenAI', 'VantaCode'],
        },
      );
      final row = find.byKey(const ValueKey('VantaCode'));

      expect(row, findsOneWidget);
      final l10n = AppLocalizations.of(tester.element(row))!;
      expect(find.text('My VantaCode'), findsOneWidget);
      expect(
        find.descendant(
          of: row,
          matching: find.text(l10n.providersPageEnabledStatus),
        ),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: find.byKey(const ValueKey('row-0')),
          matching: find.text('OpenAI'),
        ),
        findsOneWidget,
      );
      expect(
        find.descendant(
          of: find.byKey(const ValueKey('row-1')),
          matching: find.text('My VantaCode'),
        ),
        findsOneWidget,
      );
      expect(settings.getProviderConfig('VantaCode').toJson(), saved.toJson());
      expect(settings.providersOrder.take(2), ['OpenAI', 'VantaCode']);
      expect(tester.takeException(), isNull);
    },
    variant: TargetPlatformVariant.only(TargetPlatform.iOS),
  );
}
