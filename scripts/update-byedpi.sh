#!/usr/bin/env bash
# Usage: scripts/update-byedpi.sh <full commit SHA>
set -euo pipefail

if [[ $# != 1 || ! ${1:-} =~ ^[0-9a-fA-F]{40}$ ]]; then
  echo "usage: $0 <40-character commit SHA>" >&2
  exit 2
fi
ref="${1,,}"
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
target=app/src/main/cpp/byedpi
check_clean() {
  [[ -d "$target" && ! -L "$target" && -z "$(git status --porcelain --ignored --untracked-files=all -- "$target")" ]] ||
    { echo "Expected a clean byedpi directory" >&2; exit 1; }
}
check_clean
for jdk in "${JAVA_HOME:-}" /usr/lib/jvm/java-21-openjdk*; do
  if [[ -x "$jdk/bin/javac" && "$("$jdk/bin/javac" -version 2>&1)" == "javac 21"* ]]; then
    export JAVA_HOME="$jdk"
    break
  fi
done
[[ -x "${JAVA_HOME:-}/bin/javac" && "$("$JAVA_HOME/bin/javac" -version 2>&1)" == "javac 21"* ]] ||
  { echo "Set JAVA_HOME to JDK 21" >&2; exit 1; }
[[ -x ./gradlew ]] || exit 1

# Stage on the same filesystem. Keep the original until the build succeeds.
work="$(mktemp -d "$root/.byedpi.XXXXXXXX")"
complete=false
cleanup() {
  if [[ $complete == false && -d "$work/original" ]]; then
    if [[ -e "$target" ]]; then mv "$target" "$work/rejected"; fi
    mv "$work/original" "$target" || { echo "Recover original at $work/original" >&2; exit 1; }
  fi
  rm -r -- "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

git clone --quiet --no-checkout https://github.com/hufrea/byedpi.git "$work/upstream"
[[ "$(git -C "$work/upstream" rev-parse --verify "$ref^{commit}")" == "$ref" ]]
git -C "$work/upstream" checkout --quiet --detach "$ref"
mkdir "$work/new"
for source in "$work/upstream"/*.c "$work/upstream"/*.h "$work/upstream/LICENSE"; do
  [[ -s "$source" && ! -L "$source" ]] || exit 1
  case "${source##*/}" in win_service.c|win_service.h) continue ;; esac
  cp "$source" "$work/new/"
done
for name in main.c proxy.c params.h LICENSE; do
  [[ -s "$work/new/$name" ]] || { echo "Missing $name" >&2; exit 1; }
done
printf '%s\n' "$ref" > "$work/new/COMMIT"
check_clean
mv "$target" "$work/original"
mv "$work/new" "$target"
./gradlew assembleDebug > build.log 2>&1 || { tail -n 40 build.log; exit 1; }
complete=true
echo "byedpi $ref built successfully. Run DpiEngineTest on a connected device."
