# latex-renderer 1.9.0-raft.1 (patched LaTeX renderer for iOS)

See [`third_party/compose-ui-1.13.0/README.md`](../compose-ui-1.13.0/README.md) for what
`third_party/` is and how these patched builds are published. This entry uses the same helpers
(`reversion_artifact.py`, `compare_with_official.py`, `upload_maven_dir.sh`) from that directory.

## This entry

| | |
|---|---|
| Upstream | [huarangmeng/latex](https://github.com/huarangmeng/latex) tag `release-1.9.0` = `0c36f3ee705c82e70f22d841f10a89cdec45fdb9` (the source of `io.github.huarangmeng:latex-renderer:1.9.0`) |
| Rebuilt artifacts | `io.github.huarangmeng:latex-renderer-iosarm64` and `:latex-renderer-iossimulatorarm64`, version `1.9.0-raft.1` |
| Not rebuilt | everything else: the root `latex-renderer` module, `latex-parser`, `latex-base` and all other targets stay on the official 1.9.0 |
| Patches | `0001-apple-glyph-width-from-glyph-ids.patch` (the fix, `appleMain` only); `0002-ios-simulator-glyph-regression-tests.patch` (tests only: runs the Skia glyph tests on `iosSimulatorArm64` and adds the regression tests; nothing it touches is published) |
| Workflow | `.github/workflows/latex-renderer-patch.yml` (`workflow_dispatch` only; `publish` input, default `false`) |
| Repository secrets | the Compose UI patch's `COMPOSE_PATCH_MAVEN_URL` / `_USER` / `_TOKEN` (same repository); read only by the publish step |

### Why

iOS SIGABRT while laying out a formula (Hands `4048b989`, `f67238e4`, `09e9da2a` on 1.30.0; earlier
iPad `01d87c01`: `SkTypeface_Mac::onCharsToGlyphs` <- `Font.measureTextWidth`).

`measureGlyphBounds` in `GlyphBoundsProvider.apple.kt` gets the glyph ids with
`font.getStringGlyphs(text)` (code points, correct) and the width with
`font.measureTextWidth(text)`. On Kotlin/Native, Skiko (0.156.1, and its `master` as of 2026-12-21) turns the `String` into a
zero-terminated **UTF-8** byte array (`InteropScope.toInterop(String)` ->
`convertToZeroTerminatedString`), but `Font.cc`'s `_nMeasureTextWidth` calls
`SkFont::measureText(str, len * sizeof(KChar), SkTextEncoding::kUTF16, ...)` with `len` =
`text.length`. Skia therefore reads `2 * length` bytes of a `length + 1` byte UTF-8 buffer as
UTF-16:

- one non-ASCII BMP character (`α`, `≤`, `−`) gets the advance of whatever character its first two UTF-8
  bytes spell. 1.9.0 is the first version that reads this width, for single letters and symbols in some
  two-dimensional layouts (`prepareBundledGlyphOutline` -> `PreparedMathRun`). The 20 sampled
  layouts below came out the same unpatched (run 50715834738), so no wrong spacing has been seen;
- multi-character ASCII (named operators, `\text{…}` runs) reads past the end of the buffer into
  whatever the heap holds there; text of 9+ ASCII characters already leaves the 8-byte-rounded
  allocation;
- when those bytes form an unpaired surrogate, `SkUTF::CountUTF16` returns -1, `SkAutoToGlyphs` turns it into a
  `SIZE_MAX` glyph count, and `SkTypeface_Mac::onCharsToGlyphs` aborts on the impossible
  allocation.

The JVM passes real UTF-16 (`GetStringCritical`), so desktop is not affected; Android measures with
`Paint`. Upstream still makes the call in 1.9.0 (its #65 only skips unpaired surrogates in the input, and 1.9.0
returns early for characters the font has no glyph for).
The app's earlier guard (formulas with any surrogate show as source, `RaftMarkdownMath.kt`) does not
cover this: plain ASCII reaches the same abort.

### The fix

`inkWidth = font.getWidths(glyphIds).sum()`: the advance sum of the glyph ids already computed
for the bounds. `SkFont::measureText` without a paint returns the same sum (same canonicalized
strike, no kerning), so the value is what the old call returned whenever it read the text
correctly.

### Checks the workflow runs (iOS simulator)

1. **Unpatched source** (only `0002` applied), one Gradle run per case because an abort kills the
   test process: `layoutFingerprint` (must pass; it is the baseline), then, for the record, the abort
   cases (whether they abort depends on the heap) and the two width cases (wrong widths do not). Exit
   codes and abort markers go to the job summary and the `latex-renderer-patch-test-reports` artifact.
2. **Patched**: `GlyphBoundsTextEncodingTest` (multi-character ASCII, BMP symbols, `ℝ`/`\mathbb{R}`,
   non-BMP, unpaired surrogates in every KaTeX font; width equals the old call for single ASCII
   characters, is additive, and is the character's own advance for single non-ASCII ones) and the
   upstream `SkiaPlatformRenderingTest` on `iosSimulatorArm64`; `GlyphBoundsWidthJvmTest` on the JVM,
   where the old call is correct, checks the advance sum equals `measureTextWidth` for multi-character
   ASCII, BMP and non-BMP text.
3. **Layout**: the SVG fingerprints (size, length, FNV hash) of 10 formulas at 2 sizes. Formulas laid
   out from ASCII letters only must equal the unpatched build; those with a non-ASCII letter or symbol
   may change (the width fix above). The JVM's sizes are printed beside them for reference.
4. Build with `-PVERSION=1.9.0` (as upstream's publish workflow), publish the two target
   publications to a local Maven repository (signing uses a throwaway key; signatures are dropped),
   re-version to `1.9.0-raft.1`, then the same metadata/manifest comparison and `klib dump-abi`
   check against the official 1.9.0 klibs as the Compose UI patch.

### Device check before shipping

The simulator covers the measuring; check on a real iPhone/iPad that formulas with named operators
(`\lim`, `\max`, `\operatorname{…}`), `\text{…}` runs, `\mathbb{R}`, Greek letters and relations
(`\alpha \le \pi`) are spaced like Android.

### When to remove

The root cause is Skiko reading the `String` as UTF-16 on Kotlin/Native. The fix is
[JetBrains/skiko#1397](https://github.com/JetBrains/skiko/pull/1397) (open as of 2026-12-21). It reaches
the app through a Compose Multiplatform release that depends on a Skiko with that change; check the
Skiko version of the Compose release, then remove this patch when the app upgrades to it. An upstream
latex-renderer whose Apple actual no longer calls `Font.measureTextWidth(String)` would do as well.

Then delete the app's pin (`raft.latexRendererPatch.*`), this directory and the workflow, and stop
publishing `1.9.0-raft.N`. To make a new revision, change the patches and bump `PATCHED_VERSION` in the
workflow.
