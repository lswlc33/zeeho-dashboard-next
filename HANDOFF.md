# HANDOFF

## Current goal
Continue the requested local-branch integration with `origin/main` as the source of truth, validate the result, build a matching debug APK, and deliver it under `/sdcard/Download/DSH-Go/`. Do not bump the app version or describe this as a formal release.

## Current integration state
- Remote baseline: `origin/main` at `4e0175d6c1ed36e4cb87fb58e549f17a1bfe1f90` (`feat: complete dashboard integration`).
- Isolated integration branch/worktree: `origin-main-integration` at `/tmp/zeeho-origin-main-integration`.
- Local dirty snapshot preserved as branch `local-main-wip-snapshot` at `6f96cfc0`; the original local `main` and root worktree have not been reset or discarded.
- Conflict review kept the origin tile-map/navigation APIs, identity/privacy gates and coordinate conversion. The old local MapLibre implementation, its styles and its tile-map deletions were rejected.
- One narrow route-safety change is staged: invalid custom-drive-mode route text now uses `DrivingModeCode.fromWire(...).takeIf { it.custom }` with `CUSTOM_M1` fallback, rather than throwing through `valueOf`.
- The cherry-pick resolution is staged but not yet finalized as a commit.

## Checks already run
- Passed: `node test/coui-vehicle-settings-contract.mjs` (197 assertions).
- Passed: `node test/coui-projection-navigation-contract.mjs`.
- Passed: `node test/coui-android-media-shared.mjs` (8 tests).
- Passed: `node test/coui-cast-page-wiring.mjs`.
- Passed: `node test/coui-ios-carwithin-contract.mjs` (source checks only).
- Passed: `node tools/coui-third-party-notices.mjs check` (112 unique artifacts, no unresolved entries; runtime/APK verification still false).
- `git diff --cached --check` passed.

## Remaining actions
1. Finalize and review the integration commit and confirm no MapLibre-only projection files/dependency returned.
2. Run `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64 ANDROID_HOME=/opt/android-sdk ./gradlew :webnext:assembleDebug --console=plain` in `app-shell/`.
3. Verify the APK metadata/hash/size, copy it into `/sdcard/Download/DSH-Go/`, and replace this section with final artifact details.
4. Only after validation, finish the authorized remote-main synchronization and report the exact final commit.

## Not verified
No real account, vehicle, physical-device navigation or iOS build was tested. The previous APK from the old local-base worktree is interim and does not represent this origin-based integration.
