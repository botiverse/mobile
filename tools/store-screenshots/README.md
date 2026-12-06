# Store Screenshots CLI (`tools/store-screenshots`)

Standardized framing, resizing, compliance validation, review gallery, and store-upload packaging CLI for Raft Mobile App Store Connect and Google Play screenshots.

- **Zero pip dependencies**: uses Python 3 standard library + local headless Chromium (for HTML/CSS brand templates) + `ffmpeg` or Pillow when available (with a pure-Python fallback for RGBA-to-RGB flattening).
- **Raft v6 brand system**: Cream `#FFFAEF` canvas, Space Grotesk + Space Mono fonts from `compose/designsystem/src/commonMain/composeResources/font`, yellow highlighter `[marked]` text, `|` no-break phrase hints, and `‖` explicit line breaks.
- **Store compliance built in**: outputs strictly opaque 24-bit RGB PNGs (no alpha channel), exact App Store Connect display-type dimensions, Google Play size/aspect/byte limits, shot-count caps, and ready-to-upload ZIP bundles.

## Supported Presets

Run `python3 tools/store-screenshots/cli.py presets` to print the authoritative table:

| Preset | Store | Display Type / Bucket | Dimensions | Max Shots |
|---|---|---|---|---|
| `ios-iphone-69` | App Store | `APP_IPHONE_67` | `1320×2868` | 10 |
| `ios-iphone-65` | App Store | `APP_IPHONE_65` | `1284×2778` | 10 |
| `ios-ipad-13` | App Store | `APP_IPAD_PRO_3GEN_129` | `2064×2752` | 10 |
| `ios-duo-inner` | App Store | `APP_IPHONE_DUO` | `2853×2007` | 10 |
| `ios-duo-outer` | App Store | `APP_IPHONE_DUO` | `1398×2034` | 10 |
| `android-phone` | Google Play | `phoneScreenshots` | `1080×1920` | 8 |
| `android-tablet-10` | Google Play | `tenInchScreenshots` | `1600×2560` | 8 |
| `play-feature-graphic` | Google Play | `featureGraphic` | `1024×500` | 1 |

## Quick Usage

### 1. Batch render from config (+ preview HTML + upload ZIPs)

```bash
python3 tools/store-screenshots/cli.py render \
  --config tools/store-screenshots/config.raft.example.json \
  --raw-dir ./raw-shots \
  --out-dir ./out-store-shots \
  --targets ios-iphone-69,android-phone,play-feature-graphic \
  --locales en-US,zh-Hans,ja \
  --preview --zip
```

Raw PNG lookup order per `(target, locale, sceneKey)`:
1. `<raw-dir>/<target>/<locale>/<sceneKey>.png`
2. `<raw-dir>/<target>/<lang>/<sceneKey>.png` (e.g. `en` for `en-US`)
3. `<raw-dir>/<locale>/<sceneKey>.png`
4. `<raw-dir>/<lang>/<sceneKey>.png`
5. `<raw-dir>/<sceneKey>.png`

Outputs:
- `<out-dir>/<target>/<locale>/<NN>-<sceneKey>.png` (opaque 24-bit RGB)
- `<out-dir>/manifest.json` (dimensions, byte sizes, SHA-256)
- `<out-dir>/index.html` (self-contained Raft Artifact review gallery with locale/target filters & lightbox)
- `<out-dir>/packages/app-store-upload.zip` & `<out-dir>/packages/google-play-upload.zip`

### 2. Frame a single screenshot

```bash
python3 tools/store-screenshots/cli.py frame \
  --preset ios-iphone-69 \
  --input ./raw/01-chat.png \
  --output ./out/01-chat.png \
  --locale en-US \
  --accent yellow \
  --headline "Team chat with [AI agents]" \
  --sub "Humans and AI teammates, in one place"
```

### 3. Resize or flatten existing screenshots

```bash
# Aspect-preserving contain with Cream #FFFAEF padding, opaque RGB PNG
python3 tools/store-screenshots/cli.py resize \
  --preset ios-iphone-65 \
  --input ./ios-iphone-69/en-US \
  --output ./ios-iphone-65/en-US \
  --fit contain

# Strip alpha channel in place / to a new file
python3 tools/store-screenshots/cli.py flatten \
  --input ./shot-rgba.png \
  --output ./shot-rgb.png
```

### 4. Validate store compliance

```bash
# Auto-detect all preset folders inside an output root
python3 tools/store-screenshots/cli.py validate ./out-store-shots

# Or validate a single preset directory / file
python3 tools/store-screenshots/cli.py validate ./out-store-shots/ios-iphone-69 --preset ios-iphone-69
```

## Running Tests

```bash
python3 -m unittest discover -s tools/store-screenshots -v
```
