#!/usr/bin/env bash
# Verify a built trimmed MobileVLCKit.xcframework before packaging/publishing:
#   1. Exact slices (ios-arm64 + ios-arm64-simulator only; dynamic Mach-O arm64 + sibling dSYM).
#   2. Required Objective-C classes exported (VLCMediaPlayer, VLCMedia, VLCTime, VLCAudio).
#   3. Required VLC plugins built in; stripped heavy plugins absent.
#   4. RaftIosVlcEngine.m compiles cleanly against both device and simulator framework headers.
#   5. Reports exact byte sizes vs official MobileVLCKit 3.7.5 (39.15 MB device slice).
#
# Usage:
#   verify_xcframework.sh <vlckit_dir> <repo_root> [max_device_mb]
set -euo pipefail

vlckit_dir="${1:?usage: verify_xcframework.sh VLCKIT_DIR REPO_ROOT [MAX_DEVICE_MB]}"
repo_root="${2:?usage: verify_xcframework.sh VLCKIT_DIR REPO_ROOT [MAX_DEVICE_MB]}"
max_device_mb="${3:-18}"

xcfw="$vlckit_dir/build/MobileVLCKit.xcframework"
plugins_header="$vlckit_dir/Resources/MobileVLCKit/vlc-plugins-iPhone.h"
engine_m="$repo_root/compose/iosApp/iosApp/RaftIosVlcEngine.m"
engine_dir="$repo_root/compose/iosApp/iosApp"

[ -d "$xcfw" ] || { echo "::error::missing $xcfw" >&2; exit 1; }
[ -f "$plugins_header" ] || { echo "::error::missing $plugins_header" >&2; exit 1; }
[ -f "$engine_m" ] || { echo "::error::missing $engine_m" >&2; exit 1; }

echo "=== 1. Verify xcframework slices and Mach-O format ==="
slices="$(find "$xcfw" -mindepth 1 -maxdepth 1 -type d -exec basename {} \; | sort)"
echo "$slices"
expected_slices=$'ios-arm64\nios-arm64-simulator'
if [ "$slices" != "$expected_slices" ]; then
  echo "::error::unexpected xcframework slices (expected ios-arm64 + ios-arm64-simulator)" >&2
  exit 1
fi

for slice in ios-arm64 ios-arm64-simulator; do
  fw="$xcfw/$slice/MobileVLCKit.framework"
  bin="$fw/MobileVLCKit"
  dsym="$xcfw/$slice/dSYMs/MobileVLCKit.framework.dSYM"
  [ -f "$bin" ] || { echo "::error::missing binary $bin" >&2; exit 1; }
  [ -d "$dsym" ] || { echo "::error::missing dSYM $dsym" >&2; exit 1; }

  file_desc="$(file "$bin")"
  echo "$slice: $file_desc"
  case "$file_desc" in
    *"Mach-O 64-bit dynamically linked shared library arm64"*) ;;
    *) echo "::error::$slice binary is not an arm64 dynamic library: $file_desc" >&2; exit 1 ;;
  esac

  archs="$(lipo -archs "$bin")"
  [ "$archs" = "arm64" ] || { echo "::error::$slice expected single arch arm64, got: $archs" >&2; exit 1; }

  echo "--- $slice linked system libraries ---"
  otool -L "$bin"
done

echo "=== 2. Verify exported Objective-C classes ==="
for slice in ios-arm64 ios-arm64-simulator; do
  bin="$xcfw/$slice/MobileVLCKit.framework/MobileVLCKit"
  exports="$(nm -gU "$bin")"
  for sym in _OBJC_CLASS_\$_VLCMediaPlayer _OBJC_CLASS_\$_VLCMedia _OBJC_CLASS_\$_VLCTime _OBJC_CLASS_\$_VLCAudio; do
    if ! printf '%s\n' "$exports" | grep -Fq "$sym"; then
      echo "::error::$slice missing exported symbol $sym" >&2
      exit 1
    fi
  done
done
echo "All required Objective-C classes exported in both slices."

echo "=== 3. Verify compiled VLC plugin inventory ==="
plugin_entries="$(grep -E 'vlc_entry__' "$plugins_header" | sed -E 's/.*(vlc_entry__[A-Za-z0-9_]+).*/\1/' | sort -u)"
plugin_count="$(printf '%s\n' "$plugin_entries" | wc -l | tr -d ' ')"
echo "Total compiled VLC static plugins: $plugin_count"
printf '%s\n' "$plugin_entries"

# Required plugins for Raft's HTTP/HTTPS playback of WebM, MKV, MPEG-TS, MPEG-PS, FLV.
required_plugins=(
  vlc_entry__mkv
  vlc_entry__ts
  vlc_entry__ps
  vlc_entry__avcodec
  vlc_entry__avformat
  vlc_entry__swscale
  vlc_entry__videotoolbox
  vlc_entry__dav1d
  vlc_entry__opus
  vlc_entry__securetransport
  vlc_entry__vout_ios
  vlc_entry__audiounit_ios
  vlc_entry__https
)
for req in "${required_plugins[@]}"; do
  if ! printf '%s\n' "$plugin_entries" | grep -Fxq "$req"; then
    echo "::error::required VLC plugin missing: $req" >&2
    exit 1
  fi
done

# Heavy subsystems that must be absent.
forbidden_plugins=(
  vlc_entry__libass
  vlc_entry__freetype
  vlc_entry__smb2
  vlc_entry__dsm
  vlc_entry__live555
  vlc_entry__upnp
  vlc_entry__stream_out_chromecast
  vlc_entry__glconv_cvpx_placebo
  vlc_entry__zvbi
  vlc_entry__taglib
  vlc_entry__soxr
  vlc_entry__adaptive
  vlc_entry__ebur128
)
for forbid in "${forbidden_plugins[@]}"; do
  if printf '%s\n' "$plugin_entries" | grep -Fxq "$forbid"; then
    echo "::error::forbidden VLC plugin still present: $forbid" >&2
    exit 1
  fi
done
echo "Plugin allowlist/denylist checks passed."

echo "=== 4. Compile-check RaftIosVlcEngine.m against built xcframework ==="
tmp_obj="$(mktemp -d)"
trap 'rm -rf "$tmp_obj"' EXIT

dev_sdk="$(xcrun --sdk iphoneos --show-sdk-path)"
xcrun --sdk iphoneos clang -fobjc-arc -fmodules -arch arm64 -mios-version-min=15.0 \
  -isysroot "$dev_sdk" \
  -I "$engine_dir" \
  -F "$xcfw/ios-arm64" \
  -c "$engine_m" -o "$tmp_obj/RaftIosVlcEngine-ios.o"

sim_sdk="$(xcrun --sdk iphonesimulator --show-sdk-path)"
xcrun --sdk iphonesimulator clang -fobjc-arc -fmodules -arch arm64 -mios-simulator-version-min=15.0 \
  -isysroot "$sim_sdk" \
  -I "$engine_dir" \
  -F "$xcfw/ios-arm64-simulator" \
  -c "$engine_m" -o "$tmp_obj/RaftIosVlcEngine-sim.o"
echo "RaftIosVlcEngine.m compiled cleanly for both iphoneos arm64 and iphonesimulator arm64."

echo "=== 5. Size report and ceiling check ==="
dev_bytes="$(stat -f %z "$xcfw/ios-arm64/MobileVLCKit.framework/MobileVLCKit")"
sim_bytes="$(stat -f %z "$xcfw/ios-arm64-simulator/MobileVLCKit.framework/MobileVLCKit")"
dev_mb="$(awk "BEGIN { printf \"%.2f\", $dev_bytes / 1048576 }")"
sim_mb="$(awk "BEGIN { printf \"%.2f\", $sim_bytes / 1048576 }")"
saved_mb="$(awk "BEGIN { printf \"%.2f\", 39.15 - ($dev_bytes / 1048576) }")"
max_bytes="$(( max_device_mb * 1048576 ))"

echo "Device slice (ios-arm64) binary:            ${dev_mb} MB (${dev_bytes} bytes; official 3.7.5 = 39.15 MB, saved ~${saved_mb} MB)"
echo "Simulator slice (ios-arm64-simulator):      ${sim_mb} MB (${sim_bytes} bytes)"
du -sh "$xcfw" "$xcfw/ios-arm64" "$xcfw/ios-arm64-simulator"

if [ "$dev_bytes" -gt "$max_bytes" ]; then
  echo "::error::device binary ${dev_mb} MB exceeds ceiling ${max_device_mb} MB" >&2
  exit 1
fi

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "## Trimmed MobileVLCKit 3.7.5 Verification"
    echo ""
    echo "| Metric | Value |"
    echo "|---|---|"
    echo "| Device slice (\`ios-arm64\`) binary | **${dev_mb} MB** (${dev_bytes} bytes) |"
    echo "| Official 3.7.5 device slice | 39.15 MB |"
    echo "| Uncompressed binary reduction | **~${saved_mb} MB** |"
    echo "| Simulator slice (\`ios-arm64-simulator\`) binary | ${sim_mb} MB (${sim_bytes} bytes) |"
    echo "| Compiled VLC static plugins | ${plugin_count} |"
    echo "| \`RaftIosVlcEngine.m\` compile check | Passed (iphoneos + iphonesimulator arm64) |"
  } >> "$GITHUB_STEP_SUMMARY"
fi
