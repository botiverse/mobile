#!/usr/bin/env bash
# Regenerates compose/androidApp/src/main/baseline-prof.txt on a connected Android device/emulator
# signed into build.raft.app.alpha (#wg-mobile-feedback:#391).
#
# Usage:
#   bash scripts/android/record-baseline-profile.sh [--channel <name>] [--dm <name>] [--version X.Y.Z] [--serial <adb-serial>] [--skip-build]
#
# Prerequisites:
#   - One connected Android API 33+ or userdebug device/emulator (adb devices).
#   - build.raft.app.alpha signed into a server with at least one message-rich channel (containing a
#     reply thread) and one Direct Message. Existing login state is preserved via `adb install -r`.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT_PROFILE="$REPO_ROOT/compose/androidApp/src/main/baseline-prof.txt"
TARGET_PKG="build.raft.app.alpha"
HOST_PKG="build.raft.app.connectedtest"
TEST_PKG="build.raft.app.connectedtest.test"
CHANNEL_NAME=""
DM_NAME=""
APP_VERSION=""
ADB_SERIAL=""
SKIP_BUILD=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --channel)
      CHANNEL_NAME="${2:?--channel requires a value}"
      shift 2
      ;;
    --dm)
      DM_NAME="${2:?--dm requires a value}"
      shift 2
      ;;
    --version)
      APP_VERSION="${2:?--version requires X.Y.Z}"
      shift 2
      ;;
    --serial|-s)
      ADB_SERIAL="${2:?--serial requires a value}"
      shift 2
      ;;
    --skip-build)
      SKIP_BUILD=1
      shift
      ;;
    -h|--help)
      sed -n '2,11p' "$0"
      exit 0
      ;;
    *)
      echo "Unknown option: $1" >&2
      exit 2
      ;;
  esac
done

shell_quote() {
  local s="$1" q="'"
  printf "'%s'" "${s//$q/$q\\$q$q}"
}

find_first_apk() {
  local dir="$1"
  if [[ ! -d "$dir" ]]; then
    return 0
  fi
  local first=""
  local candidate
  while IFS= read -r candidate; do
    if [[ -n "$candidate" && -z "$first" ]]; then
      first="$candidate"
    fi
  done < <(find "$dir" -maxdepth 1 -type f -name '*.apk' | LC_ALL=C sort)
  printf '%s' "$first"
}

ADB=(adb)
if [[ -n "$ADB_SERIAL" ]]; then
  ADB=(adb -s "$ADB_SERIAL")
fi

if ! command -v adb >/dev/null 2>&1; then
  echo "adb not found in PATH" >&2
  exit 1
fi

"${ADB[@]}" get-state >/dev/null

if [[ -z "$APP_VERSION" ]]; then
  APP_VERSION="$("$REPO_ROOT/scripts/ci/source_app_version.sh" "$REPO_ROOT")"
fi
IFS='.' read -r VERSION_X VERSION_Y VERSION_Z <<< "$APP_VERSION"
if ! [[ "$VERSION_X" =~ ^[0-9]+$ && "$VERSION_Y" =~ ^[0-9]+$ && "$VERSION_Z" =~ ^[0-9]+$ ]]; then
  echo "Invalid --version (expected X.Y.Z): $APP_VERSION" >&2
  exit 2
fi

if [[ "$SKIP_BUILD" -eq 0 ]]; then
  echo "==> Building non-debuggable, non-minified profileable alpha APK (${APP_VERSION}, fixtures disabled)"
  "$REPO_ROOT/compose/gradlew" -p "$REPO_ROOT/compose" \
    :androidApp:assembleAlpha \
    -PraftAlphaBaselineProfile=true \
    -PslockVisualFixtures=false \
    "-PversionX=${VERSION_X}" \
    "-PversionY=${VERSION_Y}" \
    "-PversionZ=${VERSION_Z}"

  echo "==> Building connectedTest instrumentation runner APKs"
  "$REPO_ROOT/compose/gradlew" -p "$REPO_ROOT/compose" \
    :androidApp:assembleConnectedTest \
    :androidApp:assembleConnectedTestAndroidTest \
    -PslockVisualFixtures=true
fi

APP_APK="$(find_first_apk "$REPO_ROOT/compose/androidApp/build/outputs/apk/alpha")"
HOST_APK="$(find_first_apk "$REPO_ROOT/compose/androidApp/build/outputs/apk/connectedTest")"
TEST_APK="$(find_first_apk "$REPO_ROOT/compose/androidApp/build/outputs/apk/androidTest/connectedTest")"
if [[ ! -f "$APP_APK" || ! -f "$HOST_APK" || ! -f "$TEST_APK" ]]; then
  echo "Missing APKs: app=$APP_APK host=$HOST_APK test=$TEST_APK" >&2
  exit 1
fi

echo "==> Installing $APP_APK, $HOST_APK, and $TEST_APK (preserving existing sign-in data)"
"${ADB[@]}" install -r "$APP_APK"
"${ADB[@]}" install -r "$HOST_APK"
"${ADB[@]}" install -r "$TEST_APK"

INSTR_LOG="$(mktemp)"
TMP_PROFILE="$(mktemp)"
PREV_SHOW_IME=""
IME_MODIFIED=0
cleanup() {
  rm -f "$INSTR_LOG" "$TMP_PROFILE"
  if [[ "$IME_MODIFIED" -eq 1 ]]; then
    if [[ -n "$PREV_SHOW_IME" && "$PREV_SHOW_IME" != "null" ]]; then
      "${ADB[@]}" shell settings put secure show_ime_with_hard_keyboard "$PREV_SHOW_IME" >/dev/null 2>&1 || true
    else
      "${ADB[@]}" shell settings delete secure show_ime_with_hard_keyboard >/dev/null 2>&1 || true
    fi
  fi
}
trap cleanup EXIT

# Ensure emulators with virtual hardware keyboards still show the soft IME when focusing the composer.
PREV_SHOW_IME="$("${ADB[@]}" shell settings get secure show_ime_with_hard_keyboard 2>/dev/null | tr -d '\r' || true)"
"${ADB[@]}" shell settings put secure show_ime_with_hard_keyboard 1 >/dev/null 2>&1 || true
IME_MODIFIED=1

# Remove stale benchmark outputs so we unambiguously pull this run's baseline-prof.txt.
"${ADB[@]}" shell "rm -rf /sdcard/Android/media/${TEST_PKG}/* /storage/emulated/0/Android/media/${TEST_PKG}/* /sdcard/Android/media/${HOST_PKG}/* /storage/emulated/0/Android/media/${HOST_PKG}/*" >/dev/null 2>&1 || true

REMOTE_CMD="am instrument -w -r -e class build.raft.app.shared.BaselineProfileGeneratorTest -e baselineProfileTargetPackage $(shell_quote "$TARGET_PKG")"
if [[ -n "$CHANNEL_NAME" ]]; then
  REMOTE_CMD+=" -e baselineProfileChannelName $(shell_quote "$CHANNEL_NAME")"
fi
if [[ -n "$DM_NAME" ]]; then
  REMOTE_CMD+=" -e baselineProfileDmName $(shell_quote "$DM_NAME")"
fi
REMOTE_CMD+=" $(shell_quote "${TEST_PKG}/androidx.test.runner.AndroidJUnitRunner")"

echo "==> Running BaselineProfileGeneratorTest against $TARGET_PKG"
"${ADB[@]}" shell "$REMOTE_CMD" | tee "$INSTR_LOG"

if ! grep -q "OK (1 test)" "$INSTR_LOG"; then
  echo "BaselineProfileGeneratorTest failed; see instrumentation output above." >&2
  exit 1
fi

REMOTE_PROFILE="$(
  grep -oE '/[^[:space:]]*baseline-prof\.txt' "$INSTR_LOG" | tail -n 1 || true
)"
if [[ -z "$REMOTE_PROFILE" ]]; then
  REMOTE_PROFILE="$(
    "${ADB[@]}" shell "find /sdcard/Android/media/${HOST_PKG} /storage/emulated/0/Android/media/${HOST_PKG} /sdcard/Android/media/${TEST_PKG} /storage/emulated/0/Android/media/${TEST_PKG} -name '*baseline-prof.txt' 2>/dev/null | sort | tail -n 1" | tr -d '\r'
  )"
fi
if [[ -z "$REMOTE_PROFILE" ]]; then
  echo "Could not locate generated baseline-prof.txt on device." >&2
  exit 1
fi

echo "==> Pulling $REMOTE_PROFILE -> temporary file for validation"
"${ADB[@]}" pull "$REMOTE_PROFILE" "$TMP_PROFILE"

python3 - "$TMP_PROFILE" <<'PY'
import re, sys

path = sys.argv[1]
lines = [line.rstrip("\r\n") for line in open(path, encoding="utf-8")]
non_empty = [line for line in lines if line.strip() and not line.lstrip().startswith("#")]
if not non_empty:
    raise SystemExit(f"Generated profile is empty: {path}")

# Strict ART HRF grammar:
# - Class rule:  Lpkg/Class;
# - Method rule: [HSP]+Lpkg/Class;->methodName(argTypes)returnType
class_re = re.compile(r"^L[A-Za-z0-9_$/\[\]-]+;$")
method_re = re.compile(r"^[HSP]+L[A-Za-z0-9_$/\[\]-]+;->[^\s(]+\([^\s)]*\)[^\s]+$")
bad = [line for line in non_empty if not (class_re.match(line) or method_re.match(line))]
if bad:
    raise SystemExit(f"Non-HRF lines detected ({len(bad)}), first: {bad[0]!r}")

legacy_kuikly = [
    line for line in non_empty
    if "com/tencent/kuikly/core/" in line or "com/tencent/kuikly/compose/" in line
]
if legacy_kuikly:
    raise SystemExit(f"Unexpected legacy Kuikly entries ({len(legacy_kuikly)}): {legacy_kuikly[0]}")

fixtures = [
    line for line in non_empty
    if "VisualFixtureHost" in line or "ThreadMessageRowVisualFixtures" in line
]
if fixtures:
    raise SystemExit(f"Unexpected visual fixture entries ({len(fixtures)}): {fixtures[0]}")

test_entries = [
    line for line in non_empty
    if "Landroidx/test/" in line or "Landroidx/benchmark/" in line
]
if test_entries:
    raise SystemExit(f"Unexpected test/benchmark entries ({len(test_entries)}): {test_entries[0]}")

debug_suffixes = [
    line for line in non_empty
    if "_debug(" in line or "_debug;" in line or "$androidApp_connectedTest" in line
]
if debug_suffixes:
    raise SystemExit(
        f"Unexpected debug/connectedTest internal suffixes ({len(debug_suffixes)}); "
        f"ensure target APK was built with -PraftAlphaBaselineProfile=true: {debug_suffixes[0]}"
    )

raft_lines = sum(1 for line in non_empty if "Lbuild/raft/app/" in line)
thread_lines = sum(1 for line in non_empty if "Lbuild/raft/app/thread/" in line)
compose_lines = sum(1 for line in non_empty if "Landroidx/compose/" in line)
if raft_lines == 0 or thread_lines == 0 or compose_lines == 0:
    raise SystemExit(
        "Generated profile is missing expected unobfuscated coverage "
        f"(build.raft.app={raft_lines}, thread={thread_lines}, androidx.compose={compose_lines}); "
        "ensure target APK was built with -PraftAlphaBaselineProfile=true (non-minified)."
    )
print(
    f"Validated generated profile: total={len(non_empty)} rules "
    f"(build.raft.app={raft_lines}, thread={thread_lines}, androidx.compose={compose_lines})"
)
PY

chmod 644 "$TMP_PROFILE"
mv "$TMP_PROFILE" "$OUT_PROFILE"
echo "==> Wrote validated profile to $OUT_PROFILE"
