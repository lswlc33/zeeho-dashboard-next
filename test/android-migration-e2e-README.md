# Isolated Android full migration fixture: destination

This opt-in Kotlin instrumentation exercises real CouiMigrationStore.backupPlan, CouiRepository.importMigration and native account/battery/charge/ride/art consumers. It supplies only an offline throwing network transport for direct repository mode; no migration/history/vault class is stubbed. The real UI mode uses the ordinary CouiMainActivity repository, so lead must disable device network. No source exporter is reimplemented here.

The init script registers Sync task stageMigrationE2eInstrumentation to copy only CouiMigrationE2eInstrumentation.kt into webnext/build/generated/migrationE2eSrc. Both Android test Java/Kotlin roots point only at that generated directory. The repository test directory is never a compiler source root: include filters alone did not isolate unrelated standalone contract Kotlin sources. preDebugAndroidTestBuild and Android test compile tasks depend on staging. Sync removes stale staged files; the explicit flat manifest remains separate.

## Build (lead only)

From this repository's app-shell directory, using its configured JDK/Android SDK:

~~~text
gradlew.bat -I ../test/android-migration-e2e.init.gradle :webnext:assembleDebug :webnext:assembleDebugAndroidTest --console=plain
~~~

Application: io.github.lswlc33.zeehocoui.migrationprobe
Instrumentation APK: io.github.lswlc33.zeehocoui.migrationprobe.test
Runner: io.github.lswlc33.zeehowebnext.CouiMigrationE2eInstrumentation

The explicit init script injects only the flat test Kotlin source and manifest and preserves .migrationprobe suffix. No new standard main/debug source or component is added. Ordinary builds do not include this instrumentation. Check built package IDs before installation. The runner has an exact target package guard and requires offline=true. Use only disposable isolated probes, not installed production data.

## Transfer and recommended sequence

The source runbook produces zeeho-fixture-migration.zip and zeeho-fixture-accounts.json through actual FullExportActivity + DocumentsUI SAF save. Lead pulls those saved source files, computes their hashes, and pushes the unchanged ZIP to both a DocumentsUI-visible Downloads location and the destination external files location. Do not generate a replacement archive on the host.

~~~text
adb -s SERIAL shell am instrument -w -e offline true -e mode prepare io.github.lswlc33.zeehocoui.migrationprobe.test/io.github.lswlc33.zeehowebnext.CouiMigrationE2eInstrumentation
adb -s SERIAL push SOURCE_SAVED_ZIP /sdcard/Android/data/io.github.lswlc33.zeehocoui.migrationprobe/files/zeeho-fixture-migration.zip
adb -s SERIAL push SOURCE_SAVED_ZIP /sdcard/Download/zeeho-fixture-migration.zip
adb -s SERIAL shell am instrument -w -e offline true -e mode ui io.github.lswlc33.zeehocoui.migrationprobe.test/io.github.lswlc33.zeehowebnext.CouiMigrationE2eInstrumentation
adb -s SERIAL push SOURCE_SAVED_JSON /sdcard/Download/zeeho-fixture-accounts.json
adb -s SERIAL shell am instrument -w -e offline true -e mode ui-accounts io.github.lswlc33.zeehocoui.migrationprobe.test/io.github.lswlc33.zeehowebnext.CouiMigrationE2eInstrumentation
adb -s SERIAL shell am instrument -w -e offline true -e mode import io.github.lswlc33.zeehocoui.migrationprobe.test/io.github.lswlc33.zeehowebnext.CouiMigrationE2eInstrumentation
adb -s SERIAL shell am instrument -w -e offline true -e mode verify io.github.lswlc33.zeehocoui.migrationprobe.test/io.github.lswlc33.zeehowebnext.CouiMigrationE2eInstrumentation
~~~

prepare creates the app external files/evidence directories. File transfer is entirely lead-owned. ADB shell access to Android/data depends on device policy; use an equivalent lead-controlled transfer preserving the bytes if needed.

ui with fresh=true is the preferred first import so its screenshot shows a non-imported preview; fresh=true requires an empty account snapshot before opening the migration route. It opens actual CouiMainActivity, records synthetic welcome acceptance for this isolated install, opens settings → recovery/migration, invokes actual OpenDocument, selects the filename, waits for the real preview, clicks the real import confirmation, and checks actual native consumers. It does not deliver a fabricated Activity result. It waits up to 90 seconds for the exact filename to become visible: lead may navigate DocumentsUI to Downloads during that interval. An adb-pushed file is not guaranteed to appear in Recents. filename argument can select another displayed synthetic filename (zeeho-fixture- prefix and matching .zip/.json extension, up to 100 characters). Each UI mode opens an actual preflight, captures the top and scrolled bottom with both Cancel/Import visible, clicks the real Cancel button, requires unchanged business-byte hash and account snapshot, then reopens the same actual OpenDocument for import. Cancellation never calls repository import. After Cancel the runner requires a real target-package accessibility tree with nonempty bounds and visible content, observed with the same structural bounds twice 200 ms apart (15-second bound), before testing that preview controls disappeared. A null/foreign/empty window never counts as cancellation. Reopening and scrolling use fresh stable app-tree snapshots under one 20-second deadline and at most 16 actual scroll actions; transient root loss or temporarily absent scroll nodes consumes time, not scroll attempts. The existing navigation-bar-plus-8dp safeBottom and full clickable-button bounds remain mandatory. The generic wait retains the successful observation instead of invoking its predicate again after success. The 2026-11-30 cold-user rerun passed ui and ui-accounts in both light and dark mode with these helper timing changes; the original strict navigation-bar-plus-8dp boundary was retained. Both runs require the actual localized success-message prefix rather than merely a generic status card, which also appears on failure.

import then reads the same transferred source ZIP with real backupPlan and applies via real repository. It checks the same semantic consumer snapshot after a second import, verifies unchanged transferred ZIP SHA-256, refuses a deliberately truncated copy, and invokes the interrupted-journal recovery test described below. Direct native mode can run before UI when debugging compilation/storage, but then UI preview may indicate existing data and UI mode alone does not prove first-import counts.

ui-accounts must run after successful full ZIP import. It selects zeeho-fixture-accounts.json by actual OpenDocument (filename can choose a dark suffixed JSON), runs the same real preview/cancel/reopen/apply route, requires REAL_UI_ACCOUNTS_IMPORT_SUCCESS, and compares before/after full native history/art semantics plus CouiAccountStorage.Snapshot.hasSameContentAs. JSON is not required to contain full ZIP history counts; its successful account merge must preserve the already imported account memberships/selection and all full native consumers. Additional modes: verify (native consumers only), corrupt (preflight refusal), rollback (recovery only). dark=true requests application night mode on Android 12+; rerun ui in light/dark and review screenshots. offline=true acknowledges that the lead disabled network; it does not disable radios.

## Required consumer assertions

The source fixture has exactly one synthetic owner and two synthetic vehicles. The plan must be full ZIP with one account, at least four battery samples, one charge session, one ride, and a material or retained custom style. The material alternative is parenthesized and cannot bypass history assertions.

Native assertions use CouiAccountStorage.load, NativeStore.vehicleSession, BatteryHistory.chargeSamples, ChargeLog.historySnapshot, RideStore.recordsSnapshot and CouiVehicleArtStore.read/stream. They require the synthetic owner, selected current vehicle and route, two current-v4 and two source-decrypted-v3 battery points, one ended charge boundary, one ride, a decodable PNG from source IndexedDB, and custom native vehicle style. The original v3 ciphertext is decrypted by the real source exporter under its own real Android Keystore; the destination consumes the migrated portable data.

The duplicate-import check compares semantic account/selection/history/art state, not incidental log timestamps. It still checks every exported category and every native reader, generates a real decodable native widget PNG, and requires duplicate import to preserve consumer semantics and the generated projection. A legacy widget_car_custom_*.png entry is optional: when present, its original image must differ from the generated projection and remain privately retained; widget=true explicitly requires a legacy source widget. The current cold source has no legacy widget, so preservation of a legacy widget image is not covered by this run. Real RideStore.parse may append its exact recovery marker only once to an unchanged original record prefix; extra edits remain rejected. Corrupt refusal compares destination business file/PanelStore/style-preference hashes and account state and requires no orphan transaction.

## Rollback coverage and limits

rollback is an explicitly synthetic interrupted-journal fixture. After a valid import it copies one real battery file into the production journal backup location, writes the production uncommitted journal schema, alters that battery file with FIX bytes, calls real CouiMigrationStore.recover, then requires complete business-byte restoration, journal removal and passing native consumers.

This exercises the real startup recovery/restore path. It does **not** inject an I/O failure halfway through repository.apply, prove every rollback category, or replace importer logic. The corrupt ZIP test proves refusal before apply and preservation; it is not described as a mid-commit rollback.

## Evidence and execution status

UI screenshots are written to the destination probe cache/android-migration-e2e directory and duplicated to getExternalFilesDir(null)/android-migration-e2e for ADB extraction: target-migration-page, target-open-document, target-preview, target-preview-bottom, target-cancelled, target-confirm-bottom and target-applied, with -light.png or -dark.png suffix. JSON equivalents use target-accounts- instead of target-. preview-bottom and confirm-bottom are actual scrolled viewport captures; both real action buttons must be visible in the first before cancellation. Lead extracts and inspects them; filenames alone are not visual proof. The runner emits fixed PASS codes/FAIL class or assertion code, never source dumps. Success ends INSTRUMENTATION_CODE: 0; nonzero is failure.

The latest lead-owned run used only emulator-5592, new Android user 10, and io.github.lswlc33.zeehocoui.migrationprobe, on base 23092926267dba4c3f18ad564f46bdd1118720dc (34 / 0.8.1) plus the empty-account home gear fix opening the existing appSettingsSheet and cm_title → recovery route. The first light ui run used fresh=true from no accounts, selected the actual old-source SAF ZIP, cancelled without business-byte/account changes, reopened the same document and applied it; it ended INSTRUMENTATION_CODE: 0 with all native consumers passing. The dark ZIP repeat and light/dark ui-accounts runs also ended code 0, with full native semantics preserved. The complete native import rerun ended code 0 after the harness stopped assuming that every valid source ZIP contains an optional legacy widget. Its earlier NoSuchElement failure occurred before apply and is not counted as a pass. User 0 failures are not reused as cold-user evidence.

The cold-user evidence inventory contains 28 PNGs in [android-migration-e2e](../../_work/android-migration-target-evidence/cold-user10-20261130/android-migration-e2e/). Inventory is not visual acceptance: the independent reviewer opened only the six named dark ZIP and light/dark account preview-bottom/applied images; lead separately reviewed the three light ZIP migration-page/preview-bottom/applied images. Exact image hashes, source-file hashes and review findings are in the [verification record](../docs/android-migration-verification.md). Lead owns Gradle, installation, ADB, ordinary-build isolation checks and final acceptance. If the platform DocumentsUI tree differs, calibrate the isolated accessibility selectors without adding production bypasses. Source origin continuity and source-byte preservation are checked separately by the matching source probe. The old Android Main still has an unpassed 5-second GPU drawing/dispatch timeout gate; neither end-to-end acceptance nor release readiness is claimed. Android dual-channel publication is authorized, but no new version has been assigned and no new artifact has been published.
