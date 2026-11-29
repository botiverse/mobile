#!/usr/bin/env bash
# Verify a built trimmed MobileVLCKit.xcframework before packaging/publishing:
#   1. Exact slices (ios-arm64 + ios-arm64-simulator only; dynamic Mach-O arm64 + sibling dSYM + hermetic iOS-only deps).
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
plugins_xcconfig="$vlckit_dir/Resources/MobileVLCKit/vlc-plugins-iPhone.xcconfig"
engine_m="$repo_root/compose/iosApp/iosApp/RaftIosVlcEngine.m"
engine_dir="$repo_root/compose/iosApp/iosApp"

[ -d "$xcfw" ] || { echo "::error::missing $xcfw" >&2; exit 1; }
[ -f "$plugins_header" ] || { echo "::error::missing $plugins_header" >&2; exit 1; }
[ -f "$plugins_xcconfig" ] || { echo "::error::missing $plugins_xcconfig" >&2; exit 1; }
[ -f "$engine_m" ] || { echo "::error::missing $engine_m" >&2; exit 1; }

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

echo "=== 1. Verify xcframework slices, Mach-O format, and hermetic linking ==="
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
  otool -L "$bin" | tee "$tmp_dir/$slice-otool.txt"
  if grep -Eq '(/opt/homebrew/|/usr/local/)' "$tmp_dir/$slice-otool.txt"; then
    echo "::error::$slice links host macOS library outside iOS SDK" >&2
    exit 1
  fi
done

echo "=== 2. Verify exported Objective-C classes ==="
for slice in ios-arm64 ios-arm64-simulator; do
  bin="$xcfw/$slice/MobileVLCKit.framework/MobileVLCKit"
  nm -gU "$bin" > "$tmp_dir/$slice-exports.txt"
  for sym in _OBJC_CLASS_\$_VLCMediaPlayer _OBJC_CLASS_\$_VLCMedia _OBJC_CLASS_\$_VLCTime _OBJC_CLASS_\$_VLCAudio; do
    if ! grep -Fq "$sym" "$tmp_dir/$slice-exports.txt"; then
      echo "::error::$slice missing exported symbol $sym" >&2
      exit 1
    fi
  done
done
echo "All required Objective-C classes exported in both slices."

echo "=== 3. Verify compiled VLC plugin inventory ==="
grep -oE 'lib[A-Za-z0-9_]+_plugin\.a' "$plugins_xcconfig" | sort -u > "$tmp_dir/plugins.txt"
plugin_count="$(wc -l < "$tmp_dir/plugins.txt" | tr -d ' ')"
entry_count="$(grep -c 'vlc_entry__' "$plugins_header" || true)"
echo "Total compiled VLC static plugins: $plugin_count (vlc_entry__ lines in header: $entry_count)"
cat "$tmp_dir/plugins.txt"

if [ "$plugin_count" -eq 0 ] || [ "$entry_count" -eq 0 ]; then
  echo "::error::no VLC plugins found in xcconfig or header" >&2
  exit 1
fi

# Required plugins for Raft's HTTP/HTTPS playback of WebM, MKV, MPEG-TS, MPEG-PS, FLV.
required_plugins=(
  libmkv_plugin.a
  libts_plugin.a
  libps_plugin.a
  libavcodec_plugin.a
  libavformat_plugin.a
  libswscale_plugin.a
  libvideotoolbox_plugin.a
  libdav1d_plugin.a
  libopus_plugin.a
  libsecuretransport_plugin.a
  libvout_ios_plugin.a
  libaudiounit_ios_plugin.a
  libhttp_plugin.a
  libhttps_plugin.a
  libcvpx_plugin.a
  libscaletempo_plugin.a
)
for req in "${required_plugins[@]}"; do
  if ! grep -Fxq "$req" "$tmp_dir/plugins.txt"; then
    echo "::error::required VLC plugin missing: $req" >&2
    exit 1
  fi
done

# Heavy subsystems that must be absent.
forbidden_plugins=(
  liblibass_plugin.a
  libfreetype_plugin.a
  libsmb2_plugin.a
  libdsm_plugin.a
  liblive555_plugin.a
  libupnp_plugin.a
  libstream_out_chromecast_plugin.a
  libglconv_cvpx_placebo_plugin.a
  libzvbi_plugin.a
  libtaglib_plugin.a
  libsoxr_plugin.a
  libadaptive_plugin.a
  libebur128_plugin.a
  libgnutls_plugin.a
  libncurses_plugin.a
  libxml_plugin.a
)
for forbid in "${forbidden_plugins[@]}"; do
  if grep -Fxq "$forbid" "$tmp_dir/plugins.txt"; then
    echo "::error::forbidden VLC plugin still present: $forbid" >&2
    exit 1
  fi
done
echo "Plugin allowlist/denylist checks passed."

echo "=== 4. Compile-check RaftIosVlcEngine.m against built xcframework ==="
dev_sdk="$(xcrun --sdk iphoneos --show-sdk-path)"
xcrun --sdk iphoneos clang -fobjc-arc -fmodules -arch arm64 -mios-version-min=15.0 \
  -isysroot "$dev_sdk" \
  -I "$engine_dir" \
  -F "$xcfw/ios-arm64" \
  -c "$engine_m" -o "$tmp_dir/RaftIosVlcEngine-ios.o"

sim_sdk="$(xcrun --sdk iphonesimulator --show-sdk-path)"
xcrun --sdk iphonesimulator clang -fobjc-arc -fmodules -arch arm64 -mios-simulator-version-min=15.0 \
  -isysroot "$sim_sdk" \
  -I "$engine_dir" \
  -F "$xcfw/ios-arm64-simulator" \
  -c "$engine_m" -o "$tmp_dir/RaftIosVlcEngine-sim.o"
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
