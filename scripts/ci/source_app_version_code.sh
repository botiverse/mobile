#!/usr/bin/env bash
# Compute an integer MMmmppNNN version_code for non-release builds (e.g. ios-simulator-app.yml)
# from an X.Y.Z source version and a CI run number, delegating to scripts/ci/version_code.sh.
#
# Why MMmmppNNN instead of bare GITHUB_RUN_NUMBER:
#   Feature-flag clientGate rules (e.g. mobile_text_autospace_v0 gate 14000001) and min-build
#   gates compare CFBundleVersion / version_code as an integer against release build codes. A
#   bare run number (e.g. 540) fails every clientGate on staging/production servers.
#
# Formula (delegates to scripts/ci/version_code.sh, the authoritative single source):
#   build = run_number % 1000   (0..999; empty or non-numeric run_number defaults to 0)
#   version_code = major*10_000_000 + minor*100_000 + patch*1_000 + build
#
# Fallbacks (never aborts a long build on unexpected inputs):
#   - Non-X.Y.Z version or out-of-range minor/patch (>99): warns on stderr and falls back to
#     a positive integer run_number (or 1 when run_number is 0 / empty / non-numeric).
#   - Resulting version_code of 0 (e.g. 0.0.0 with build 0): warns on stderr and falls back to
#     the same positive fallback code.
#
# Usage: scripts/ci/source_app_version_code.sh <X.Y.Z> [run_number]
# Portable (macOS bash 3.2 and Linux bash).
set -euo pipefail

DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERSION="${1:-}"
RAW_RUN="${2:-}"

fallback_code() {
  if [[ "$RAW_RUN" =~ ^[0-9]+$ ]]; then
    local n=$(( 10#$RAW_RUN ))
    if (( n > 0 )); then
      printf '%s\n' "$n"
      return 0
    fi
  fi
  printf '1\n'
}

if [[ "$RAW_RUN" =~ ^[0-9]+$ ]]; then
  build=$(( 10#$RAW_RUN % 1000 ))
else
  if [ -n "$RAW_RUN" ]; then
    echo "source_app_version_code: non-numeric run_number '${RAW_RUN}'; defaulting build to 0" >&2
  fi
  build=0
fi

if [[ ! "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  fc=$(fallback_code)
  echo "source_app_version_code: non-X.Y.Z version '${VERSION}'; falling back to ${fc}" >&2
  printf '%s\n' "$fc"
  exit 0
fi

IFS='.' read -r raw_major raw_minor raw_patch <<< "$VERSION"
major=$(( 10#$raw_major ))
minor=$(( 10#$raw_minor ))
patch=$(( 10#$raw_patch ))

if (( minor > 99 || patch > 99 )); then
  fc=$(fallback_code)
  echo "source_app_version_code: version '${VERSION}' out of MMmmppNNN range; falling back to ${fc}" >&2
  printf '%s\n' "$fc"
  exit 0
fi

code="$(bash "$DIR/version_code.sh" "$major" "$minor" "$patch" "$build")"
if (( code == 0 )); then
  fc=$(fallback_code)
  echo "source_app_version_code: computed version_code 0 for '${VERSION}' (run '${RAW_RUN}'); falling back to ${fc}" >&2
  printf '%s\n' "$fc"
  exit 0
fi

printf '%s\n' "$code"
