#!/usr/bin/env python3
"""Unit and end-to-end tests for tools/store-screenshots."""
from __future__ import annotations

import json
import os
import struct
import sys
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path

_SCRIPT_DIR = Path(__file__).resolve().parent
if str(_SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(_SCRIPT_DIR))

import cli
from png_utils import (
    _png_chunk,
    _pure_python_flatten_rgba_png,
    find_ffmpeg,
    flatten_to_opaque_rgb_png,
    inspect_png,
    resize_image_to_rgb_png,
    write_solid_rgb_png,
)
from presets import PRESETS, get_preset
from renderer import (
    discover_chrome_binary,
    format_copy_markup,
    render_preset_html,
    validate_directory,
    validate_png_against_preset,
)


def _write_rgba_png(path: Path, width: int, height: int, rgba: tuple[int, int, int, int]) -> None:
    sig = b"\x89PNG\r\n\x1a\n"
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    row = b"\x00" + bytes(rgba) * width
    idat = zlib.compress(row * height, level=6)
    path.write_bytes(sig + _png_chunk(b"IHDR", ihdr) + _png_chunk(b"IDAT", idat) + _png_chunk(b"IEND", b""))


class PngUtilsTests(unittest.TestCase):
    def test_write_and_inspect_solid_rgb_png(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "solid.png"
            write_solid_rgb_png(str(p), 32, 16, "#FFFAEF")
            info = inspect_png(str(p))
            self.assertEqual((info.width, info.height), (32, 16))
            self.assertEqual(info.color_type, 2)
            self.assertEqual(info.bit_depth, 8)
            self.assertFalse(info.has_alpha)
            self.assertTrue(info.is_opaque_rgb)

    def test_pure_python_flatten_rgba_to_opaque_rgb(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "alpha.png"
            dst = Path(tmp) / "opaque.png"
            # Semi-transparent red over pure white -> should flatten cleanly to RGB (color_type=2).
            _write_rgba_png(src, 8, 6, (255, 0, 0, 128))
            src_info = inspect_png(str(src))
            self.assertTrue(src_info.has_alpha)
            self.assertFalse(src_info.is_opaque_rgb)

            _pure_python_flatten_rgba_png(str(src), str(dst), bg_hex="#FFFFFF")
            dst_info = inspect_png(str(dst))
            self.assertEqual((dst_info.width, dst_info.height), (8, 6))
            self.assertEqual(dst_info.color_type, 2)
            self.assertTrue(dst_info.is_opaque_rgb)

            # Also verify public flatten_to_opaque_rgb_png & CLI flatten/resize commands.
            dst2 = Path(tmp) / "opaque-cli.png"
            self.assertEqual(cli.main(["flatten", "--input", str(src), "--output", str(dst2)]), 0)
            self.assertTrue(inspect_png(str(dst2)).is_opaque_rgb)

    @unittest.skipUnless(find_ffmpeg() is not None, "ffmpeg not installed")
    def test_resize_contain_cover_stretch_outputs_opaque_rgb(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            src = Path(tmp) / "src.png"
            _write_rgba_png(src, 200, 100, (40, 204, 243, 200))
            for mode in ("contain", "cover", "stretch"):
                out = Path(tmp) / f"out-{mode}.png"
                info = resize_image_to_rgb_png(str(src), str(out), 120, 160, fit=mode, bg_hex="#FFFAEF")
                self.assertEqual((info.width, info.height), (120, 160))
                self.assertTrue(info.is_opaque_rgb)


class ValidationAndMarkupTests(unittest.TestCase):
    def test_format_copy_markup_highlights_phrases_and_escapes(self) -> None:
        out = format_copy_markup("Team <chat> with|[AI agents]‖now")
        self.assertIn("&lt;chat&gt;", out)
        self.assertIn('<span class="m">AI agents</span>', out)
        self.assertIn("<wbr>", out)
        self.assertIn("<br>", out)

    def test_render_preset_html_supports_all_presets(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            raw = Path(tmp) / "raw.png"
            write_solid_rgb_png(str(raw), 100, 200, "#FFD441")
            for preset in PRESETS.values():
                doc = render_preset_html(
                    preset=preset,
                    raw_png=str(raw),
                    locale="en-US",
                    headline="Team chat with [AI agents]",
                    sub="Humans and AI teammates, in one place",
                    accent="yellow",
                )
                self.assertIn("<!doctype html>", doc)
                self.assertIn(f"width: {preset.width}px", doc)
                self.assertIn(f"height: {preset.height}px", doc)

    def test_validate_rejects_alpha_wrong_size_and_excess_shots(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            iphone = get_preset("ios-iphone-69")

            # Valid opaque RGB exact size passes.
            ok_png = tmp_path / "ok.png"
            write_solid_rgb_png(str(ok_png), 1320, 2868)
            _, issues = validate_png_against_preset(str(ok_png), iphone)
            self.assertEqual(issues, [])

            # RGBA fails alpha check.
            rgba_png = tmp_path / "rgba.png"
            _write_rgba_png(rgba_png, 1320, 2868, (255, 250, 239, 255))
            _, issues = validate_png_against_preset(str(rgba_png), iphone)
            self.assertIn("alpha_or_color_mode", [i.code for i in issues])

            # Wrong dimensions fail.
            bad_dim = tmp_path / "bad-dim.png"
            write_solid_rgb_png(str(bad_dim), 1000, 2000)
            _, issues = validate_png_against_preset(str(bad_dim), iphone)
            self.assertIn("invalid_dimensions", [i.code for i in issues])

            # Play aspect ratio > 2:1 fails.
            play = get_preset("android-phone")
            skinny = tmp_path / "skinny.png"
            write_solid_rgb_png(str(skinny), 400, 1200)
            _, issues = validate_png_against_preset(str(skinny), play)
            self.assertIn("aspect_ratio", [i.code for i in issues])

            # > max_shots fails directory check (Feature Graphic cap = 1).
            fg = get_preset("play-feature-graphic")
            fg_dir = tmp_path / "fg"
            fg_dir.mkdir()
            write_solid_rgb_png(str(fg_dir / "01.png"), 1024, 500)
            write_solid_rgb_png(str(fg_dir / "02.png"), 1024, 500)
            report = validate_directory(str(fg_dir), fg)
            self.assertFalse(report["ok"])
            self.assertIn("too_many_shots", [i["code"] for i in report["issues"]])


class EndToEndCliTests(unittest.TestCase):
    def test_presets_cli_json(self) -> None:
        from io import StringIO
        from contextlib import redirect_stdout

        buf = StringIO()
        with redirect_stdout(buf):
            rc = cli.main(["presets", "--json"])
        self.assertEqual(rc, 0)
        rows = json.loads(buf.getvalue())
        ids = {r["id"] for r in rows}
        self.assertEqual(ids, set(PRESETS.keys()))

    def test_render_frame_validate_preview_package_with_chromium(self) -> None:
        try:
            discover_chrome_binary()
        except FileNotFoundError:
            self.skipTest("Headless Chromium not available on this host")

        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            raw_dir = tmp_path / "raw"
            out_dir = tmp_path / "out"
            raw_dir.mkdir()

            # Synthetic raw screen capture for scene 01-chat.
            write_solid_rgb_png(str(raw_dir / "01-chat.png"), 600, 1200, "#28CCF3")

            config_path = _SCRIPT_DIR / "config.raft.example.json"
            rc = cli.main(
                [
                    "render",
                    "--config",
                    str(config_path),
                    "--raw-dir",
                    str(raw_dir),
                    "--out-dir",
                    str(out_dir),
                    "--targets",
                    "ios-iphone-69,ios-duo-inner,ios-duo-outer,android-phone,play-feature-graphic",
                    "--locales",
                    "en-US",
                    "--scenes",
                    "01-chat",
                    "--workers",
                    "4",
                    "--preview",
                    "--zip",
                    "--json",
                ]
            )
            self.assertEqual(rc, 0)

            manifest = json.loads((out_dir / "manifest.json").read_text(encoding="utf-8"))
            self.assertEqual(manifest["rendered_count"], 5)
            for item in manifest["rendered"]:
                preset = get_preset(item["target"])
                self.assertEqual((item["width"], item["height"]), (preset.width, preset.height))
                self.assertTrue(item["opaque_rgb"])

            # Preview HTML exists and references rendered outputs.
            index_html = (out_dir / "index.html").read_text(encoding="utf-8")
            self.assertIn("01-chat", index_html)
            self.assertIn("feature-graphic", index_html)

            # Upload ZIPs contain store-structured paths and disambiguated Duo inner/outer names.
            asc_zip = out_dir / "packages" / "app-store-upload.zip"
            play_zip = out_dir / "packages" / "google-play-upload.zip"
            self.assertTrue(asc_zip.is_file())
            self.assertTrue(play_zip.is_file())

            with zipfile.ZipFile(asc_zip) as zf:
                names = set(zf.namelist())
                self.assertIn("manifest.json", names)
                self.assertIn("en-US/APP_IPHONE_67/01-01-chat.png", names)
                self.assertIn("en-US/APP_IPHONE_DUO/ios-duo-inner-01-01-chat.png", names)
                self.assertIn("en-US/APP_IPHONE_DUO/ios-duo-outer-01-01-chat.png", names)

            with zipfile.ZipFile(play_zip) as zf:
                names = set(zf.namelist())
                self.assertIn("manifest.json", names)
                self.assertIn("en-US/images/phoneScreenshots/01-01-chat.png", names)
                self.assertIn("en-US/images/featureGraphic/feature-graphic.png", names)

            # Auto-discovery validate on output root passes.
            self.assertEqual(cli.main(["validate", str(out_dir)]), 0)

            # Single-shot frame command passes.
            single_out = tmp_path / "single-fg.png"
            rc_frame = cli.main(
                [
                    "frame",
                    "--preset",
                    "play-feature-graphic",
                    "--input",
                    str(raw_dir / "01-chat.png"),
                    "--output",
                    str(single_out),
                    "--headline",
                    "Team chat with [AI agents]",
                    "--sub",
                    "Humans and AI teammates, in one place",
                ]
            )
            self.assertEqual(rc_frame, 0)
            info = inspect_png(str(single_out))
            self.assertEqual((info.width, info.height), (1024, 500))
            self.assertTrue(info.is_opaque_rgb)

            # Resize derivative (iPhone 6.9" -> iPhone 6.5") via CLI + validate passes.
            if find_ffmpeg() is not None:
                resized_dir = tmp_path / "ios-iphone-65"
                rc_resize = cli.main(
                    [
                        "resize",
                        "--preset",
                        "ios-iphone-65",
                        "--input",
                        str(out_dir / "ios-iphone-69" / "en-US"),
                        "--output",
                        str(resized_dir),
                        "--fit",
                        "contain",
                    ]
                )
                self.assertEqual(rc_resize, 0)
                self.assertEqual(cli.main(["validate", str(resized_dir), "--preset", "ios-iphone-65"]), 0)


if __name__ == "__main__":
    unittest.main()
