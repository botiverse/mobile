---
name: raft-ios-ipsw-symbols
description: Use when an iOS crash contains system-library frames whose UUID is absent from local DeviceSupport. Downloads the official Apple IPSW SystemOS Cryptex, extracts the same-UUID image from its dyld cache, and symbolicates offsets with ipsw dyld a2s.
---

# iOS official IPSW system symbols

Use this for crashes such as `UIKitCore` / `Foundation` frames when local
`dwarfdump --uuid` and `mdfind <UUID>` have no matching symbols. Symbolication
only restores names; it does not prove whether UIKit or the app caused the
crash. Use `raft-feedback-diagnostics` for the app logs and timeline.

## Inputs and boundaries

Required:

- macOS with Xcode command-line tools (`dwarfdump`), Python 3, Go, Git and
  `hdiutil`; no sudo and no Apple credentials.
- The exact device/build's **official** `updates.cdn-apple.com` IPSW URL.
- System image name and expected UUID from the crash, its dyld-cache preferred
  base address, and each frame's file offset.
- A disposable work directory with room for the SystemOS AEA and decrypted DMG.

The helper accepts only an official Apple CDN HTTPS URL. It never guesses a
SystemOS filename or architecture, fails on UUID mismatch or a symbol outside
the requested image, and detaches a DMG it mounted unless `--keep-mounted` is
explicit. Downloads remain in the work directory for audit; delete only that
owned directory after preserving the report.

## 1. Build the validated ipsw revision

The verified revision is `0c1a96d24467b2bce8028338f04b1ac9ca4c0e70`.
Apple's CDN rejected some randomized user agents and did not consistently
answer the remote ZIP capability probe. The compatibility helper fixes the
user agent to the working Chrome 61 value and disables that preflight header
check; it does not disable TLS verification or content validation. It requires
the exact revision and a clean disposable checkout, and fails without writing
when either upstream call site has changed.

```bash
export REPO=/path/to/botiverse/mobile
export CASE_WORK=/tmp/raft-ipsw-<ticket>
mkdir -p "$CASE_WORK"
git clone https://github.com/blacktop/ipsw.git "$CASE_WORK/ipsw-source"
git -C "$CASE_WORK/ipsw-source" checkout 0c1a96d24467b2bce8028338f04b1ac9ca4c0e70
python3 "$REPO/scripts/ios_ipsw_cdn_compat.py" "$CASE_WORK/ipsw-source"
(cd "$CASE_WORK/ipsw-source" && go build -o "$CASE_WORK/ipsw" ./cmd/ipsw)
```

Do not force these replacements onto another revision. For a newer `ipsw`,
inspect and revalidate the same two call sites instead. A locally built binary
and source checkout are passed explicitly; the script does not modify a global
`ipsw` installation.

## 2. Extract and symbolicate

`scripts/ios_ipsw_symbolicate.py run` performs:

1. `ipsw info --remote` and reads the reported `SystemOS` filename.
2. Downloads that AEA from the official IPSW and decrypts it with
   `scripts/ios_ipsw_aea_decrypt.go` in the pinned source module.
3. Mounts the DMG read-only, selects `arm64e_x1` before other caches (or
   `--cache-name`), and runs `ipsw dyld extract` for the requested image.
4. Requires `dwarfdump --uuid` to equal the crash UUID.
5. Computes `unslid = preferred base + frame offset`, runs
   `ipsw dyld a2s <cache> <unslid> -i`, and requires the containing image to
   match. Frames default to `#2`, `#3`, ...; use `--frame` to override them.

Example from Hands `9a613afa` (`iPhone19,4`, iOS 27.2.1 / 24B91034,
`UIKitCore` UUID `235D7342-AB15-3396-9F74-3E48D69EDC51`):

```bash
python3 "$REPO/scripts/ios_ipsw_symbolicate.py" run \
  --url 'https://updates.cdn-apple.com/2026FallFCS/a553d457-a2b6-4b9d-86f9-2f9d67631fd6/iPhone19,4_27.2.1_24B91034_Restore.ipsw' \
  --work-dir "$CASE_WORK/output" \
  --ipsw-bin "$CASE_WORK/ipsw" \
  --ipsw-source "$CASE_WORK/ipsw-source" \
  --image UIKitCore \
  --expected-uuid 235D7342-AB15-3396-9F74-3E48D69EDC51 \
  --preferred-base 0x1846d5000 \
  --offset 0xea7584 --offset 0x104a020 --offset 0x1049e38 \
  --offset 0x6b68ac --offset 0xea55c4 --offset 0xea5ce4 \
  --offset 0xa4cbc0 --offset 0xa4c2b4 --offset 0xa7d330 \
  --offset 0xa4c0bc --offset 0xa45ce4 --offset 0xa80e80 \
  --offset 0x59898c --offset 0x58191c
```

Expected first and last restored frames:

```text
#2 ... -[UIKeyboardMenuView supplementalVisibleFramesInView:] + 284
#15 ... -[UIKeyboardTaskQueue continueExecutionOnMainThread] + 412
```

For an already mounted cache, skip the download with `symbolicate`:

```bash
python3 "$REPO/scripts/ios_ipsw_symbolicate.py" symbolicate \
  --ipsw-bin "$CASE_WORK/ipsw" \
  --cache '/Volumes/<SystemOS>/System/Library/Caches/com.apple.dyld/dyld_shared_cache_arm64e_x1' \
  --image UIKitCore --preferred-base 0x1846d5000 \
  --offset 0xea7584 --output "$CASE_WORK/a2s-uikitcore.txt"
```

## 3. Outputs and cleanup

The work directory contains `ipsw-info.txt`, extraction/decryption logs,
`dwarfdump-uuid.txt`, `a2s-<image>.txt` and `manifest.json`. The manifest binds
source URL, build, SystemOS DMG, image UUID, preferred base and restored frames.
Check these before citing the result.

Do not switch to `atos` after changing the extracted Mach-O CPU subtype. The
extracted `arm64e.x1` image was not accepted by this machine's `atos`; the
cache-aware `ipsw dyld a2s` path above is the validated path and also checks
the containing image.

The default run detaches its DMG. With `--keep-mounted`, detach it explicitly:

```bash
hdiutil detach '/Volumes/<SystemOS>'
```

Preserve the small text evidence, then remove only the disposable AEA/DMG and
source/build directories. Never upload the IPSW, DMG, dyld cache, extracted
system binary, `ipsw` binary or Go build cache to Raft or the mobile repo.

## Focused validation

```bash
python3 scripts/test_ios_ipsw_cdn_compat.py
python3 scripts/test_ios_ipsw_symbolicate.py
python3 scripts/ios_ipsw_symbolicate.py --help
```

The tests use recorded command shapes and require no IPSW download. A real case
must additionally pass the runtime UUID and containing-image checks above.
