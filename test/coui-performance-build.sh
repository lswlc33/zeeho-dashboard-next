#!/usr/bin/env bash
set -euo pipefail
: "${JAVA_HOME:?Set JAVA_HOME to the JDK 21 installation described by the build guide}"
export PATH="$JAVA_HOME/bin:$PATH"
bash ./gradlew -I ../test/coui-performance.init.gradle :webnext:assembleDebug :webnext:assembleShip --offline --no-configuration-cache --console=plain
