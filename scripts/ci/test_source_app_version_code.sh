#!/usr/bin/env bash
# Self-test for scripts/ci/source_app_version_code.sh (no network).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SVC="$ROOT/ci/source_app_version_code.sh"
SV="$ROOT/ci/source_app_version.sh"

pass=0; fail=0
expect() {
  local desc="$1" got="$2" want="$3"
  if [ "$got" = "$want" ]; then pass=$((pass+1)); else fail=$((fail+1)); echo "FAIL: $desc (got=$got want=$want)" >&2; fi
}

# Standard MMmmppNNN computation using scripts/ci/version_code.sh.
expect "1.42.0 + run 540"   "$(bash "$SVC" 1.42.0 540)"  "14200540"
expect "1.42.0 + run 1"     "$(bash "$SVC" 1.42.0 1)"    "14200001"
expect "1.42.0 + run 999"   "$(bash "$SVC" 1.42.0 999)"  "14200999"
expect "1.42.1 + run 1540"  "$(bash "$SVC" 1.42.1 1540)" "14201540"
expect "2.0.3 + run 7"      "$(bash "$SVC" 2.0.3 7)"     "20003007"

# Run numbers modulo 1000 == 0, 0 itself, empty, and leading-zero decimal values (no octal error).
expect "1.42.0 + run 0"     "$(bash "$SVC" 1.42.0 0)"    "14200000"
expect "1.42.0 + run 1000"  "$(bash "$SVC" 1.42.0 1000)" "14200000"
expect "1.42.0 + run 1008"  "$(bash "$SVC" 1.42.0 1008)" "14200008"
expect "1.42.0 + run 008"   "$(bash "$SVC" 1.42.0 008)"  "14200008"
expect "01.08.09 + run 009" "$(bash "$SVC" 01.08.09 009)" "10809009"
expect "1.42.0 + empty run" "$(bash "$SVC" 1.42.0 "")"   "14200000"
expect "1.42.0 + omitted"   "$(bash "$SVC" 1.42.0)"      "14200000"
expect "1.42.0 + bad run"   "$(bash "$SVC" 1.42.0 abc 2>/dev/null)" "14200000"

# Satisfies staging FFA clientGate comparison (e.g. mobile_text_autospace_v0 gate 14000001).
[ "$(bash "$SVC" 1.42.0 540)" -ge 14000001 ] && pass=$((pass+1)) || { fail=$((fail+1)); echo "FAIL: 1.42.0+540 < 14000001" >&2; }

# Safe fallbacks for non-X.Y.Z versions, out-of-range components, and zero version_code.
expect "non-X.Y.Z 1.42 + 540"    "$(bash "$SVC" 1.42 540 2>/dev/null)"       "540"
expect "suffix 1.42.0-rc1 + 540" "$(bash "$SVC" 1.42.0-rc1 540 2>/dev/null)" "540"
expect "empty version + 540"     "$(bash "$SVC" "" 540 2>/dev/null)"         "540"
expect "minor>99 + 540"          "$(bash "$SVC" 1.100.0 540 2>/dev/null)"    "540"
expect "patch>99 + 540"          "$(bash "$SVC" 1.42.100 540 2>/dev/null)"   "540"
expect "non-X.Y.Z + run 0"       "$(bash "$SVC" dev 0 2>/dev/null)"          "1"
expect "non-X.Y.Z + empty run"   "$(bash "$SVC" dev "" 2>/dev/null)"         "1"
expect "non-X.Y.Z + bad run"     "$(bash "$SVC" dev abc 2>/dev/null)"        "1"
expect "0.0.0 + run 0 -> 1"      "$(bash "$SVC" 0.0.0 0 2>/dev/null)"        "1"
expect "0.0.0 + run 1000 -> 1000" "$(bash "$SVC" 0.0.0 1000 2>/dev/null)"    "1000"

# Integration with the repository's own source_app_version.sh output.
real_ver=$(bash "$SV" "$ROOT/..")
real_code=$(bash "$SVC" "$real_ver" 540)
if [[ "$real_code" =~ ^[0-9]+$ ]] && (( real_code >= 10000000 )) && (( real_code % 1000 == 540 )); then
  pass=$((pass+1))
else
  fail=$((fail+1))
  echo "FAIL: repo version '${real_ver}' -> '${real_code}'" >&2
fi

echo "source_app_version_code tests: $pass pass / $fail fail"
[ "$fail" -eq 0 ]
