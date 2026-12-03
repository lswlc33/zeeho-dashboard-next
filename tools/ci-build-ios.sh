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
    --signing unsigned

[[ -d "$app" ]] || fail "Expected Xcode app is missing: $app."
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
