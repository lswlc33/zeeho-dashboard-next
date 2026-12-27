// Source-only regression for the migrated external-device display; no platform, account, or vehicle access.
// Pass audited OPS extracts to runExternalDeviceDisplayFeedbackContract({ page, legacyActions, legacyButton, legacyTelemetry, identity }).
// The CLI reads only JSON from stdin so callers can supply content collected by the approved file APIs.
import assert from 'node:assert/strict';

export function runExternalDeviceDisplayFeedbackContract({ page, legacyActions, legacyButton, legacyTelemetry, identity }) {
  const checks = [];
  function test(name, run) { run(); checks.push(name); }
  for (const [name, source] of Object.entries({ page, legacyActions, legacyButton, legacyTelemetry, identity })) {
    assert.equal(typeof source, 'string', name + ' source extract is required');
  }

  test('compact secondary actions match the read-only legacy page', () => {
    assert.match(legacyActions, /SmallSecondaryButton\(stringResource\(if \(disconnected\)/);
    assert.match(legacyActions, /SmallSecondaryButton\(stringResource\(R\.string\.cext_forget_short\)/);
    assert.match(legacyActions, /SmallSecondaryButton\(stringResource\(scanActionLabel\)/);
    for (const pattern of [/minWidth = 0\.dp/, /minHeight = 32\.dp/, /cornerRadius = 16\.dp/,
      /insideMargin = PaddingValues\(horizontal = 12\.dp, vertical = 4\.dp\)/, /colorScheme\.secondaryButton/]) {
      assert.match(legacyButton, pattern);
      assert.match(page, pattern);
    }
    assert.ok((page.match(/AndroidDeviceExternalActionButton\(/g) ?? []).length >= 4,
      'remembered-device and scan actions use the compact helper');
    assert.doesNotMatch(page, /TextButton\(text = stringResource\((?:if \(disconnected\)|label)/);
  });

  test('confirmation draft survives focus changes and scan updates', () => {
    for (const field of ['candidate', 'forget', 'family', 'secret']) {
      assert.match(page, new RegExp('var ' + field + ' by remember \\{ mutableStateOf'));
    }
    const reset = page.match(/LaunchedEffect\(snapshot\.vehicleAvailable\) \{[^}]*\}/)?.[0];
    assert.ok(reset, 'vehicle availability still clears stale dialogs');
    assert.match(reset, /!snapshot\.vehicleAvailable/);
    assert.doesNotMatch(reset, /host\.foreground/);
    assert.doesNotMatch(page, /rememberSaveable|remember\(host\)/,
      'the matching code is not saved and changing snapshots do not reset form state');
  });

  test('connect and forget confirmations reject expired devices', () => {
    assert.match(page, /show = candidate != null && snapshot\.vehicleAvailable/);
    assert.match(page, /candidate\?\.let \{ chosen -> snapshot\.devices\.any \{ it\.id == chosen\.id \} \} == true/);
    assert.match(page, /candidate\?\.takeIf \{ current ->[\s\S]*?snapshot\.devices\.any \{ it\.id == current\.id \}/);
    assert.match(page, /forget == snapshot\.remembered\?\.id/);
    assert.match(page, /snapshot\.remembered\?\.id == id/);
    assert.match(page, /enabled = host\.foreground && snapshot\.vehicleAvailable && snapshot\.remembered\?\.id == remembered\.id/);
  });

  test('permissions and device actions remain explicit and external-only', () => {
    const actions = [...page.matchAll(/DeviceHostAction\.(\w+)/g)].map((match) => match[1]);
    assert.deepEqual([...new Set(actions)].sort(), [
      'ExternalConnect', 'ExternalDisconnect', 'ExternalForget', 'ExternalPermissionSettings',
      'ExternalRetry', 'ExternalScan', 'ExternalStopScan',
    ].sort());
    const connectConfirmation = page.slice(page.indexOf('positive = DialogButtonBarAction(stringResource(Res.string.device_parity_cext_connect_remember)'), page.indexOf('CouiOverlayDialog(show = forget'));
    assert.match(connectConfirmation, /if \(chosen != null\) \{[\s\S]*?feedback\.host\(DeviceHostAction\.ExternalConnect/);
    assert.match(page, /if \(host\.foreground && snapshot\.bluetoothSupported\) \{[\s\S]*?ExternalStopScan[\s\S]*?ExternalScan/);
    assert.match(page, /DeviceHostAction\.ExternalPermissionSettings, emptyMap\(\)/);
    assert.doesNotMatch(page, /InductivePair|ControllerWrite|GaugeConnect|GaugeFormula|VehicleWrite/);
    const reset = page.match(/LaunchedEffect\(snapshot\.vehicleAvailable\) \{[^}]*\}/)?.[0] ?? '';
    assert.doesNotMatch(reset, /DeviceHostAction/);
  });

  test('telemetry remains read-only with the legacy three-column grid', () => {
    const telemetry = page.match(/internal fun AndroidDeviceExternalTelemetry\([\s\S]*?^\}/m)?.[0];
    assert.ok(telemetry, 'KMP telemetry renderer is present');
    assert.match(telemetry, /values\.chunked\(3\)/);
    assert.match(legacyTelemetry, /values\.chunked\(3\)/);
    assert.match(telemetry, /style = COUITheme\.textStyles\.bodyXS,\s+color = COUITheme\.colorScheme\.labelSecondary, textAlign = TextAlign\.End, maxLines = 2/);
    assert.match(legacyTelemetry, /textAlign = TextAlign\.End,\s+color = COUITheme\.colorScheme\.labelSecondary, maxLines = 2/);
    assert.match(telemetry, /Text\(stringResource\(label\), style = COUITheme\.textStyles\.bodyXS/);
    assert.match(legacyTelemetry, /Text\(stringResource\(label\), style = COUITheme\.textStyles\.bodyXS/);
    assert.match(telemetry, /snapshot\.stale/);
    assert.doesNotMatch(telemetry, /lastDataAtMs|lastDataLabel|device_acceptance_cext_last_data|device_acceptance_cext_sign_note|device_acceptance_cext_stale|device_acceptance_cext_no_data/);
    assert.doesNotMatch(legacyTelemetry, /lastDataAtMs|cext_last_data|cext_sign_note|cext_stale|cext_no_data/);
    assert.doesNotMatch(telemetry, /DeviceHostAction|feedback\.host|DeviceHostCommand/);
  });

  test('owner, VIN, and identity epochs remain captured by the page caller', () => {
    assert.match(identity, /key\(route, identity, observed\?\.accountEpoch, observed\?\.vehicleEpoch/);
    assert.match(identity, /if \(identity != null\) port\?\.open\(identity, route\)/);
    assert.match(identity, /state\.accountsLoaded/);
    assert.match(identity, /identity\.accountId == account\.id/);
    assert.match(identity, /identity\.ownerAccountId == owner\.id/);
    assert.match(identity, /identity\.vin == vehicle\.vin/);
    assert.match(identity, /identity\.accountEpoch == state\.accountEpoch && identity\.vehicleEpoch == state\.vehicleEpoch/);
  });

  return {
    passed: checks.length,
    checks,
    coverage: 'OPS-fed source assertions and layout comparison only; no Gradle, Android rendering, real account, Bluetooth or vehicle validation.',
  };
}

if (process.argv[1]?.endsWith('coui-external-device-display-feedback.mjs')) {
  let input = '';
  for await (const chunk of process.stdin) input += chunk;
  console.log(JSON.stringify(runExternalDeviceDisplayFeedbackContract(JSON.parse(input)), null, 2));
}
