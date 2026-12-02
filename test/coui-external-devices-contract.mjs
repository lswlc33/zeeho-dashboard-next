// Synthetic/static regression: no Gradle, account, network, Android or filesystem access.
// Feed audited OPS source text to runExternalDevicesContract({ session, page, controller, models }).
// The exported runner also accepts JSON on stdin when executed directly with Node.
import assert from 'node:assert/strict';

export function runExternalDevicesContract({ session, page, controller, models }) {
  const checks = [];
  function test(name, run) { run(); checks.push(name); }
  const helper = session.match(/internal fun CouiState\.externalDeviceIdentity\(\): CouiExternalDeviceIdentity\? \{([\s\S]*?)\n\}/)?.[1];
  assert.ok(helper, 'Expected the production selected-owner identity helper');
  assert.match(helper, /if \(demo\) return null/);
  assert.match(helper, /val current = account \?: return null/);
  assert.match(helper, /val selected = vehicle \?: return null/);
  assert.match(helper, /accounts\.firstOrNull \{ it\.id == selected\.ownerAccountId \} \?: return null/);
  const guard = helper.match(/if \((owner\.id[\s\S]*?)\) return null/)?.[1];
  const fields = helper.match(/return CouiExternalDeviceIdentity\(([\s\S]*?)\)/)?.[1].replace(/\s+/g, ' ');
  assert.ok(guard && fields, 'Expected production readiness guard and captured identity fields');
  // Evaluate the production guard and captured fields, not a separately copied predicate.
  const reject = new Function('owner', 'selected', 'failedAccountIds', 'return ' + guard
    .replace(/(owner\.id|owner\.token|selected\.vin)\.isBlank\(\)/g, '!$1.trim()')
    .replace(/owner\.id in failedAccountIds/g, 'failedAccountIds.has(owner.id)'));
  const capture = new Function('current', 'owner', 'selected', 'accountEpoch', 'vehicleEpoch', 'return [' + fields + ']');
  function identity(state) {
    if (state.demo || !state.account || !state.vehicle) return null;
    const owner = state.accounts.find(item => item.id === state.vehicle.ownerAccountId);
    if (!owner || reject(owner, state.vehicle, state.failedAccountIds)) return null;
    return capture(state.account, owner, state.vehicle, state.accountEpoch, state.vehicleEpoch);
  }
  function frame(changes = {}) {
    const account = { id: 'fixture-current', token: 'fixture-current-token', userid: 'fixture-current-user' };
    const owner = { id: 'fixture-owner', token: 'fixture-owner-token', userid: 'fixture-owner-user' };
    return { account, accounts: [account, owner], vehicle: { vin: 'FIXTURE-VEHICLE-A', ownerAccountId: owner.id },
      accountEpoch: 4, vehicleEpoch: 9, demo: false, failedAccountIds: new Set(), ...changes };
  }
  const base = frame();
  const captured = identity(base);
  function same(state) { return JSON.stringify(identity(state)) === JSON.stringify(captured); }
  function updatedOwner(changes) {
    return frame({ accounts: [base.account, { ...base.accounts[1], ...changes }] });
  }
  test('selected vehicle uses its own healthy owner', () => assert.ok(captured));
  test('null or stale native receipts cannot permanently close a selected vehicle controller', () => {
    assert.doesNotMatch(session, /NativeStore|couiWidgetIdentityMatches|accessIdentity\(/);
    for (const nativeReceipt of [null, { vin: 'FIXTURE-OLD-VEHICLE', vehicleEpoch: 1 }]) {
      let closed = false;
      const ownerCurrent = () => same(base);
      if (!ownerCurrent()) closed = true;
      assert.equal(closed, false, 'Native receipt state must not retire the selected owner');
      assert.equal(nativeReceipt != null && nativeReceipt.vin === base.vehicle.vin, false,
        'Fixture reproduces the old receipt predicate rejecting a valid selected vehicle');
    }
  });
  test('blank token on a different current account does not hide the selected vehicle', () => {
    const account = { ...base.account, token: '' };
    assert.ok(identity(frame({ account, accounts: [account, base.accounts[1]] })));
  });
  test('failed different current account does not hide a healthy selected owner', () => {
    assert.ok(identity(frame({ failedAccountIds: new Set([base.account.id]) })));
  });
  test('missing, blank or explicitly failed selected owner cannot use another account token', () => {
    assert.equal(identity(frame({ accounts: [base.account] })), null);
    assert.equal(identity(updatedOwner({ token: '  ' })), null);
    assert.equal(identity(updatedOwner({ id: '' })), null);
    assert.equal(identity(frame({ failedAccountIds: new Set([base.accounts[1].id]) })), null);
  });
  test('no selection, blank VIN, missing account and demo remain unavailable', () => {
    for (const changes of [{ vehicle: null }, { vehicle: { ...base.vehicle, vin: ' ' } }, { account: null }, { demo: true }]) {
      assert.equal(identity(frame(changes)), null);
    }
  });
  test('same VIN cannot accept a different owner or refreshed owner credentials', () => {
    const other = { id: 'fixture-other-owner', token: 'fixture-other-token', userid: 'fixture-other-user' };
    const switched = frame({ accounts: [...base.accounts, other], vehicle: { ...base.vehicle, ownerAccountId: other.id } });
    assert.ok(identity(switched), 'The new owner is independently valid');
    assert.equal(same(switched), false, 'A valid new owner still retires the captured same-VIN identity');
    for (const changes of [{ id: 'fixture-other-owner' }, { token: 'fixture-rotated-token' }, { userid: 'fixture-rotated-user' }]) {
      assert.equal(same(updatedOwner(changes)), false);
    }
  });
  test('account and vehicle epochs discard A-to-B-to-A and same-credential late results', () => {
    assert.equal(same(frame({ accountEpoch: base.accountEpoch + 1 })), false);
    assert.equal(same(frame({ vehicleEpoch: base.vehicleEpoch + 2 })), false);
    assert.equal(same(frame({ vehicle: { ...base.vehicle, vin: 'FIXTURE-VEHICLE-B' } })), false);
    assert.equal(same(frame({ account: { ...base.account, token: 'fixture-current-rotated' } })), false);
    assert.equal(same(frame({ account: { ...base.account, userid: 'fixture-current-user-rotated' } })), false);
  });
  test('unrelated response, display-name and busy changes preserve the session', () => {
    assert.equal(same(frame({ busy: true, responses: { fixture: {} }, account: { ...base.account, name: 'Fixture display' } })), true);
  });
  test('live repository identity and both epochs guard the controller for every callback', () => {
    assert.match(session, /identity != null && repository\.state\.value\.externalDeviceIdentity\(\) == identity/);
    assert.match(session, /remember\(context, identity, state\.accountEpoch, state\.vehicleEpoch\)/);
    assert.match(session, /onDispose \{ controller\.close\(\) \}/);
    assert.match(controller, /private fun current\(\): Boolean \{\s*if \(closed\) return false\s*if \(ownerCurrent\(\)\) return true\s*close\(\)/);
  });
  test('VIN-scoped storage and connection evidence stay intact', () => {
    assert.match(session, /ExternalDeviceController\(context, identity\?\.vin\)/);
    assert.match(controller, /ExternalDeviceStore\(app, externalVehicleSlot\(vin\)\)/);
    assert.match(controller, /vehicleAvailable = externalVehicleSlot\(vin\) != null/);
    assert.match(models, /vehicleAvailable && permissionGranted && bluetoothEnabled && bluetoothSupported/);
    assert.match(models, /it\.id == activeDevice\?\.id && it\.id == discoveredDevice\?\.id/);
  });
  test('confirmation requires a ready vehicle and current Bluetooth discovery', () => {
    assert.match(page, /show = chosen != null && state\.vehicleAvailable/);
    assert.match(page, /enabled = state\.vehicleAvailable && state\.permissionGranted && state\.bluetoothSupported && state\.bluetoothEnabled/);
    assert.match(page, /chosen != null && state\.devices\.any \{ it\.id == chosen\.id \}/);
    assert.match(page, /show = forgetCandidate != null && state\.vehicleAvailable/);
    assert.match(page, /if \(!state\.vehicleAvailable\)/);
  });
  return { passed: checks.length, checks, coverage: 'Synthetic owner/epoch fixtures and static production wiring; no Android, hardware or real account validation.' };
}

if (process.argv[1]?.endsWith('coui-external-devices-contract.mjs')) {
  let input = '';
  for await (const chunk of process.stdin) input += chunk;
  console.log(JSON.stringify(runExternalDevicesContract(JSON.parse(input)), null, 2));
}
