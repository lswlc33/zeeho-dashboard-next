#!/bin/bash
set -euo pipefail

fail() { printf 'error: %s\n' "$*" >&2; exit 69; }
[[ "$(uname -s)" == Darwin ]] || fail "ZeehoCoui iOS framework requires macOS with full Xcode; no framework was built."
command -v xcodebuild >/dev/null || fail "xcodebuild is missing; install and select full Xcode."
command -v xcrun >/dev/null || fail "xcrun is missing; install and select full Xcode."
xcodebuild -version

for variable in SRCROOT CONFIGURATION SDK_NAME ARCHS BUILT_PRODUCTS_DIR TARGET_BUILD_DIR FRAMEWORKS_FOLDER_PATH UNLOCALIZED_RESOURCES_FOLDER_PATH; do
    [[ -n "${!variable:-}" ]] || fail "Missing Xcode build environment: $variable. Run the shared Xcode scheme, not this phase directly."
done
case "$CONFIGURATION" in Debug|Release) ;; *) fail "Unsupported CONFIGURATION: $CONFIGURATION (expected Debug or Release)." ;; esac
case "$SDK_NAME" in iphoneos*|iphonesimulator*) ;; *) fail "Unsupported iOS SDK: $SDK_NAME." ;; esac
for arch in $ARCHS; do
    [[ "$arch" == arm64 ]] || fail "Only arm64 iOS device/simulator targets are configured; unsupported architecture: $arch."
done
xcrun --sdk "$SDK_NAME" --show-sdk-path >/dev/null
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
command -v java >/dev/null || fail "A JDK is required by Gradle (JDK 21 recommended); configure JAVA_HOME."

repository_root="$(cd "$SRCROOT/.." && pwd)"
gradle_root="$repository_root/app-shell"
[[ -f "$gradle_root/gradlew" ]] || fail "Gradle wrapper not found at app-shell/gradlew."
cd "$gradle_root"
# Preserve the Xcode environment. Kotlin chooses the actual device/simulator target;
# Compose 1.11.1 attaches syncComposeResourcesForIos to this same task automatically.
/bin/bash ./gradlew :composeApp:embedAndSignAppleFrameworkForXcode --console=plain

framework="$gradle_root/composeApp/build/xcode-frameworks/$CONFIGURATION/$SDK_NAME/ZeehoCoui.framework"
[[ -f "$framework/ZeehoCoui" ]] || fail "Gradle completed without the expected ZeehoCoui framework: $framework."
resources="$BUILT_PRODUCTS_DIR/$UNLOCALIZED_RESOURCES_FOLDER_PATH/compose-resources"
[[ -d "$resources" ]] || fail "Compose resources were not synchronized into the app: $resources."
[[ -n "$(find "$resources" -type f -print -quit)" ]] || fail "Compose resource directory is empty: $resources."
printf 'Verified shared framework and Compose resource directory for %s / %s.\n' "$CONFIGURATION" "$SDK_NAME"
