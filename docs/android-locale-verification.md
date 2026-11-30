# Android language fallback verification

## Root cause

The app keeps Chinese text in the unqualified values/ resources and English text in values-en/. With a mixed Android locale list such as zh-CN,en-US, Android can skip an unqualified default resource while matching the later English-qualified resource. The old isolated build therefore displayed English even though Chinese was first. No application LocaleManager, AppCompat locale override, or preference-based language switch was found.

## Repair

- [Module build script](../app-shell/webnext/build.gradle.kts) registers a cacheable GenerateChineseLocaleResources task.

- The task parses the existing Chinese src/main/res/values/*.xml files and emits generated text resources for values-zh and values-b+zh+Hant; it copies strings, plurals, and string arrays, skips translatable="false", and preserves existing Chinese text as the source of truth.

- Every Android variant attaches the generated directory through androidComponents.onVariants.

- androidResources.localeFilters retains zh and en and explicitly keeps b+zh+Hant. The first repaired APK contained only zh until this was added; the explicit Hant filter is required for zh-TW and zh-HK matching.

- English resources remain unchanged and are still selected when English is first.

The generator reported 4,007 Chinese text resources. Independent inventory of all 143 source XML files found 4,007 default keys (4,004 strings and 3 plurals), 3,002 English keys (2,999 strings and 3 plurals), no English-only keys, and no duplicates. Hant uses the existing Simplified Chinese text as a fallback; this change does not add a Traditional Chinese translation.

## Emulator evidence

Device: isolated .legacyprobe package on desktop emulator-5554, Android 15/API 35. The baseline APK was built before production resource generation and installed as a separate application ID.

Baseline tagged run baseline-zh-selection-20261201: 11 locale cases, 220 text assertions plus 4 integrity assertions; 5 mixed Chinese-first cases failed, 100 text assertions returned English. zh-CN alone passed, and English-first cases passed. This reproduces the reported symptom.

Fixed tagged run fixed-final-zh-selection-20261201: 11 cases, 220 text assertions plus 4 integrity assertions, 224 assertions / 0 failures. Chinese-first zh-CN, zh-Hans-CN, zh-TW, zh-HK, and fallback lists containing Chinese all returned Chinese; English-first cases returned English. The original matching before/after report is [locale-fixed-report.txt](../app-shell/build/coui-legacy-probe/locale-fixed-report.txt).

Final optimized-APK verification uses the [isolated resource probe](../test/coui-legacy-probe/debug/java/io/github/lswlc33/zeehowebnext/LocaleResourceCheckActivity.java) to read the installed production package resources without starting its business activity. R8 removed the unused coui_verifying resource, so that one sample was replaced with the live coui_cancel resource; missing resources still fail the test and are never silently skipped. Both final tagged runs passed the same 11 cases and 224 assertions:

- fixed-live-isolation-zh-selection-20261201: [isolated report](../app-shell/build/coui-legacy-probe/locale-fixed-live-report.txt), 0 failures.
- fixed-live-production-ship-zh-selection-20261201: [optimized Ship report](../app-shell/build/coui-legacy-probe/locale-production-ship-report.txt), 0 failures.

The requested locale lists are zh-CN; zh-CN,en-US; zh-Hans-CN,en-US; zh-TW,en-US; zh-HK,en-GB; en-US; en-US,zh-CN; en-GB,zh-CN; fr-FR,zh-CN,en-US; fr-FR,en-US,zh-CN; and ja-JP. Unsupported-only ja-JP uses the existing Chinese default.

AAPT2 inspection of the fixed isolated APK showed both zh and b+zh+Hant configurations and both qualified values for representative keys such as coui_home and coui_settings.

## Build and limits

The isolated fixed probe build completed successfully. Standard Debug, Release, and Ship builds completed with JDK 21 and the repository Android SDK; Release is unsigned when local signing properties are absent and is compile/R8 validation only. The existing [widget/settings contract](../test/coui-widget-settings-contract.mjs) passed 40 checks including bilingual boundaries.

The [APK scanner](../tools/release-inspect.mjs) passed for Ship. Separate dex and resource scans found zero isolated probe classes and zero host-fixture resources. AAPT2 confirmed zh, b+zh+Hant, and en in the optimized APK, and apksigner verified its existing debug certificate.

Preserved [verification APK](../app-shell/build/coui-legacy-probe/几何面板-中文语言修复-验证.apk): io.github.lswlc33.zeehocoui, version 0.11.0 / code 38, 5,623,235 bytes, SHA-256 3a02abe40e7a2ce03212e5378aa5e81d4c50c34669db87ae54f7a9ab753286aa. It is a local Ship verification build, not a published release.

A separate full Compose activity launch produced a timeout and an Android isn't responding dialog; no full-screen screenshot is claimed as UI acceptance. The last ANR reports input dispatch timing out while waiting for focus. Its cause has not been established, and it is not counted as a language test pass. The resource-selection checks above passed independently. Original app-locales were restored to the empty override list. No REDMI, vehicle, or real-account acceptance is claimed. No version bump, release upload, commit, push, or merge was performed for this language fix.