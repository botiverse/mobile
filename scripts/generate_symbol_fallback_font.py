#!/usr/bin/env python3
"""Build compose/shared/src/androidMain/res/font/raft_symbols_fallback.ttf.

The symbol fallback face Android message text uses after Space Grotesk / Space Mono and before
the system fonts (#proj-mobile:#628): arrows, math operators, technical symbols, dingbats and
similar symbols that the brand faces lack, so they never draw as Space Grotesk's boxed "?"
(.notdef) on a device whose system fonts do not cover them either (U+21BB on HUAWEI).

Sources (SIL OFL 1.1, google/fonts at GOOGLE_FONTS_COMMIT): Noto Sans Symbols (variable,
instanced at wght=400), Noto Sans Symbols 2 and Noto Sans Math. Each code point is taken from
the first of those that has it. Excluded on purpose:

- code points Space Grotesk or Space Mono already draw (the brand face always wins anyway);
- Emoji=Yes code points (Unicode emoji-data): they stay with the system / emoji font;
- GB 2312 symbols (○●★①→≤∑ ...): every Chinese system font has them, drawn at CJK width, and
  the web takes them from its CJK families too. A custom Android fallback outranks the system
  fonts whatever the text locale, so shipping them here would restyle common CJK punctuation.

Usage (needs fontTools; network access to GitHub and unicode.org):
    python3 -m venv /tmp/v && /tmp/v/bin/pip install fonttools
    /tmp/v/bin/python -I scripts/generate_symbol_fallback_font.py
Re-running with the same pins rebuilds the same file byte for byte.
"""

from __future__ import annotations

import io
import pathlib
import sys
import tempfile
import urllib.request

from fontTools import subset
from fontTools.merge import Merger
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

GOOGLE_FONTS_COMMIT = "97b86ff6f36da243cc5de16185f9e82eebec2970"
EMOJI_DATA_URL = "https://www.unicode.org/Public/16.0.0/ucd/emoji/emoji-data.txt"
SOURCES = [
    ("ofl/notosanssymbols/NotoSansSymbols%5Bwght%5D.ttf", True),
    ("ofl/notosanssymbols2/NotoSansSymbols2-Regular.ttf", False),
    ("ofl/notosansmath/NotoSansMath-Regular.ttf", False),
]

# Symbol blocks only: no letters, CJK, general punctuation or emoji planes.
BLOCKS = [
    (0x2100, 0x214F),  # Letterlike Symbols
    (0x2150, 0x218F),  # Number Forms
    (0x2190, 0x21FF),  # Arrows
    (0x2200, 0x22FF),  # Mathematical Operators
    (0x2300, 0x23FF),  # Miscellaneous Technical
    (0x2400, 0x243F),  # Control Pictures
    (0x2440, 0x245F),  # Optical Character Recognition
    (0x2460, 0x24FF),  # Enclosed Alphanumerics
    (0x2500, 0x257F),  # Box Drawing
    (0x2580, 0x259F),  # Block Elements
    (0x25A0, 0x25FF),  # Geometric Shapes
    (0x2600, 0x26FF),  # Miscellaneous Symbols
    (0x2700, 0x27BF),  # Dingbats
    (0x27C0, 0x27EF),  # Miscellaneous Mathematical Symbols-A
    (0x27F0, 0x27FF),  # Supplemental Arrows-A
    (0x2900, 0x297F),  # Supplemental Arrows-B
    (0x2980, 0x29FF),  # Miscellaneous Mathematical Symbols-B
    (0x2A00, 0x2AFF),  # Supplemental Mathematical Operators
    (0x2B00, 0x2BFF),  # Miscellaneous Symbols and Arrows
]

ROOT = pathlib.Path(__file__).resolve().parent.parent
BRAND_FONTS = [
    ROOT / "compose/shared/src/androidMain/res/font" / name
    for name in (
        "space_grotesk_regular.ttf",
        "space_mono_regular.ttf",
    )
]
OUTPUT = ROOT / "compose/shared/src/androidMain/res/font/raft_symbols_fallback.ttf"


def fetch(url: str) -> bytes:
    with urllib.request.urlopen(url, timeout=60) as response:
        return response.read()


def emoji_code_points() -> set[int]:
    out: set[int] = set()
    for line in fetch(EMOJI_DATA_URL).decode("utf-8").splitlines():
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        cps, prop = (part.strip() for part in line.split(";", 1))
        if prop != "Emoji":
            continue
        lo, _, hi = cps.partition("..")
        out.update(range(int(lo, 16), int(hi or lo, 16) + 1))
    return out


def gb2312_code_points() -> set[int]:
    out: set[int] = set()
    for lo, hi in BLOCKS:
        for cp in range(lo, hi + 1):
            try:
                chr(cp).encode("gb2312")
            except UnicodeEncodeError:
                continue
            out.add(cp)
    return out


VERTICAL_METRICS = (
    ("hhea", ("ascent", "descent", "lineGap")),
    ("OS/2", ("sTypoAscender", "sTypoDescender", "sTypoLineGap", "usWinAscent", "usWinDescent")),
)
USE_TYPO_METRICS = 1 << 7


def copy_vertical_metrics(brand: TTFont, font: TTFont) -> None:
    """Gives [font] [brand]'s line metrics, scaled from brand's unitsPerEm to font's."""
    scale = font["head"].unitsPerEm / brand["head"].unitsPerEm
    for table, fields in VERTICAL_METRICS:
        for field in fields:
            setattr(font[table], field, round(getattr(brand[table], field) * scale))
    os2 = font["OS/2"]
    os2.fsSelection = (os2.fsSelection & ~USE_TYPO_METRICS) | (brand["OS/2"].fsSelection & USE_TYPO_METRICS)
    for table, fields in VERTICAL_METRICS:
        for field in fields:
            got = getattr(font[table], field) / font["head"].unitsPerEm
            want = getattr(brand[table], field) / brand["head"].unitsPerEm
            assert abs(got - want) <= 0.5 / font["head"].unitsPerEm, f"{table}.{field}: {got} em != {want} em"


def main() -> int:
    wanted = {cp for lo, hi in BLOCKS for cp in range(lo, hi + 1)}
    brand: set[int] = set()
    for path in BRAND_FONTS:
        brand.update(TTFont(path).getBestCmap().keys())
    excluded = brand | emoji_code_points() | gb2312_code_points()
    remaining = wanted - excluded

    with tempfile.TemporaryDirectory() as tmp:
        parts: list[str] = []
        source_timestamp: int | None = None
        for index, (path, variable) in enumerate(SOURCES):
            font = TTFont(io.BytesIO(fetch(f"https://github.com/google/fonts/raw/{GOOGLE_FONTS_COMMIT}/{path}")))
            if source_timestamp is None:
                source_timestamp = font["head"].modified
            if variable:
                font = instancer.instantiateVariableFont(font, {"wght": 400})
            take = sorted(remaining & set(font.getBestCmap().keys()))
            remaining -= set(take)
            if not take:
                continue
            options = subset.Options()
            options.layout_features = []
            options.hinting = False
            options.name_IDs = ["*"]
            options.notdef_outline = True
            options.drop_tables += ["MATH", "GSUB", "GPOS", "GDEF", "STAT", "DSIG", "vhea", "vmtx", "gasp", "prep", "cvt ", "fpgm", "HVAR", "MVAR", "VVAR"]
            subsetter = subset.Subsetter(options)
            subsetter.populate(unicodes=take)
            subsetter.subset(font)
            out = pathlib.Path(tmp) / f"part{index}.ttf"
            font.save(out)
            parts.append(str(out))
            print(f"{path}: {len(take)} code points", file=sys.stderr)

        merged = Merger().merge(parts)
        for record in merged["name"].names:
            if record.nameID in (1, 4, 16):
                record.string = "Raft Symbols Fallback"
            elif record.nameID == 6:
                record.string = "RaftSymbolsFallback-Regular"
        # Space Grotesk's vertical metrics, scaled to this face's unitsPerEm: Android grows a line
        # to the tallest fallback font in it (fallback line spacing; the raft styles use
        # LineHeightStyle.Mode.Tight), and the merged Noto metrics (Math: 3105/2550 win metrics)
        # would make any line with a symbol taller than its neighbours. The fsSelection
        # USE_TYPO_METRICS bit is copied too, so every platform reads the same pair.
        # RaftSymbolFallbackLineHeightTest checks the line heights.
        copy_vertical_metrics(TTFont(BRAND_FONTS[0]), merged)
        # Byte-reproducible: keep the source's head timestamps instead of "now".
        merged.recalcTimestamp = False
        merged["head"].created = merged["head"].modified = source_timestamp
        merged.save(OUTPUT)

    cmap = TTFont(OUTPUT).getBestCmap()
    print(f"{OUTPUT.relative_to(ROOT)}: {len(cmap)} code points, {OUTPUT.stat().st_size} bytes", file=sys.stderr)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
