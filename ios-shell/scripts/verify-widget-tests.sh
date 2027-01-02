#!/bin/bash
set -euo pipefail

ios="$(cd "$(dirname "$0")/.." && pwd)"
verify="$ios/Tests/WidgetVerification/verify.py"
if [[ $# == 1 && $1 == --self-test ]]; then
    exec python3 -S "$verify" --self-test
fi
if [[ $# != 1 || ! $1 =~ ^[[:xdigit:]-]{36}$ ]]; then
    echo "Usage: bash ios-shell/scripts/verify-widget-tests.sh <iOS 17+ iPhone simulator UDID> | --self-test" >&2
    exit 64
fi
if [[ $(uname -s) != Darwin || $(uname -m) != arm64 ]]; then
    echo "Requires arm64 macOS, Xcode 26.2 and an installed iOS 17+ Simulator. No tests executed." >&2
    exit 69
fi
python3 -S "$verify" --self-test
mkdir -p "$ios/build"
out="$(mktemp -d "$ios/build/WidgetVerification.XXXXXXXX")"
echo "Widget verification evidence: $out"
{
    git -C "$ios" rev-parse HEAD
    git -C "$ios" status --short -- .
    grep -E "^webnext[.]version(Name|Code)=" "$ios/../app-shell/gradle.properties"
    xcodebuild -version
    echo "Simulator: $1; language zh-Hans/CN, Dynamic Type Large; SwiftUI at 2x, 16pt margins"
} > "$out/context.txt"
python3 -S "$verify" project "$out"
args=(-project "$out/WidgetVerification.xcodeproj" -scheme WidgetVerification
      -destination "platform=iOS Simulator,id=$1" -derivedDataPath "$out/DerivedData"
      -parallel-testing-enabled NO)
probe=WidgetVerification/WidgetChannelProbeTests/testIntentionalFailure
if xcodebuild test "${args[@]}" -only-testing:"$probe" -resultBundlePath "$out/probe.xcresult" \
        'OTHER_SWIFT_FLAGS=$(inherited) -D WIDGET_PROBE' 2>&1 | tee "$out/probe.log"; then
    echo "Negative control unexpectedly succeeded" >&2
    exit 1
fi
xcrun xcresulttool get test-results tests --path "$out/probe.xcresult" > "$out/probe.json"
python3 -S "$verify" probe "$out"

xcodebuild test "${args[@]}" -resultBundlePath "$out/tests.xcresult" 2>&1 | tee "$out/tests.log"
xcrun xcresulttool get test-results tests --path "$out/tests.xcresult" > "$out/tests.json"
xcrun xcresulttool get test-results summary --path "$out/tests.xcresult" > "$out/summary.json"
xcrun xcresulttool export attachments --path "$out/tests.xcresult" --output-path "$out/attachments"
python3 -S "$verify" verify "$out"
echo "Review V01–V40 in $out/SwiftUI; do not count this run as signed-device verification."
