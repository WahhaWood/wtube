#!/usr/bin/env bash
# Replaces the vendored byedpi with the given commit, then builds the app with it.
# Usage: scripts/update-byedpi.sh <commit>   (an explicit commit: a moving branch is not reviewable)
set -euo pipefail

if [ $# -ne 1 ]; then
  echo "usage: $0 <commit>" >&2
  exit 2
fi
ref="$1"
root="$(cd "$(dirname "$0")/.." && pwd)"
target="$root/app/src/main/cpp/byedpi"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

git clone --quiet https://github.com/hufrea/byedpi.git "$work/byedpi"
git -C "$work/byedpi" checkout --quiet "$ref"
commit="$(git -C "$work/byedpi" rev-parse HEAD)"

find "$target" -maxdepth 1 -type f \( -name '*.c' -o -name '*.h' \) -delete
cp "$work/byedpi"/*.c "$work/byedpi"/*.h "$work/byedpi/LICENSE" "$target/"
rm -f "$target/win_service.c" "$target/win_service.h"
echo "$commit" > "$target/COMMIT"
echo "byedpi $commit"

export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk}"
(cd "$root" && ./gradlew assembleDebug > build.log 2>&1) || { tail -n 40 "$root/build.log"; exit 1; }
echo "assembleDebug ok; now on the phone: ANDROID_SERIAL=<serial> ./gradlew :app:connectedDebugAndroidTest --tests '*DpiEngineTest'"
