#!/bin/bash
set -euo pipefail

# Build locally on macOS too; publishing belongs exclusively to the workflow.
# No Apple account, signing material, Android key or map secret is needed.
fail() { printf 'error: %s\n' "$*" >&2; exit 69; }
if [[ "${1:-}" == --help || "${1:-}" == -h ]]; then
    printf '%s\n' 'Usage: bash tools/ci-build-ios.sh' \
        'Requires macOS, full Xcode, JDK 21, Python 3 and zip. Builds Release/iphoneos unsigned; never publishes.' \
        'Outputs ios-shell/build/ci/unsigned-*/ZeehoCouiApp-unsigned.ipa.'
    exit 0
fi
[[ $# -eq 0 ]] || fail "Unknown argument: $1 (see --help)."
[[ "$(uname -s)" == Darwin ]] || fail "Unsigned IPA requires macOS with full Xcode; no iOS compilation was attempted."
for tool in xcodebuild xcrun java python3 zip ditto; do
    command -v "$tool" >/dev/null || fail "Required build tool is missing: $tool."
done

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_root="$repository_root/ios-shell/build/ci"
mkdir -p "$output_root"
# A fresh directory avoids stale products or replacing a previous local IPA.
output_directory="$(mktemp -d "$output_root/unsigned-XXXXXXXX")"
derived_data="$output_directory/DerivedData"
app="$derived_data/Build/Products/Release-iphoneos/ZeehoCouiApp.app"
ipa="$output_directory/ZeehoCouiApp-unsigned.ipa"

# The committed Xcode phase calls embedAndSignAppleFrameworkForXcode once.
# That task builds the configured static Release framework and Compose 1.11.1
# attaches syncComposeResourcesForIos; do not prebuild another framework here.
# The host script disables signing and verifies the app, widgets and resources.
bash "$repository_root/ios-shell/scripts/build-ios.sh" \
    --configuration Release \
    --sdk iphoneos \
    --destination 'generic/platform=iOS' \
    --derived-data "$derived_data" \
    --signing unsigned \
    --setting DEBUG_INFORMATION_FORMAT=dwarf \
    --setting ENABLE_DEBUG_SYMBOLS=NO \
    --setting COMPILER_INDEX_STORE_ENABLE=NO

[[ -d "$app" ]] || fail "Expected Xcode app is missing: $app."

# Both GitHub Actions channels carry CI identity: prerelease test builds and 正式版 release
# builds. The injected channel decides which published builds an installed app accepts.
# Local builds keep the repository plist untouched and therefore retain the original behavior.
update_channel=""
case "${RELEASE_CHANNEL:-}" in
    prerelease|release) update_channel="$RELEASE_CHANNEL" ;;
esac
if [[ "${GITHUB_ACTIONS:-false}" == "true" && -n "$update_channel" ]]; then
    plist="$app/Info.plist"
    [[ -f "$plist" ]] || fail "Built app plist is missing: $plist."
    version_name="$(sed -n 's/^webnext.versionName=//p' "$repository_root/app-shell/gradle.properties" | head -n 1)"
    version_code="$(sed -n 's/^webnext.versionCode=//p' "$repository_root/app-shell/gradle.properties" | head -n 1)"
    run_id="${GITHUB_RUN_ID:-}"
    run_attempt="${GITHUB_RUN_ATTEMPT:-}"
    commit="${GITHUB_SHA:-}"
    [[ "$version_name" =~ ^[0-9][A-Za-z0-9._+-]{0,79}$ ]] || fail "Invalid iOS version name in app-shell/gradle.properties."
    [[ "$version_code" =~ ^[1-9][0-9]{0,9}$ ]] || fail "Invalid iOS version code in app-shell/gradle.properties."
    (( 10#$version_code <= 2100000000 )) || fail "iOS version code exceeds the supported update metadata range."
    [[ "$run_id" =~ ^[1-9][0-9]{0,18}$ ]] || fail "GITHUB_RUN_ID is missing or invalid."
    [[ "$run_attempt" =~ ^[1-9][0-9]{0,8}$ ]] || fail "GITHUB_RUN_ATTEMPT is missing or invalid."
    [[ "$commit" =~ ^[a-f0-9]{40}$ ]] || fail "GITHUB_SHA is missing or invalid."
    plist_set() {
        local key="$1" value="$2"
        /usr/libexec/PlistBuddy -c "Delete :$key" "$plist" >/dev/null 2>&1 || true
        /usr/libexec/PlistBuddy -c "Add :$key string $value" "$plist" >/dev/null
    }
    plist_set ZeehoUpdateChannel "$update_channel"
    plist_set ZeehoCiRunId "$run_id"
    plist_set ZeehoCiRunAttempt "$run_attempt"
    plist_set ZeehoCiCommit "$commit"
    plist_set ZeehoCiVersionCode "$version_code"
    plist_set ZeehoCiVersionName "$version_name"
fi

# CarPlay MFi identity files are Xcode bundle resources in ios-shell/ZeehoCouiApp/CarPlay.

mkdir -p "$output_directory/Payload"
ditto "$app" "$output_directory/Payload/ZeehoCouiApp.app"
(
    cd "$output_directory"
    # Store bundle permissions and symlinks, with Payload at the archive root.
    zip -qry "$ipa" Payload
)
[[ -s "$ipa" ]] || fail "IPA packaging produced no data."
printf 'Unsigned IPA: %s\n' "$ipa"
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    printf 'ipa_path=%s\n' "$ipa" >> "$GITHUB_OUTPUT"
fi
