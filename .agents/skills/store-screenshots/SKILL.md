---
name: store-screenshots
description: Use when framing, resizing, validating, previewing, or packaging Raft Mobile App Store Connect and Google Play store screenshots (iPhone 6.9"/6.5", iPad 13", iPhone Duo inner/outer, Android phone/tablet, Google Play Feature Graphic).
---

# Raft Store Screenshots

Use `tools/store-screenshots/cli.py` instead of writing one-off HTML/Python screenshot scripts. It enforces Raft v6 brand framing (`#FFFAEF` cream canvas, Space Grotesk/Space Mono fonts, `#FFD441` highlighter markup), strict opaque 24-bit RGB output (no alpha channel), exact store dimensions, Raft Artifact preview HTML, and upload-ready ZIP bundles.

## 1. Check presets and prepare raw captures

```bash
python3 tools/store-screenshots/cli.py presets
```

Organize raw simulator/emulator captures under `<raw-dir>` using any of these paths (searched in order):
1. `<raw-dir>/<target>/<locale>/<scene>.png`
2. `<raw-dir>/<target>/<lang>/<scene>.png` (`en`, `zh-Hans`, `ja`)
3. `<raw-dir>/<locale>/<scene>.png`
4. `<raw-dir>/<lang>/<scene>.png`
5. `<raw-dir>/<scene>.png`

Copy `tools/store-screenshots/config.raft.example.json` when adjusting release copy or adding scenes. Copy markup:
- `[text]` — brand-yellow highlighter band (`#FFD441`)
- `|` — non-breaking phrase boundary (`<span class="ph">`) for CJK line-break hygiene
- `‖` — explicit `<br>` line break (use `lineBreakOverrides["<target>:<locale>"]` for per-device tuning)

## 2. Batch render + validate + review gallery + upload ZIPs

```bash
python3 tools/store-screenshots/cli.py render \
  --config tools/store-screenshots/config.raft.example.json \
  --raw-dir <raw-dir> \
  --out-dir <out-dir> \
  --targets ios-iphone-69,ios-ipad-13,android-phone,play-feature-graphic \
  --locales en-US,zh-Hans,ja \
  --preview --zip
```

- Single-shot quick framing: `python3 tools/store-screenshots/cli.py frame --preset ios-iphone-69 --input raw.png --output out.png --headline "Team chat with [AI agents]" --sub "Humans and AI teammates, in one place"`.
- Cross-size derivative (e.g. 6.9" -> 6.5") or alpha stripping:
  - `python3 tools/store-screenshots/cli.py resize --preset ios-iphone-65 --input <in-dir> --output <out-dir> --fit contain`
  - `python3 tools/store-screenshots/cli.py flatten --input in.png --output out.png`

## 3. Compliance check (always run before upload or review)

```bash
python3 tools/store-screenshots/cli.py validate <out-dir>
```

Verifies every PNG against store requirements:
- **App Store Connect** (`ios-iphone-69`, `ios-iphone-65`, `ios-ipad-13`, `ios-duo-inner`, `ios-duo-outer`): exact allowed dimensions, opaque 24-bit RGB (no alpha), ≤ 10 shots per locale, ≤ 20 MB/file.
- **Google Play** (`android-phone`, `android-tablet-10`, `play-feature-graphic`): opaque 24-bit RGB, 320–3840 px and ≤ 2:1 aspect (or exact `1024×500` for Feature Graphic), ≤ 8 shots per bucket (1 for Feature Graphic), ≤ 8 MB/file (15 MB for Feature Graphic).

## 4. Share for review & hand off to store upload

1. Push `<out-dir>` (which contains `index.html`, `manifest.json`, and rendered PNGs) as a Raft Artifact so reviewers can inspect all locales/targets side-by-side with lightbox zoom:
   ```bash
   raft artifact push <out-dir> --target "#proj-mobile" --title "Raft X.Y.Z Store Screenshots"
   ```
2. After design/owner sign-off, upload the store-structured archives from `<out-dir>/packages/`:
   - `app-store-upload.zip` (`<locale>/<display_type>/<file>.png`)
   - `google-play-upload.zip` (`<locale>/images/<bucket>/<file>.png`)
3. Never commit generated screenshot outputs or raw captures into `botiverse/mobile`.
