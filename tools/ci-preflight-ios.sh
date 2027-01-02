#!/bin/bash
set -euo pipefail

# Fail in ~1 minute on errors that would otherwise surface only after the
# ~40 minute Kotlin/Native + Xcode build. Static source parsing only: it does NOT
# prove the app compiles, links, signs or behaves correctly.
fail() { printf 'error: %s\n' "$*" >&2; exit 69; }
if [[ "${1:-}" == --help || "${1:-}" == -h ]]; then
    printf '%s\n' 'Usage: bash tools/ci-preflight-ios.sh' \
        'Parses every Swift file, lints every property list and checks the single AppShortcutsProvider rule.' \
        'Requires macOS with Xcode for the Swift parse step; exits 0 with a skip notice elsewhere.'
    exit 0
fi
[[ $# -eq 0 ]] || fail "Unknown argument: $1 (see --help)."

repository_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ios_root="$repository_root/ios-shell"

bash "$ios_root/scripts/verify-widget-tests.sh" --self-test

# Contract-level checks run everywhere; they are the ones that catch the rules
# Apple only enforces at the very end of a full build.
if command -v node >/dev/null; then
    node "$repository_root/tools/widget-studio-catalog.mjs"
    node "$ios_root/Tests/native-port-contract.mjs"
    node "$ios_root/Tests/widget-layout-contract.mjs"
    node "$ios_root/Tests/widget-fetch-contract.mjs"
    node "$ios_root/Tests/cast-wire-contract.mjs"
    node "$ios_root/Tests/broadcast-upload-contract.mjs"
else
    printf 'preflight: node is missing, skipping the static contract test\n' >&2
fi

if [[ "$(uname -s)" != Darwin ]] || ! command -v xcrun >/dev/null; then
    printf 'preflight: Swift parse skipped (needs macOS + Xcode)\n'
    exit 0
fi

sdk_path="$(xcrun --sdk iphoneos --show-sdk-path)"
swift_files=()
while IFS= read -r file; do swift_files+=("$file"); done < <(find "$ios_root" -name '*.swift' -not -path '*/build/*' -not -path '*/DerivedData/*' | sort)
[[ ${#swift_files[@]} -gt 0 ]] || fail "No Swift source files were found under ios-shell."
# -parse is syntax only (no type checking, no module loading); one frontend call keeps it fast.
xcrun --sdk iphoneos swiftc -parse -sdk "$sdk_path" -target arm64-apple-ios15.0 "${swift_files[@]}" \
    || fail "Swift parsing failed (${#swift_files[@]} files checked)."
printf 'preflight: parsed %s Swift files\n' "${#swift_files[@]}"

plists=()
while IFS= read -r file; do plists+=("$file"); done < <(find "$ios_root" -name 'Info.plist' -o -name '*.entitlements' -o -name '*.xcprivacy' | grep -v '/build/' | sort)
if [[ ${#plists[@]} -gt 0 ]]; then
    for plist in "${plists[@]}"; do
        plutil -lint "$plist" >/dev/null || fail "Malformed property list: ${plist#"$repository_root"/}"
    done
    printf 'preflight: linted %s property lists\n' "${#plists[@]}"
fi
printf 'preflight: static checks passed (no compilation, linking or device behavior verified)\n'
