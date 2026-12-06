"""HTML/CSS marketing screenshot renderer, validator, Raft Artifact gallery generator, and store ZIP packager."""
from __future__ import annotations

import concurrent.futures
import glob
import hashlib
import html
import json
import os
import shutil
import subprocess
import tempfile
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

from png_utils import PngInfo, flatten_to_opaque_rgb_png, inspect_png
from presets import PRESETS, StorePreset, get_preset

# Approved Raft Store Marketing Palette (v6 highlighter-marker style)
INK = "#141111"
CREAM = "#FFFAEF"
YELLOW = "#FFD441"
PINK = "#FE7DA8"
CYAN = "#28CCF3"
LIME = "#A9D877"
LAVENDER = "#BBAFE6"
ORANGE = "#F8A16F"
DEFAULT_HIGHLIGHT = "#FFD441"

ACCENT_HEX = {
    "yellow": YELLOW,
    "lavender": LAVENDER,
    "lime": LIME,
    "orange": ORANGE,
    "cyan": CYAN,
    "pink": PINK,
}

ACCENT_GLOW_RGBA = {
    YELLOW: "rgba(255, 212, 65, 0.24)",
    LAVENDER: "rgba(187, 175, 230, 0.26)",
    LIME: "rgba(169, 216, 119, 0.24)",
    ORANGE: "rgba(248, 161, 111, 0.24)",
    CYAN: "rgba(40, 204, 243, 0.22)",
    PINK: "rgba(254, 125, 168, 0.22)",
}

DEFAULT_LOCALE_DIR_MAP = {
    "en": "en-US",
    "en-US": "en-US",
    "zh-Hans": "zh-Hans",
    "zh-CN": "zh-Hans",
    "ja": "ja",
    "ja-JP": "ja",
}


def repo_root() -> Path:
    return Path(__file__).resolve().parent.parent.parent


def default_font_dir() -> Path:
    return repo_root() / "compose" / "designsystem" / "src" / "commonMain" / "composeResources" / "font"


def discover_chrome_binary(explicit: Optional[str] = None) -> str:
    """Locate a headless Chromium / Chrome binary without hardcoded user paths."""
    candidates: List[str] = []
    if explicit:
        candidates.append(explicit)
    for env_key in ("STORE_SCREENSHOTS_CHROME", "CHROME_PATH", "CHROMIUM_PATH"):
        val = os.environ.get(env_key, "").strip()
        if val:
            candidates.append(val)

    home = Path.home()
    for pattern in (
        str(home / ".cache" / "ms-playwright" / "chromium-*" / "chrome-linux64" / "chrome"),
        str(home / ".cache" / "ms-playwright" / "chromium-*" / "chrome-linux" / "chrome"),
        str(home / ".cache" / "ms-playwright" / "chromium-*" / "chrome-mac*" / "Chromium.app" / "Contents" / "MacOS" / "Chromium"),
        str(home / ".cache" / "ms-playwright" / "chromium_headless_shell-*" / "chrome-headless-shell-linux64" / "chrome-headless-shell"),
    ):
        matches = sorted(glob.glob(pattern), reverse=True)
        candidates.extend(matches)

    for mac_path in (
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
        "/Applications/Chromium.app/Contents/MacOS/Chromium",
    ):
        candidates.append(mac_path)

    for cmd in ("google-chrome", "chromium", "chromium-browser"):
        found = shutil.which(cmd)
        if found:
            candidates.append(found)

    for path in candidates:
        if path and os.path.isfile(path) and os.access(path, os.X_OK):
            return path
    raise RuntimeError(
        "No headless Chrome/Chromium binary found. Install Playwright Chromium or pass --chrome / set STORE_SCREENSHOTS_CHROME."
    )


def resolve_accent_hex(accent: Optional[str]) -> str:
    if not accent:
        return YELLOW
    key = accent.strip()
    if key.lower() in ACCENT_HEX:
        return ACCENT_HEX[key.lower()]
    if key.startswith("#"):
        return key.upper()
    return YELLOW


def resolve_glow_rgba(accent_hex: str) -> str:
    return ACCENT_GLOW_RGBA.get(accent_hex.upper(), "rgba(255, 212, 65, 0.24)")


def locale_lang_tag(locale: str) -> str:
    low = locale.lower()
    if low.startswith("zh"):
        return "zh-Hans"
    if low.startswith("ja"):
        return "ja"
    return "en"


def font_sans_stack(lang: str) -> str:
    if lang == "ja":
        return "'Space Grotesk','Noto Sans CJK JP','Noto Sans JP','Hiragino Sans','Noto Sans CJK SC',sans-serif"
    return "'Space Grotesk','Noto Sans CJK SC','Noto Sans SC','PingFang SC','Noto Sans CJK JP',sans-serif"


def font_mono_stack(lang: str) -> str:
    return f"'Space Mono',{font_sans_stack(lang)}"


def build_fonts_css(font_dir: Optional[Path] = None) -> str:
    fdir = font_dir or default_font_dir()
    faces = [
        ("Space Grotesk", 400, fdir / "space_grotesk_regular.ttf"),
        ("Space Grotesk", 500, fdir / "space_grotesk_medium.ttf"),
        ("Space Grotesk", 600, fdir / "space_grotesk_semibold.ttf"),
        ("Space Grotesk", 700, fdir / "space_grotesk_bold.ttf"),
        ("Space Mono", 400, fdir / "space_mono_regular.ttf"),
        ("Space Mono", 700, fdir / "space_mono_bold.ttf"),
    ]
    rules = []
    for family, weight, path in faces:
        if path.is_file():
            rules.append(f"@font-face{{font-family:'{family}';font-weight:{weight};src:url('file://{path}')}}")
    return "\n".join(rules)


def format_copy_markup(text: str, cls: str = "m") -> str:
    """Render Raft store-copy markup:
    - `[phrase]` -> yellow highlighter band `<span class="m">phrase</span>`
    - `|` -> non-breaking phrase wrapper (`<span class="ph">...</span><wbr>...`)
    - `‖` -> explicit hard line break `<br>`
    """
    def one(seg: str) -> str:
        escaped = html.escape(seg)
        return (
            escaped.replace("[", f'<span class="{cls}">')
            .replace("]", "</span>")
            .replace("‖", "<br>")
        )

    if "|" not in text:
        return one(text)
    return "<wbr>".join(f'<span class="ph">{one(seg)}</span>' for seg in text.split("|"))


def _shared_base_css(lang: str, highlight: str, font_dir: Optional[Path] = None) -> str:
    return f"""
{build_fonts_css(font_dir)}
* {{ box-sizing: border-box; margin: 0; padding: 0; }}
.ph {{ white-space: nowrap; }}
.m {{
  background: linear-gradient(transparent 47%, {highlight} 47% 92%, transparent 92%);
  border-radius: 3px;
  padding: 0 .12em;
  margin: 0 -.12em;
  white-space: nowrap;
  line-height: 1.3;
  -webkit-box-decoration-break: clone;
  box-decoration-break: clone;
}}
"""


def _kicker_html(kicker: str, badge: Optional[str]) -> str:
    badge_html = f'<span class="mode-chip">{html.escape(badge)}</span>' if badge else ""
    return f'<div class="kicker-row"><span class="kicker">{html.escape(kicker)}</span>{badge_html}</div>'


def render_portrait_device_html(
    preset: StorePreset,
    raw_png: str,
    locale: str,
    headline: str,
    sub: str,
    accent: str = YELLOW,
    kicker: str = "RAFT",
    badge: Optional[str] = None,
    highlight: str = DEFAULT_HIGHLIGHT,
    image_fit: str = "cover",
    font_dir: Optional[Path] = None,
) -> str:
    w, h = preset.width, preset.height
    lang = locale_lang_tag(locale)
    cjk = lang != "en"
    accent_hex = resolve_accent_hex(accent)
    glow = resolve_glow_rgba(accent_hex)
    scale = w / 1320.0

    # Device shell geometry tuned per device family
    if preset.frame_style == "ipad":
        hl_size = round((86 if lang == "ja" else (94 if cjk else 96)) * (w / 2064.0))
        sub_size = round(44 * (w / 2064.0))
        top_pad = f"{round(108 * (w / 2064.0))}px {round(124 * (w / 2064.0))}px 0"
        dev_w = round(w * 0.80)
        dev_h = round(dev_w * (2752.0 / 2064.0))
        shell_r, bez_r, scr_r = 58, 46, 30
        shell_pad, bez_pad = 12, 24
        chassis_bg = "linear-gradient(155deg, #ebe8e1 0%, #a5a199 30%, #f4f2ec 58%, #827e77 100%)"
        notch_html = ""
    elif preset.frame_style == "android_tablet":
        hl_size = round((78 if lang == "ja" else (86 if cjk else 88)) * (w / 1600.0))
        sub_size = round(40 * (w / 1600.0))
        top_pad = f"{round(96 * (w / 1600.0))}px {round(104 * (w / 1600.0))}px 0"
        dev_w = round(w * 0.80)
        dev_h = round(dev_w * (2560.0 / 1600.0))
        shell_r, bez_r, scr_r = 48, 38, 24
        shell_pad, bez_pad = 10, 20
        chassis_bg = "linear-gradient(155deg, #3c3d42 0%, #202124 45%, #4a4c52 75%, #1d1e21 100%)"
        notch_html = ""
    elif preset.frame_style == "android_phone":
        hl_size = round((70 if lang == "ja" else (76 if cjk else 78)) * (w / 1080.0))
        sub_size = round(35 * (w / 1080.0))
        top_pad = f"{round(76 * (w / 1080.0))}px {round(72 * (w / 1080.0))}px 0"
        dev_w = round(w * 0.78)
        dev_h = round(dev_w * (20.0 / 9.4))
        shell_r, bez_r, scr_r = round(54 * w / 1080.0), round(44 * w / 1080.0), round(34 * w / 1080.0)
        shell_pad, bez_pad = round(9 * w / 1080.0), round(14 * w / 1080.0)
        chassis_bg = "linear-gradient(155deg, #3f4147 0%, #1f2024 42%, #52555d 72%, #1d1e22 100%)"
        notch_html = '<div class="punch-hole"></div>'
    else:  # ios-iphone-69 / ios-iphone-65
        hl_size = round((82 if lang == "ja" else (88 if cjk else 92)) * scale)
        sub_size = round(42 * scale)
        top_pad = f"{round(104 * scale)}px {round(88 * scale)}px 0"
        dev_w = round(w * 0.785)
        dev_h = round(dev_w * (2868.0 / 1320.0))
        shell_r, bez_r, scr_r = round(84 * scale), round(72 * scale), round(56 * scale)
        shell_pad, bez_pad = round(12 * scale), round(18 * scale)
        chassis_bg = "linear-gradient(155deg, #ebe8e1 0%, #9b978f 24%, #f4f2ec 50%, #7d7972 78%, #cfcbc3 100%)"
        notch_html = '<div class="dynamic-island"></div>'

    kicker_fs = round(30 * max(0.82, min(1.25, w / 1320.0)))
    chip_fs = round(25 * max(0.82, min(1.25, w / 1320.0)))
    dot_step = round(42 * max(0.85, min(1.2, w / 1320.0)))

    return f"""<!doctype html><html lang="{lang}"><head><meta charset="utf-8"><style>
{_shared_base_css(lang, highlight, font_dir)}
html, body {{ width: {w}px; height: {h}px; overflow: hidden; }}
body {{
  font-family: {font_sans_stack(lang)};
  color: {INK};
  background:
    radial-gradient(ellipse {round(w * 0.85)}px {round(h * 0.45)}px at 50% 70%, {glow} 0%, transparent 68%),
    radial-gradient(rgba(20,17,17,0.10) 2px, transparent 2.6px),
    {CREAM};
  background-size: 100% 100%, {dot_step}px {dot_step}px, 100% 100%;
  background-position: 0 0, {dot_step // 2}px {dot_step // 2}px, 0 0;
  display: flex;
  flex-direction: column;
}}
.top-col {{ padding: {top_pad}; z-index: 10; }}
.kicker-row {{ display: flex; align-items: center; gap: 14px; margin-bottom: {round(28 * max(0.85, scale))}px; }}
.kicker {{
  display: inline-block;
  font-family: {font_mono_stack(lang)};
  font-weight: 700;
  font-size: {kicker_fs}px;
  letter-spacing: 1.4px;
  background: {INK};
  color: {CREAM};
  padding: 9px 20px;
  border-radius: 11px;
}}
.mode-chip {{
  display: inline-block;
  font-weight: 600;
  font-size: {chip_fs}px;
  background: rgba(255,255,255,0.88);
  color: #3f3836;
  border: 2.5px solid rgba(20,17,17,0.20);
  padding: 7px 18px;
  border-radius: 999px;
}}
h1 {{
  font-weight: 700;
  font-size: {hl_size}px;
  line-height: {1.30 if cjk else 1.12};
  letter-spacing: -1.8px;
  text-wrap: balance;
}}
.sub {{
  margin-top: {round(24 * max(0.85, scale))}px;
  font-size: {sub_size}px;
  line-height: 1.40;
  font-weight: 500;
  color: #3f3836;
}}
.stage {{
  flex: 1;
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding-top: {round(42 * max(0.85, scale))}px;
  position: relative;
}}
.device-shell {{
  position: relative;
  width: {dev_w}px;
  height: {dev_h}px;
  padding: {shell_pad}px;
  border-radius: {shell_r}px;
  background: {chassis_bg};
  box-shadow:
    inset 0 2px 3px rgba(255,255,255,0.72),
    inset 0 -3px 4px rgba(0,0,0,0.34),
    0 28px 64px rgba(20,17,17,0.22),
    0 8px 22px rgba(20,17,17,0.12);
}}
.device-bezel {{
  position: relative;
  width: 100%;
  height: 100%;
  background: #121214;
  padding: {bez_pad}px;
  border-radius: {bez_r}px;
  box-shadow: inset 0 1px 0 rgba(255,255,255,0.12);
}}
.device-screen {{
  position: relative;
  width: 100%;
  height: 100%;
  overflow: hidden;
  border-radius: {scr_r}px;
  background: #ffffff;
}}
.device-screen img {{
  display: block;
  width: 100%;
  height: 100%;
  object-fit: {image_fit};
  object-position: top center;
}}
.dynamic-island {{
  position: absolute;
  top: {round(20 * scale)}px;
  left: 50%;
  transform: translateX(-50%);
  width: {round(240 * scale)}px;
  height: {round(66 * scale)}px;
  border-radius: 999px;
  background: #0d0d0f;
  z-index: 20;
  box-shadow: inset 0 1px 2px rgba(255,255,255,0.10);
}}
.punch-hole {{
  position: absolute;
  top: {round(18 * w / 1080.0)}px;
  left: 50%;
  transform: translateX(-50%);
  width: {round(28 * w / 1080.0)}px;
  height: {round(28 * w / 1080.0)}px;
  border-radius: 50%;
  background: #0d0d0f;
  z-index: 20;
}}
</style></head><body>
  <div class="top-col">
    {_kicker_html(kicker, badge)}
    <h1>{format_copy_markup(headline)}</h1>
    <p class="sub">{format_copy_markup(sub)}</p>
  </div>
  <div class="stage">
    <div class="device-shell">
      <div class="device-bezel">
        <div class="device-screen">
          <img src="file://{os.path.abspath(raw_png)}" alt="">
          {notch_html}
        </div>
      </div>
    </div>
  </div>
</body></html>"""


def render_duo_inner_html(
    raw_png: str,
    locale: str,
    headline: str,
    sub: str,
    accent: str = YELLOW,
    kicker: str = "RAFT",
    badge: Optional[str] = None,
    highlight: str = DEFAULT_HIGHLIGHT,
    font_dir: Optional[Path] = None,
) -> str:
    w, h = 2853, 2007
    lang = locale_lang_tag(locale)
    cjk = lang != "en"
    accent_hex = resolve_accent_hex(accent)
    glow = resolve_glow_rgba(accent_hex)
    hl_size = 82 if lang == "ja" else (90 if cjk else 92)
    default_badge = {"zh-Hans": "展开 · 内屏横屏", "ja": "開いた状態 · メイン画面"}.get(lang, "Unfolded · Inner screen")
    mode_tag = badge or default_badge
    return f"""<!doctype html><html lang="{lang}"><head><meta charset="utf-8"><style>
{_shared_base_css(lang, highlight, font_dir)}
html, body {{ width: {w}px; height: {h}px; overflow: hidden; }}
body {{
  font-family: {font_sans_stack(lang)};
  color: {INK};
  background:
    radial-gradient(ellipse 1350px 1150px at 66% 52%, {glow} 0%, transparent 66%),
    radial-gradient(rgba(20,17,17,0.10) 2px, transparent 2.6px),
    {CREAM};
  background-size: 100% 100%, 44px 44px, 100% 100%;
  background-position: 0 0, 22px 22px, 0 0;
  display: flex;
  flex-direction: row;
}}
.left-col {{
  width: 920px;
  flex: none;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 0 44px 0 92px;
  z-index: 10;
}}
.kicker-row {{ display: flex; align-items: center; gap: 14px; margin-bottom: 38px; }}
.kicker {{
  display: inline-block;
  font-family: {font_mono_stack(lang)};
  font-weight: 700;
  font-size: 32px;
  letter-spacing: 1.4px;
  background: {INK};
  color: {CREAM};
  padding: 10px 22px;
  border-radius: 12px;
}}
.mode-chip {{
  display: inline-block;
  font-weight: 600;
  font-size: 26px;
  background: rgba(255,255,255,0.85);
  color: #3f3836;
  border: 2.5px solid rgba(20,17,17,0.22);
  padding: 9px 18px;
  border-radius: 999px;
}}
h1 {{
  font-weight: 700;
  font-size: {hl_size}px;
  line-height: {1.32 if cjk else 1.12};
  letter-spacing: -2px;
  text-wrap: balance;
}}
.sub {{
  margin-top: 38px;
  font-size: 44px;
  line-height: 1.44;
  font-weight: 500;
  color: #3f3836;
  max-width: 720px;
}}
.stage {{
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 90px 96px 90px 20px;
}}
.duo-flat-wrap {{ position: relative; width: 1760px; height: 1250px; }}
.duo-flat-floor {{
  position: absolute; left: 4%; right: 4%; bottom: -42px; height: 70px; border-radius: 50%;
  background: radial-gradient(ellipse at center, rgba(20,17,17,0.24) 0%, rgba(20,17,17,0.09) 50%, transparent 74%);
  filter: blur(18px);
}}
.duo-hinge-cap {{
  position: absolute; left: 50%; transform: translateX(-50%); width: 54px; height: 21px; z-index: 30;
  background: linear-gradient(to right, #56534e 0%, #c8c4bc 25%, #f5f3ee 50%, #9b978e 75%, #484541 100%);
  border: 1.5px solid rgba(20,17,17,0.48);
  box-shadow: 0 2px 6px rgba(0,0,0,0.34), inset 0 1px 1px rgba(255,255,255,0.82);
}}
.duo-hinge-cap.top {{ top: -6px; border-radius: 7px 7px 9px 9px; }}
.duo-hinge-cap.bottom {{ bottom: -6px; border-radius: 9px 9px 7px 7px; }}
.duo-flat-bezel-notch {{
  position: absolute; left: 50%; transform: translateX(-50%); width: 10px; height: 20px; z-index: 26;
  background: linear-gradient(to right, rgba(255,255,255,0.05), rgba(255,255,255,0.22), rgba(0,0,0,0.45), rgba(255,255,255,0.08));
}}
.duo-flat-bezel-notch.top {{ top: 11px; }}
.duo-flat-bezel-notch.bottom {{ bottom: 11px; }}
.duo-flat-shell {{
  position: relative; width: 100%; height: 100%; padding: 11px; border-radius: 50px;
  background: linear-gradient(155deg, #ebe8e1 0%, #9b978f 22%, #f4f2ec 48%, #7d7972 74%, #cfcbc3 100%);
  box-shadow: inset 0 2px 2px rgba(255,255,255,0.85), inset 0 -2px 3px rgba(0,0,0,0.34),
              0 24px 54px rgba(20,17,17,0.18), 0 6px 18px rgba(20,17,17,0.10);
}}
.duo-flat-bezel {{
  position: relative; width: 100%; height: 100%; background: #121214; padding: 20px; border-radius: 40px;
  box-shadow: inset 0 1px 0 rgba(255,255,255,0.11);
}}
.duo-flat-screen {{
  position: relative; width: 100%; height: 100%; overflow: hidden; background: #fff; border-radius: 26px;
}}
.duo-flat-screen img {{ display: block; width: 100%; height: 100%; object-fit: contain; }}
.duo-flat-crease {{
  position: absolute; left: 50%; top: 0; bottom: 0; width: 16px; transform: translateX(-50%); z-index: 15;
  background: linear-gradient(to right, rgba(20,17,17,0) 0%, rgba(20,17,17,0.045) 36%, rgba(255,255,255,0.26) 50%, rgba(20,17,17,0.038) 64%, rgba(20,17,17,0) 100%);
}}
</style></head><body>
  <div class="left-col">
    {_kicker_html(kicker, mode_tag)}
    <h1>{format_copy_markup(headline)}</h1>
    <p class="sub">{format_copy_markup(sub)}</p>
  </div>
  <div class="stage">
    <div class="duo-flat-wrap">
      <div class="duo-flat-floor"></div>
      <div class="duo-hinge-cap top"></div>
      <div class="duo-hinge-cap bottom"></div>
      <div class="duo-flat-bezel-notch top"></div>
      <div class="duo-flat-bezel-notch bottom"></div>
      <div class="duo-flat-shell">
        <div class="duo-flat-bezel">
          <div class="duo-flat-screen">
            <img src="file://{os.path.abspath(raw_png)}" alt="">
            <div class="duo-flat-crease"></div>
          </div>
        </div>
      </div>
    </div>
  </div>
</body></html>"""


def render_duo_outer_html(
    raw_png: str,
    locale: str,
    headline: str,
    sub: str,
    accent: str = YELLOW,
    kicker: str = "RAFT",
    badge: Optional[str] = None,
    highlight: str = DEFAULT_HIGHLIGHT,
    font_dir: Optional[Path] = None,
) -> str:
    w, h = 1398, 2034
    lang = locale_lang_tag(locale)
    cjk = lang != "en"
    accent_hex = resolve_accent_hex(accent)
    glow = resolve_glow_rgba(accent_hex)
    hl_size = 78 if lang == "ja" else (84 if cjk else 86)
    default_badge = {"zh-Hans": "合上 · 外屏", "ja": "閉じた状態 · カバー画面"}.get(lang, "Folded · Outer screen")
    mode_tag = badge or default_badge
    return f"""<!doctype html><html lang="{lang}"><head><meta charset="utf-8"><style>
{_shared_base_css(lang, highlight, font_dir)}
html, body {{ width: {w}px; height: {h}px; overflow: hidden; }}
body {{
  font-family: {font_sans_stack(lang)};
  color: {INK};
  background:
    radial-gradient(ellipse 980px 980px at 52% 72%, {glow} 0%, transparent 66%),
    radial-gradient(rgba(20,17,17,0.10) 2px, transparent 2.6px),
    {CREAM};
  background-size: 100% 100%, 40px 40px, 100% 100%;
  background-position: 0 0, 20px 20px, 0 0;
  display: flex;
  flex-direction: column;
}}
.top-col {{ padding: 84px 86px 0; z-index: 10; }}
.kicker-row {{ display: flex; align-items: center; gap: 14px; margin-bottom: 28px; }}
.kicker {{
  display: inline-block;
  font-family: {font_mono_stack(lang)};
  font-weight: 700;
  font-size: 29px;
  letter-spacing: 1.2px;
  background: {INK};
  color: {CREAM};
  padding: 8px 18px;
  border-radius: 10px;
}}
.mode-chip {{
  display: inline-block;
  font-weight: 600;
  font-size: 24px;
  background: rgba(255,255,255,0.86);
  color: #3f3836;
  border: 2.5px solid rgba(20,17,17,0.20);
  padding: 7px 16px;
  border-radius: 999px;
}}
h1 {{
  font-weight: 700;
  font-size: {hl_size}px;
  line-height: {1.30 if cjk else 1.12};
  letter-spacing: -1.8px;
  min-height: {round(2 * hl_size * 1.30)}px;
  text-wrap: balance;
}}
.sub {{
  margin-top: 24px;
  font-size: 38px;
  line-height: 1.38;
  font-weight: 500;
  color: #3f3836;
  min-height: 106px;
}}
.stage {{
  flex: 1; display: flex; justify-content: center; align-items: flex-start; padding-top: 24px;
}}
.duo-folded {{
  position: relative; display: flex; align-items: stretch; width: 1066px; height: 1507px;
  border-radius: 22px 62px 62px 22px;
  box-shadow: 0 24px 54px rgba(20,17,17,0.22), 0 6px 18px rgba(20,17,17,0.12);
}}
.duo-folded-spine {{
  position: relative; z-index: 4; width: 26px; flex: none; border-radius: 22px 0 0 22px;
  background: linear-gradient(to right, #8c8880 0%, #d7d4cc 28%, #f3f1ec 56%, #b7b3ab 84%, #86827a 100%);
  box-shadow: inset 1px 2px 2px rgba(255,255,255,0.75), inset 0 -2px 3px rgba(0,0,0,0.28), inset -1px 0 0 rgba(20,17,17,0.18);
}}
.duo-folded-body {{
  position: relative; z-index: 5; flex: 1; padding: 11px 11px 11px 3px; border-radius: 0 62px 62px 0;
  background: linear-gradient(150deg, #ece9e2 0%, #a5a199 34%, #f1efe9 66%, #88847c 100%);
  box-shadow: inset -2px 2px 2px rgba(255,255,255,0.72), inset 0 -2px 3px rgba(0,0,0,0.30);
}}
.duo-folded-bezel {{
  position: relative; width: 100%; height: 100%; background: #121214;
  padding: 18px 18px 18px 12px; border-radius: 5px 50px 50px 5px;
}}
.duo-folded-screen {{
  position: relative; width: 100%; height: 100%; overflow: hidden; background: #fff; border-radius: 7px 38px 38px 7px;
}}
.duo-folded-screen img {{ display: block; width: 100%; height: 100%; object-fit: contain; }}
</style></head><body>
  <div class="top-col">
    {_kicker_html(kicker, mode_tag)}
    <h1>{format_copy_markup(headline)}</h1>
    <p class="sub">{format_copy_markup(sub)}</p>
  </div>
  <div class="stage">
    <div class="duo-folded">
      <div class="duo-folded-spine"></div>
      <div class="duo-folded-body">
        <div class="duo-folded-bezel">
          <div class="duo-folded-screen">
            <img src="file://{os.path.abspath(raw_png)}" alt="">
          </div>
        </div>
      </div>
    </div>
  </div>
</body></html>"""


def render_feature_graphic_html(
    raw_png: str,
    locale: str,
    headline: str,
    sub: str,
    accent: str = YELLOW,
    kicker: str = "RAFT",
    highlight: str = DEFAULT_HIGHLIGHT,
    font_dir: Optional[Path] = None,
) -> str:
    """Google Play Feature Graphic (1024x500): brand copy left + angled framed phone right."""
    w, h = 1024, 500
    lang = locale_lang_tag(locale)
    cjk = lang != "en"
    accent_hex = resolve_accent_hex(accent)
    glow = resolve_glow_rgba(accent_hex)
    hl_size = 42 if lang == "ja" else (46 if cjk else 48)
    return f"""<!doctype html><html lang="{lang}"><head><meta charset="utf-8"><style>
{_shared_base_css(lang, highlight, font_dir)}
html, body {{ width: {w}px; height: {h}px; overflow: hidden; }}
body {{
  font-family: {font_sans_stack(lang)};
  color: {INK};
  background:
    radial-gradient(ellipse 560px 420px at 76% 52%, {glow} 0%, transparent 68%),
    radial-gradient(rgba(20,17,17,0.10) 1.5px, transparent 2px),
    {CREAM};
  background-size: 100% 100%, 26px 26px, 100% 100%;
  display: flex;
  flex-direction: row;
  align-items: center;
  padding: 0 56px;
}}
.left {{ width: 520px; flex: none; z-index: 10; }}
.kicker {{
  display: inline-block;
  font-family: {font_mono_stack(lang)};
  font-weight: 700;
  font-size: 18px;
  letter-spacing: 1.2px;
  background: {INK};
  color: {CREAM};
  padding: 6px 14px;
  border-radius: 8px;
  margin-bottom: 18px;
}}
h1 {{
  font-weight: 700;
  font-size: {hl_size}px;
  line-height: {1.26 if cjk else 1.10};
  letter-spacing: -1px;
  text-wrap: balance;
}}
.sub {{
  margin-top: 16px;
  font-size: 21px;
  line-height: 1.4;
  font-weight: 500;
  color: #3f3836;
  max-width: 460px;
}}
.right {{
  flex: 1;
  height: 100%;
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding-top: 34px;
}}
.phone {{
  width: 288px;
  height: 580px;
  padding: 7px;
  border-radius: 38px;
  background: linear-gradient(155deg, #3f4147 0%, #1f2024 45%, #52555d 75%, #1d1e22 100%);
  transform: rotate(-3.5deg);
  box-shadow: 0 22px 46px rgba(20,17,17,0.26), 0 6px 14px rgba(20,17,17,0.12);
}}
.phone-bezel {{
  width: 100%; height: 100%; background: #121214; padding: 8px; border-radius: 32px;
}}
.phone-screen {{
  width: 100%; height: 100%; overflow: hidden; border-radius: 24px; background: #fff;
}}
.phone-screen img {{ display: block; width: 100%; height: 100%; object-fit: cover; object-position: top center; }}
</style></head><body>
  <div class="left">
    <span class="kicker">{html.escape(kicker)}</span>
    <h1>{format_copy_markup(headline)}</h1>
    <p class="sub">{format_copy_markup(sub)}</p>
  </div>
  <div class="right">
    <div class="phone">
      <div class="phone-bezel">
        <div class="phone-screen">
          <img src="file://{os.path.abspath(raw_png)}" alt="">
        </div>
      </div>
    </div>
  </div>
</body></html>"""


def render_preset_html(
    preset: StorePreset,
    raw_png: str,
    locale: str,
    headline: str,
    sub: str,
    accent: str = YELLOW,
    kicker: str = "RAFT",
    badge: Optional[str] = None,
    highlight: str = DEFAULT_HIGHLIGHT,
    image_fit: str = "cover",
    font_dir: Optional[Path] = None,
) -> str:
    if preset.frame_style == "duo_inner":
        return render_duo_inner_html(
            raw_png=raw_png, locale=locale, headline=headline, sub=sub,
            accent=accent, kicker=kicker, badge=badge, highlight=highlight, font_dir=font_dir,
        )
    if preset.frame_style == "duo_outer":
        return render_duo_outer_html(
            raw_png=raw_png, locale=locale, headline=headline, sub=sub,
            accent=accent, kicker=kicker, badge=badge, highlight=highlight, font_dir=font_dir,
        )
    if preset.frame_style == "feature_graphic":
        return render_feature_graphic_html(
            raw_png=raw_png, locale=locale, headline=headline, sub=sub,
            accent=accent, kicker=kicker, highlight=highlight, font_dir=font_dir,
        )
    return render_portrait_device_html(
        preset=preset, raw_png=raw_png, locale=locale, headline=headline, sub=sub,
        accent=accent, kicker=kicker, badge=badge, highlight=highlight, image_fit=image_fit, font_dir=font_dir,
    )


def render_html_to_opaque_rgb_png(
    html_text: str,
    out_png: str,
    width: int,
    height: int,
    chrome_bin: str,
    tmpdir: str,
    bg_hex: str = CREAM,
    virtual_time_budget_ms: int = 3000,
) -> PngInfo:
    os.makedirs(os.path.dirname(os.path.abspath(out_png)), exist_ok=True)
    key = hashlib.sha1(f"{out_png}:{width}x{height}".encode()).hexdigest()[:12]
    page_file = os.path.join(tmpdir, f"{key}.html")
    raw_shot = os.path.join(tmpdir, f"{key}.raw.png")
    with open(page_file, "w", encoding="utf-8") as f:
        f.write(html_text)
    subprocess.run(
        [
            chrome_bin,
            "--headless=new",
            "--no-sandbox",
            "--disable-gpu",
            "--hide-scrollbars",
            "--allow-file-access-from-files",
            "--force-device-scale-factor=1",
            "--default-background-color=FFFFFFFF",
            f"--screenshot={raw_shot}",
            f"--window-size={width},{height}",
            f"--virtual-time-budget={virtual_time_budget_ms}",
            f"file://{os.path.abspath(page_file)}",
        ],
        check=True,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        timeout=120,
    )
    info = flatten_to_opaque_rgb_png(raw_shot, out_png, bg_hex=bg_hex)
    if (info.width, info.height) != (width, height):
        raise RuntimeError(f"{out_png}: Chromium produced {info.width}x{info.height}, expected {width}x{height}")
    if not info.is_opaque_rgb:
        raise RuntimeError(f"{out_png}: expected opaque 8-bit RGB PNG, got {info.color_mode} ({info.bit_depth}-bit)")
    if os.path.exists(raw_shot):
        os.remove(raw_shot)
    return info


@dataclass(frozen=True)
class ValidationIssue:
    path: str
    code: str
    message: str


def validate_png_against_preset(path: str, preset: StorePreset) -> Tuple[Optional[PngInfo], List[ValidationIssue]]:
    issues: List[ValidationIssue] = []
    try:
        info = inspect_png(path)
    except Exception as exc:
        return None, [ValidationIssue(path=path, code="invalid_png", message=str(exc))]

    if preset.require_no_alpha and not info.is_opaque_rgb:
        issues.append(
            ValidationIssue(
                path=path,
                code="alpha_or_color_mode",
                message=f"Expected opaque 8-bit RGB PNG (no alpha), got {info.color_mode} ({info.bit_depth}-bit)",
            )
        )
    if info.file_size > preset.max_bytes:
        issues.append(
            ValidationIssue(
                path=path,
                code="file_too_large",
                message=f"File size {info.file_size} exceeds limit {preset.max_bytes} bytes",
            )
        )
    if preset.store == "app_store" or preset.id == "play-feature-graphic":
        if (info.width, info.height) not in preset.effective_allowed_sizes:
            allowed_str = ", ".join(f"{w}x{h}" for w, h in preset.effective_allowed_sizes)
            issues.append(
                ValidationIssue(
                    path=path,
                    code="invalid_dimensions",
                    message=f"Dimensions {info.width}x{info.height} not in allowed set ({allowed_str})",
                )
            )
    else:
        min_s, max_s = min(info.width, info.height), max(info.width, info.height)
        if preset.play_min_side and min_s < preset.play_min_side:
            issues.append(
                ValidationIssue(
                    path=path,
                    code="too_small",
                    message=f"Shortest side {min_s}px < Play minimum {preset.play_min_side}px",
                )
            )
        if preset.play_max_side and max_s > preset.play_max_side:
            issues.append(
                ValidationIssue(
                    path=path,
                    code="too_large",
                    message=f"Longest side {max_s}px > Play maximum {preset.play_max_side}px",
                )
            )
        if max_s > min_s * 2:
            issues.append(
                ValidationIssue(
                    path=path,
                    code="aspect_ratio",
                    message=f"Aspect ratio {max_s / min_s:.2f}:1 exceeds Google Play 2:1 maximum",
                )
            )
    return info, issues


def validate_directory(
    root_dir: str,
    preset: StorePreset,
) -> Dict[str, Any]:
    """Validate all PNG files directly under `root_dir` (or grouped by locale subdirectories)."""
    root = Path(root_dir)
    if not root.is_dir():
        raise FileNotFoundError(f"Directory not found: {root_dir}")

    direct_pngs = sorted(p for p in root.iterdir() if p.is_file() and p.suffix.lower() == ".png")
    groups: Dict[str, List[Path]] = {}
    if direct_pngs:
        groups["."] = direct_pngs
    else:
        for child in sorted(root.iterdir()):
            if child.is_dir():
                pngs = sorted(p for p in child.rglob("*.png") if p.is_file())
                if pngs:
                    groups[child.name] = pngs

    all_issues: List[Dict[str, str]] = []
    files_report: List[Dict[str, Any]] = []
    for group_name, png_paths in groups.items():
        if len(png_paths) > preset.max_shots:
            all_issues.append(
                {
                    "path": str(root / group_name),
                    "code": "too_many_shots",
                    "message": f"{group_name}: {len(png_paths)} screenshots exceeds {preset.label} limit ({preset.max_shots})",
                }
            )
        for p in png_paths:
            info, issues = validate_png_against_preset(str(p), preset)
            for issue in issues:
                all_issues.append({"path": issue.path, "code": issue.code, "message": issue.message})
            files_report.append(
                {
                    "path": os.path.relpath(str(p), root_dir),
                    "group": group_name,
                    "width": info.width if info else None,
                    "height": info.height if info else None,
                    "color_mode": info.color_mode if info else None,
                    "opaque_rgb": info.is_opaque_rgb if info else False,
                    "bytes": info.file_size if info else None,
                    "sha256": info.sha256 if info else None,
                    "ok": len(issues) == 0,
                }
            )

    return {
        "preset": preset.id,
        "store": preset.store,
        "display_type": preset.display_type,
        "checked_files": len(files_report),
        "ok": len(all_issues) == 0 and len(files_report) > 0,
        "issues": all_issues,
        "files": files_report,
    }


def _resolve_raw_image(raw_dir: Path, target_id: str, locale: str, scene_key: str) -> Optional[Path]:
    """Search flexible raw-input directory layouts:
    1. `<raw_dir>/<target_id>/<locale>/<scene_key>.png`
    2. `<raw_dir>/<target_id>/<lang>/<scene_key>.png`
    3. `<raw_dir>/<locale>/<scene_key>.png`
    4. `<raw_dir>/<lang>/<scene_key>.png`
    5. `<raw_dir>/<scene_key>.png`
    """
    lang = locale_lang_tag(locale)
    candidates = [
        raw_dir / target_id / locale / f"{scene_key}.png",
        raw_dir / target_id / lang / f"{scene_key}.png",
        raw_dir / locale / f"{scene_key}.png",
        raw_dir / lang / f"{scene_key}.png",
        raw_dir / f"{scene_key}.png",
    ]
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def render_from_config(
    config: Dict[str, Any],
    raw_dir: str,
    out_dir: str,
    target_filter: Optional[Sequence[str]] = None,
    locale_filter: Optional[Sequence[str]] = None,
    scene_filter: Optional[Sequence[str]] = None,
    chrome_bin: Optional[str] = None,
    workers: int = 4,
    font_dir: Optional[Path] = None,
) -> Dict[str, Any]:
    chrome = discover_chrome_binary(chrome_bin)
    raw_root = Path(raw_dir)
    out_root = Path(out_dir)
    out_root.mkdir(parents=True, exist_ok=True)

    brand = config.get("brand", {})
    kicker = brand.get("kicker", "RAFT")
    highlight = brand.get("highlight", DEFAULT_HIGHLIGHT)
    image_fit = brand.get("imageFit", "cover")

    locales: List[str] = list(locale_filter) if locale_filter else list(config.get("locales", ["en-US"]))
    targets: List[str] = list(target_filter) if target_filter else list(config.get("targets", ["ios-iphone-69"]))
    scenes: List[Dict[str, Any]] = list(config.get("scenes", []))
    scene_allow = set(scene_filter) if scene_filter else None

    tmpdir = tempfile.mkdtemp(prefix="raft-store-shots-")
    jobs: List[Tuple[str, str, int, int, str, str, str, str, str]] = []
    skipped: List[Dict[str, str]] = []

    try:
        for target_id in targets:
            preset = get_preset(target_id)
            for locale in locales:
                norm_locale = DEFAULT_LOCALE_DIR_MAP.get(locale, locale)
                lang = locale_lang_tag(locale)
                if preset.frame_style == "feature_graphic":
                    fg_cfg = config.get("featureGraphic")
                    if not fg_cfg:
                        skipped.append({"target": target_id, "locale": norm_locale, "scene": "feature-graphic", "reason": "no_featureGraphic_config"})
                        continue
                    scene_key = fg_cfg.get("rawScene", scenes[0]["key"] if scenes else "01-chat")
                    raw_path = _resolve_raw_image(raw_root, target_id, locale, scene_key)
                    if raw_path is None:
                        skipped.append({"target": target_id, "locale": norm_locale, "scene": scene_key, "reason": "missing_raw"})
                        continue
                    copy_block = fg_cfg.get("copy", {}).get(locale) or fg_cfg.get("copy", {}).get(lang) or {}
                    html_doc = render_preset_html(
                        preset=preset,
                        raw_png=str(raw_path),
                        locale=norm_locale,
                        headline=copy_block.get("headline", "Team chat with [AI agents]"),
                        sub=copy_block.get("sub", "Humans and AI teammates, in one place"),
                        accent=fg_cfg.get("accent", YELLOW),
                        kicker=kicker,
                        highlight=highlight,
                        font_dir=font_dir,
                    )
                    out_png = str(out_root / target_id / norm_locale / "feature-graphic.png")
                    jobs.append((html_doc, out_png, preset.width, preset.height, target_id, norm_locale, "feature-graphic", preset.store, preset.display_type))
                    continue

                shot_index = 0
                for scene in scenes:
                    scene_key = scene["key"]
                    if scene_allow and scene_key not in scene_allow:
                        continue
                    raw_path = _resolve_raw_image(raw_root, target_id, locale, scene_key)
                    if raw_path is None:
                        skipped.append({"target": target_id, "locale": norm_locale, "scene": scene_key, "reason": "missing_raw"})
                        continue
                    shot_index += 1
                    copy_map = scene.get("copy", {})
                    copy_block = copy_map.get(locale) or copy_map.get(lang) or {}
                    overrides = scene.get("lineBreakOverrides", {})
                    headline = overrides.get(f"{target_id}:{locale}") or overrides.get(f"{target_id}:{lang}") or copy_block.get("headline", scene_key)
                    sub = copy_block.get("sub", "")
                    badge = copy_block.get("badge")
                    html_doc = render_preset_html(
                        preset=preset,
                        raw_png=str(raw_path),
                        locale=norm_locale,
                        headline=headline,
                        sub=sub,
                        accent=scene.get("accent", YELLOW),
                        kicker=kicker,
                        badge=badge,
                        highlight=highlight,
                        image_fit=scene.get("imageFit", image_fit),
                        font_dir=font_dir,
                    )
                    out_png = str(out_root / target_id / norm_locale / f"{shot_index:02d}-{scene_key}.png")
                    jobs.append((html_doc, out_png, preset.width, preset.height, target_id, norm_locale, scene_key, preset.store, preset.display_type))

        rendered: List[Dict[str, Any]] = []
        with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, workers)) as pool:
            future_map = {
                pool.submit(
                    render_html_to_opaque_rgb_png,
                    html_doc,
                    out_png,
                    w,
                    h,
                    chrome,
                    tmpdir,
                ): (out_png, target_id, norm_locale, scene_key, store, display_type)
                for (html_doc, out_png, w, h, target_id, norm_locale, scene_key, store, display_type) in jobs
            }
            for fut in concurrent.futures.as_completed(future_map):
                out_png, target_id, norm_locale, scene_key, store, display_type = future_map[fut]
                info = fut.result()
                rendered.append(
                    {
                        "target": target_id,
                        "store": store,
                        "display_type": display_type,
                        "locale": norm_locale,
                        "scene": scene_key,
                        "path": os.path.relpath(out_png, out_dir),
                        "width": info.width,
                        "height": info.height,
                        "color_mode": info.color_mode,
                        "opaque_rgb": info.is_opaque_rgb,
                        "bytes": info.file_size,
                        "sha256": info.sha256,
                    }
                )
        rendered.sort(key=lambda r: (r["target"], r["locale"], r["path"]))
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)

    manifest = {
        "schema": "raft.store-screenshots.v1",
        "title": config.get("title", "Raft Store Screenshots"),
        "rendered_count": len(rendered),
        "skipped_count": len(skipped),
        "rendered": rendered,
        "skipped": skipped,
    }
    manifest_path = out_root / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return manifest


def generate_preview_html(out_dir: str, title: str = "Raft Store Screenshots Review") -> Path:
    """Build a self-contained Raft Artifact review HTML (`index.html`) inside `out_dir`."""
    out_root = Path(out_dir)
    manifest_path = out_root / "manifest.json"
    entries: List[Dict[str, Any]] = []
    if manifest_path.is_file():
        data = json.loads(manifest_path.read_text(encoding="utf-8"))
        entries = data.get("rendered", [])
        title = data.get("title", title)
    else:
        for p in sorted(out_root.rglob("*.png")):
            rel = os.path.relpath(str(p), out_dir)
            parts = Path(rel).parts
            target = parts[0] if len(parts) >= 3 else "screenshots"
            locale = parts[1] if len(parts) >= 3 else "default"
            info = inspect_png(str(p))
            entries.append(
                {
                    "target": target,
                    "locale": locale,
                    "scene": p.stem,
                    "path": rel,
                    "width": info.width,
                    "height": info.height,
                    "color_mode": info.color_mode,
                    "opaque_rgb": info.is_opaque_rgb,
                    "bytes": info.file_size,
                }
            )

    locales = sorted({e["locale"] for e in entries})
    targets = sorted({e["target"] for e in entries})
    entries_json = json.dumps(entries, ensure_ascii=False)
    locales_json = json.dumps(locales, ensure_ascii=False)
    targets_json = json.dumps(targets, ensure_ascii=False)

    doc = f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{html.escape(title)}</title>
<style>
  :root {{ --bg:#FFFAEF; --ink:#141111; --muted:#5c5350; --card:#ffffff; --border:rgba(20,17,17,.14); --accent:#FFD441; }}
  * {{ box-sizing:border-box; }}
  body {{ margin:0; font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif; background:var(--bg); color:var(--ink); }}
  header {{ position:sticky; top:0; z-index:20; background:rgba(255,250,239,.94); backdrop-filter:blur(8px);
            border-bottom:1px solid var(--border); padding:14px 20px; display:flex; flex-wrap:wrap; gap:12px; align-items:center; justify-content:space-between; }}
  h1 {{ margin:0; font-size:18px; letter-spacing:-.2px; }}
  .controls {{ display:flex; flex-wrap:wrap; gap:8px; align-items:center; }}
  .tab {{ border:1px solid var(--border); background:#fff; color:var(--ink); border-radius:999px; padding:6px 12px; font-size:13px; cursor:pointer; font-weight:600; }}
  .tab.active {{ background:var(--ink); color:var(--bg); border-color:var(--ink); }}
  main {{ padding:20px; max-width:1440px; margin:0 auto; }}
  section {{ margin-bottom:28px; }}
  section h2 {{ font-size:15px; margin:0 0 12px; display:flex; align-items:center; gap:8px; }}
  .grid {{ display:grid; grid-template-columns:repeat(auto-fill,minmax(240px,1fr)); gap:14px; }}
  .grid.wide {{ grid-template-columns:repeat(auto-fill,minmax(360px,1fr)); }}
  .card {{ background:var(--card); border:1px solid var(--border); border-radius:12px; overflow:hidden; display:flex; flex-direction:column; cursor:pointer; }}
  .card img {{ width:100%; height:auto; display:block; background:#f2ede2; }}
  .meta {{ padding:10px 12px; font-size:12px; color:var(--muted); display:flex; flex-direction:column; gap:4px; }}
  .meta strong {{ color:var(--ink); font-size:13px; }}
  .pill {{ display:inline-block; padding:2px 7px; border-radius:999px; font-size:11px; font-weight:600; background:#eef7e6; color:#225c1e; }}
  .pill.warn {{ background:#fdecec; color:#9c2222; }}
  .lightbox {{ position:fixed; inset:0; background:rgba(20,17,17,.86); display:none; align-items:center; justify-content:center; padding:24px; z-index:100; }}
  .lightbox.open {{ display:flex; }}
  .lightbox img {{ max-width:95vw; max-height:92vh; border-radius:8px; box-shadow:0 16px 48px rgba(0,0,0,.5); }}
</style>
</head>
<body>
<header>
  <h1>{html.escape(title)}</h1>
  <div class="controls" id="localeTabs"></div>
  <div class="controls" id="targetTabs"></div>
</header>
<main id="content"></main>
<div class="lightbox" id="lightbox" onclick="this.classList.remove('open')"><img id="lightboxImg" src="" alt=""></div>
<script>
const ENTRIES = {entries_json};
const LOCALES = {locales_json};
const TARGETS = {targets_json};
let activeLocale = "all";
let activeTarget = "all";

function makeTabs(el, items, current, onSelect, allLabel) {{
  el.innerHTML = "";
  const allBtn = document.createElement("button");
  allBtn.className = "tab" + (current === "all" ? " active" : "");
  allBtn.textContent = allLabel;
  allBtn.onclick = () => {{ onSelect("all"); render(); }};
  el.appendChild(allBtn);
  items.forEach(item => {{
    const btn = document.createElement("button");
    btn.className = "tab" + (current === item ? " active" : "");
    btn.textContent = item;
    btn.onclick = () => {{ onSelect(item); render(); }};
    el.appendChild(btn);
  }});
}}

function render() {{
  makeTabs(document.getElementById("localeTabs"), LOCALES, activeLocale, v => activeLocale = v, "All locales");
  makeTabs(document.getElementById("targetTabs"), TARGETS, activeTarget, v => activeTarget = v, "All targets");
  const filtered = ENTRIES.filter(e =>
    (activeLocale === "all" || e.locale === activeLocale) &&
    (activeTarget === "all" || e.target === activeTarget)
  );
  const byGroup = new Map();
  filtered.forEach(e => {{
    const key = e.target + " · " + e.locale;
    if (!byGroup.has(key)) byGroup.set(key, []);
    byGroup.get(key).push(e);
  }});
  const root = document.getElementById("content");
  root.innerHTML = "";
  for (const [key, items] of byGroup.entries()) {{
    const sec = document.createElement("section");
    const h2 = document.createElement("h2");
    h2.textContent = key + " (" + items.length + ")";
    sec.appendChild(h2);
    const grid = document.createElement("div");
    const isWide = items.some(i => i.width > i.height);
    grid.className = "grid" + (isWide ? " wide" : "");
    items.forEach(i => {{
      const card = document.createElement("div");
      card.className = "card";
      card.onclick = () => {{
        document.getElementById("lightboxImg").src = i.path;
        document.getElementById("lightbox").classList.add("open");
      }};
      const img = document.createElement("img");
      img.src = i.path;
      img.loading = "lazy";
      const meta = document.createElement("div");
      meta.className = "meta";
      const titleEl = document.createElement("strong");
      titleEl.textContent = i.scene;
      const detailsEl = document.createElement("div");
      const kb = Math.round((i.bytes || 0) / 1024);
      detailsEl.appendChild(document.createTextNode(i.width + "×" + i.height + " · " + kb + " KB · "));
      const pill = document.createElement("span");
      pill.className = i.opaque_rgb ? "pill" : "pill warn";
      pill.textContent = i.opaque_rgb ? "RGB OK" : (i.color_mode || "CHECK");
      detailsEl.appendChild(pill);
      meta.appendChild(titleEl);
      meta.appendChild(detailsEl);
      card.appendChild(img);
      card.appendChild(meta);
      grid.appendChild(card);
    }});
    sec.appendChild(grid);
    root.appendChild(sec);
  }}
}}
render();
</script>
</body>
</html>
"""
    preview_path = out_root / "index.html"
    preview_path.write_text(doc, encoding="utf-8")
    return preview_path


def package_store_zips(out_dir: str, zip_dir: Optional[str] = None) -> Dict[str, str]:
    """Package rendered screenshots into store-structured upload ZIPs (ASC + Google Play)."""
    out_root = Path(out_dir)
    dest_root = Path(zip_dir) if zip_dir else out_root / "packages"
    dest_root.mkdir(parents=True, exist_ok=True)
    manifest_path = out_root / "manifest.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(f"manifest.json not found in {out_dir}; run render first.")
    data = json.loads(manifest_path.read_text(encoding="utf-8"))
    rendered = data.get("rendered", [])

    asc_items = [r for r in rendered if r.get("store") == "app_store"]
    play_items = [r for r in rendered if r.get("store") == "google_play"]
    created: Dict[str, str] = {}

    if asc_items:
        asc_zip = dest_root / "app-store-upload.zip"
        targets_per_bucket: Dict[Tuple[str, str], set] = {}
        for item in asc_items:
            key = (item["locale"], item["display_type"])
            targets_per_bucket.setdefault(key, set()).add(item["target"])
        with zipfile.ZipFile(asc_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in asc_items:
                src = out_root / item["path"]
                bucket_key = (item["locale"], item["display_type"])
                filename = Path(item["path"]).name
                if len(targets_per_bucket[bucket_key]) > 1:
                    filename = f"{item['target']}-{filename}"
                arcname = f"{item['locale']}/{item['display_type']}/{filename}"
                zf.write(src, arcname=arcname)
            zf.write(manifest_path, arcname="manifest.json")
        created["app_store"] = str(asc_zip)

    if play_items:
        play_zip = dest_root / "google-play-upload.zip"
        with zipfile.ZipFile(play_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
            for item in play_items:
                src = out_root / item["path"]
                arcname = f"{item['locale']}/images/{item['display_type']}/{Path(item['path']).name}"
                zf.write(src, arcname=arcname)
            zf.write(manifest_path, arcname="manifest.json")
        created["google_play"] = str(play_zip)

    return created
