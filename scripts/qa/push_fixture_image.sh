#!/usr/bin/env bash
# Seed the emulator gallery with the deterministic fixture image (task #354).
#
# A direct `adb push` to /sdcard/Pictures failed on API 34 with "Operation not
# permitted" (11-21 runs): right after boot_completed the FUSE-backed shared
# storage and MediaProvider may not be ready yet, and adbd's sync write goes
# straight through that mount. So: stage the file in /data/local/tmp (always
# writable by the shell user), wait for shared storage, copy it in from the
# device shell, and register it with MediaStore so the photo picker sees it.
#
# Best-effort by design: a missing fixture must never fail the acceptance job,
# and every outcome is written to the evidence dir for the reviewer.
set -u
SRC="${1:-qa-fixture-image.png}"
OUT_DIR="${2:-qa-evidence}"
NAME="$(basename "$SRC")"
STAGE="/data/local/tmp/$NAME"
# No fixture emitted (e.g. the login-email-password case skips seeding): touch nothing.
[ -s "$SRC" ] || exit 0
mkdir -p "$OUT_DIR"
LOG="$OUT_DIR/fixture-image-push.txt"
log() { echo "$*" | tee -a "$LOG"; }

if ! adb push "$SRC" "$STAGE" >/dev/null 2>>"$LOG"; then log "fixture image: staging push failed, skipped"; exit 0; fi

# Wait (bounded) for shared storage to be mounted and writable.
ready=false
for _ in $(seq 1 30); do
  if adb shell 'test -d /sdcard && touch /sdcard/.qa-probe && rm -f /sdcard/.qa-probe' >/dev/null 2>&1; then ready=true; break; fi
  sleep 2
done
log "fixture image: shared storage ready=$ready"

dest=""
for dir in /sdcard/Pictures /sdcard/Download /storage/emulated/0/DCIM; do
  if adb shell "mkdir -p $dir && cp $STAGE $dir/$NAME && test -s $dir/$NAME" >>"$LOG" 2>&1; then dest="$dir/$NAME"; break; fi
  log "fixture image: copy into $dir failed"
done
adb shell rm -f "$STAGE" >/dev/null 2>&1 || true
if [ -z "$dest" ]; then log "fixture image: no shared directory accepted the file; gallery stays empty"; exit 0; fi

# Register it with MediaStore. The scan broadcast is still honoured by
# MediaProvider on API 34; fall back to scanning the whole volume.
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$dest" >>"$LOG" 2>&1 || true
indexed=false
for _ in $(seq 1 10); do
  if adb shell "content query --uri content://media/external/images/media --projection _display_name --where \"_display_name='$NAME'\"" 2>/dev/null | grep -q "_display_name=$NAME"; then indexed=true; break; fi
  adb shell content call --uri content://media/external/file --method scan_volume --arg external_primary >/dev/null 2>&1 || true
  sleep 2
done
log "fixture image: pushed to $dest, MediaStore indexed=$indexed"
exit 0
