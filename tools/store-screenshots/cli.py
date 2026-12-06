#!/usr/bin/env python3
"""Standardized CLI for Raft App Store & Google Play store screenshot framing, resizing, validation & packaging."""
from __future__ import annotations

import argparse
import json
import os
import sys
import tempfile
from pathlib import Path
from typing import List, Optional

_SCRIPT_DIR = Path(__file__).resolve().parent
if str(_SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(_SCRIPT_DIR))

from png_utils import flatten_to_opaque_rgb_png, inspect_png, resize_image_to_rgb_png
from presets import PRESETS, get_preset
from renderer import (
    CREAM,
    DEFAULT_HIGHLIGHT,
    YELLOW,
    discover_chrome_binary,
    generate_preview_html,
    package_store_zips,
    render_from_config,
    render_html_to_opaque_rgb_png,
    render_preset_html,
    validate_directory,
    validate_png_against_preset,
)


def _split_csv(value: Optional[str]) -> Optional[List[str]]:
    if not value:
        return None
    items = [item.strip() for item in value.split(",") if item.strip()]
    return items or None


def cmd_presets(args: argparse.Namespace) -> int:
    rows = []
    for preset in PRESETS.values():
        rows.append(
            {
                "id": preset.id,
                "store": preset.store,
                "display_type": preset.display_type,
                "label": preset.label,
                "width": preset.width,
                "height": preset.height,
                "frame_style": preset.frame_style,
                "max_shots": preset.max_shots,
                "max_bytes": preset.max_bytes,
                "allowed_sizes": [f"{w}x{h}" for w, h in preset.effective_allowed_sizes],
            }
        )
    if args.json:
        print(json.dumps(rows, indent=2, ensure_ascii=False))
        return 0

    header = f"{'PRESET':<22} {'STORE':<12} {'SIZE':<11} {'DISPLAY TYPE':<23} {'MAX':>3}  LABEL"
    print(header)
    print("-" * len(header))
    for r in rows:
        size = f"{r['width']}x{r['height']}"
        print(f"{r['id']:<22} {r['store']:<12} {size:<11} {r['display_type']:<23} {r['max_shots']:>3}  {r['label']}")
    return 0


def cmd_render(args: argparse.Namespace) -> int:
    config_path = Path(args.config)
    if not config_path.is_file():
        print(f"Error: config file not found: {config_path}", file=sys.stderr)
        return 2
    config = json.loads(config_path.read_text(encoding="utf-8"))
    font_dir = Path(args.font_dir) if args.font_dir else None

    manifest = render_from_config(
        config=config,
        raw_dir=args.raw_dir,
        out_dir=args.out_dir,
        target_filter=_split_csv(args.targets),
        locale_filter=_split_csv(args.locales),
        scene_filter=_split_csv(args.scenes),
        chrome_bin=args.chrome,
        workers=args.workers,
        font_dir=font_dir,
    )

    preview_path = None
    if args.preview:
        preview_path = str(generate_preview_html(args.out_dir, title=config.get("title", "Raft Store Screenshots Review")))

    zips = {}
    if args.zip:
        zips = package_store_zips(args.out_dir, zip_dir=args.zip_dir)

    validation_failures = []
    if args.validate:
        out_root = Path(args.out_dir)
        for item in manifest["rendered"]:
            preset = get_preset(item["target"])
            _, issues = validate_png_against_preset(str(out_root / item["path"]), preset)
            for issue in issues:
                validation_failures.append({"path": issue.path, "code": issue.code, "message": issue.message})

    summary = {
        "rendered_count": manifest["rendered_count"],
        "skipped_count": manifest["skipped_count"],
        "manifest": str(Path(args.out_dir) / "manifest.json"),
        "preview": preview_path,
        "zips": zips,
        "validation_failures": validation_failures,
    }
    if args.json:
        print(json.dumps(summary, indent=2, ensure_ascii=False))
    else:
        print(f"Rendered {manifest['rendered_count']} screenshot(s) into {args.out_dir} (skipped {manifest['skipped_count']}).")
        if preview_path:
            print(f"Preview gallery: {preview_path}")
        for store, zpath in zips.items():
            print(f"Upload package ({store}): {zpath}")
        if validation_failures:
            print(f"Validation FAILED with {len(validation_failures)} issue(s):", file=sys.stderr)
            for issue in validation_failures:
                print(f"  - [{issue['code']}] {issue['path']}: {issue['message']}", file=sys.stderr)

    if validation_failures:
        return 1
    if manifest["rendered_count"] == 0 and not args.allow_empty:
        print("Error: 0 screenshots rendered. Check --raw-dir paths and --targets/--locales filters.", file=sys.stderr)
        return 1
    return 0


def cmd_frame(args: argparse.Namespace) -> int:
    preset = get_preset(args.preset)
    chrome = discover_chrome_binary(args.chrome)
    font_dir = Path(args.font_dir) if args.font_dir else None
    html_doc = render_preset_html(
        preset=preset,
        raw_png=args.input,
        locale=args.locale,
        headline=args.headline,
        sub=args.sub,
        accent=args.accent,
        kicker=args.kicker,
        badge=args.badge,
        highlight=args.highlight,
        image_fit=args.image_fit,
        font_dir=font_dir,
    )
    tmpdir = tempfile.mkdtemp(prefix="raft-store-frame-")
    try:
        info = render_html_to_opaque_rgb_png(
            html_text=html_doc,
            out_png=args.output,
            width=preset.width,
            height=preset.height,
            chrome_bin=chrome,
            tmpdir=tmpdir,
            bg_hex=args.bg,
        )
    finally:
        import shutil

        shutil.rmtree(tmpdir, ignore_errors=True)

    _, issues = validate_png_against_preset(args.output, preset)
    result = {
        "preset": preset.id,
        "output": args.output,
        "width": info.width,
        "height": info.height,
        "color_mode": info.color_mode,
        "opaque_rgb": info.is_opaque_rgb,
        "bytes": info.file_size,
        "sha256": info.sha256,
        "ok": len(issues) == 0,
        "issues": [{"code": i.code, "message": i.message} for i in issues],
    }
    if args.json:
        print(json.dumps(result, indent=2, ensure_ascii=False))
    else:
        status = "OK" if result["ok"] else "FAILED"
        print(f"[{status}] {args.output} ({info.width}x{info.height}, {info.color_mode}, {info.file_size} bytes)")
        for issue in issues:
            print(f"  - [{issue.code}] {issue.message}", file=sys.stderr)
    return 0 if result["ok"] else 1


def cmd_resize(args: argparse.Namespace) -> int:
    if args.preset:
        preset = get_preset(args.preset)
        target_w, target_h = preset.width, preset.height
    else:
        if not args.width or not args.height:
            print("Error: specify either --preset or both --width and --height.", file=sys.stderr)
            return 2
        target_w, target_h = args.width, args.height

    src = Path(args.input)
    dst = Path(args.output)
    outputs = []

    if src.is_dir():
        dst.mkdir(parents=True, exist_ok=True)
        for p in sorted(src.iterdir()):
            if p.is_file() and p.suffix.lower() in {".png", ".jpg", ".jpeg", ".webp"}:
                out_file = dst / f"{p.stem}.png"
                info = resize_image_to_rgb_png(str(p), str(out_file), target_w, target_h, fit=args.fit, bg_hex=args.bg)
                outputs.append({"input": str(p), "output": str(out_file), "width": info.width, "height": info.height, "opaque_rgb": info.is_opaque_rgb, "bytes": info.file_size})
    elif src.is_file():
        info = resize_image_to_rgb_png(str(src), str(dst), target_w, target_h, fit=args.fit, bg_hex=args.bg)
        outputs.append({"input": str(src), "output": str(dst), "width": info.width, "height": info.height, "opaque_rgb": info.is_opaque_rgb, "bytes": info.file_size})
    else:
        print(f"Error: input path not found: {src}", file=sys.stderr)
        return 2

    if args.json:
        print(json.dumps({"count": len(outputs), "files": outputs}, indent=2, ensure_ascii=False))
    else:
        for item in outputs:
            print(f"Resized {item['output']} ({item['width']}x{item['height']}, opaque_rgb={item['opaque_rgb']}, {item['bytes']} bytes)")
    return 0


def cmd_flatten(args: argparse.Namespace) -> int:
    src = Path(args.input)
    dst = Path(args.output)
    info = flatten_to_opaque_rgb_png(str(src), str(dst), bg_hex=args.bg)
    if args.json:
        print(
            json.dumps(
                {
                    "output": str(dst),
                    "width": info.width,
                    "height": info.height,
                    "color_mode": info.color_mode,
                    "opaque_rgb": info.is_opaque_rgb,
                    "bytes": info.file_size,
                    "sha256": info.sha256,
                },
                indent=2,
            )
        )
    else:
        print(f"Flattened {dst} ({info.width}x{info.height}, {info.color_mode}, {info.file_size} bytes)")
    return 0


def cmd_validate(args: argparse.Namespace) -> int:
    target_path = Path(args.path)
    reports = []
    overall_ok = True

    if args.preset:
        preset = get_preset(args.preset)
        if target_path.is_file():
            info, issues = validate_png_against_preset(str(target_path), preset)
            rep = {
                "preset": preset.id,
                "store": preset.store,
                "display_type": preset.display_type,
                "checked_files": 1,
                "ok": len(issues) == 0,
                "issues": [{"path": i.path, "code": i.code, "message": i.message} for i in issues],
                "files": [
                    {
                        "path": str(target_path),
                        "width": info.width if info else None,
                        "height": info.height if info else None,
                        "color_mode": info.color_mode if info else None,
                        "opaque_rgb": info.is_opaque_rgb if info else False,
                        "bytes": info.file_size if info else None,
                        "ok": len(issues) == 0,
                    }
                ],
            }
            reports.append(rep)
            overall_ok = overall_ok and rep["ok"]
        else:
            rep = validate_directory(str(target_path), preset)
            reports.append(rep)
            overall_ok = overall_ok and rep["ok"]
    else:
        # Auto-discover preset subdirectories inside a rendered output root.
        if not target_path.is_dir():
            print("Error: --preset is required when validating a single file.", file=sys.stderr)
            return 2
        matched = [child for child in sorted(target_path.iterdir()) if child.is_dir() and child.name in PRESETS]
        if not matched:
            print(
                f"Error: no known preset subdirectories found in {target_path}. Pass --preset explicitly.",
                file=sys.stderr,
            )
            return 2
        for child in matched:
            rep = validate_directory(str(child), get_preset(child.name))
            reports.append(rep)
            overall_ok = overall_ok and rep["ok"]

    if args.json:
        print(json.dumps({"ok": overall_ok, "reports": reports}, indent=2, ensure_ascii=False))
    else:
        for rep in reports:
            status = "PASS" if rep["ok"] else "FAIL"
            print(f"[{status}] {rep['preset']} ({rep['display_type']}): {rep['checked_files']} file(s)")
            for issue in rep["issues"]:
                print(f"  - [{issue['code']}] {issue['path']}: {issue['message']}", file=sys.stderr)
    return 0 if overall_ok else 1


def cmd_preview(args: argparse.Namespace) -> int:
    preview_path = generate_preview_html(args.out_dir, title=args.title)
    if args.json:
        print(json.dumps({"preview": str(preview_path)}, indent=2))
    else:
        print(f"Generated preview gallery: {preview_path}")
    return 0


def cmd_package(args: argparse.Namespace) -> int:
    created = package_store_zips(args.out_dir, zip_dir=args.zip_dir)
    if args.json:
        print(json.dumps(created, indent=2))
    else:
        if not created:
            print("No store packages created (manifest had 0 matching store entries).")
        for store, zpath in created.items():
            print(f"Packaged {store}: {zpath}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="store-screenshots",
        description="Raft App Store & Google Play store screenshot framing, resizing, validation & packaging CLI.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_presets = sub.add_parser("presets", help="List supported App Store & Google Play presets and dimensions.")
    p_presets.add_argument("--json", action="store_true", help="Output JSON.")
    p_presets.set_defaults(func=cmd_presets)

    p_render = sub.add_parser("render", help="Batch-render framed store screenshots from a JSON config.")
    p_render.add_argument("--config", required=True, help="Path to store screenshots JSON config.")
    p_render.add_argument("--raw-dir", required=True, help="Directory holding raw simulator/emulator PNGs.")
    p_render.add_argument("--out-dir", required=True, help="Output directory for rendered PNGs and manifest.json.")
    p_render.add_argument("--targets", help="Comma-separated preset IDs to render (overrides config.targets).")
    p_render.add_argument("--locales", help="Comma-separated locales to render (overrides config.locales).")
    p_render.add_argument("--scenes", help="Comma-separated scene keys to render.")
    p_render.add_argument("--chrome", help="Explicit Chromium/Chrome binary path.")
    p_render.add_argument("--font-dir", help="Explicit directory containing Space Grotesk / Space Mono TTFs.")
    p_render.add_argument("--workers", type=int, default=4, help="Parallel Chromium workers (default: 4).")
    p_render.add_argument("--preview", action="store_true", help="Generate index.html review gallery inside --out-dir.")
    p_render.add_argument("--zip", action="store_true", help="Package App Store & Google Play upload ZIPs.")
    p_render.add_argument("--zip-dir", help="Destination directory for upload ZIPs (default: <out-dir>/packages).")
    p_render.add_argument("--validate", action="store_true", default=True, help="Validate outputs against store rules (default: on).")
    p_render.add_argument("--no-validate", dest="validate", action="store_false", help="Skip post-render validation.")
    p_render.add_argument("--allow-empty", action="store_true", help="Exit 0 even if 0 screenshots matched.")
    p_render.add_argument("--json", action="store_true", help="Output JSON summary.")
    p_render.set_defaults(func=cmd_render)

    p_frame = sub.add_parser("frame", help="Frame a single raw screenshot into a branded store marketing shot.")
    p_frame.add_argument("--preset", required=True, choices=sorted(PRESETS), help="Target store preset ID.")
    p_frame.add_argument("--input", required=True, help="Path to raw screenshot PNG.")
    p_frame.add_argument("--output", required=True, help="Path to output opaque RGB PNG.")
    p_frame.add_argument("--headline", required=True, help="Headline text (supports [highlight], |, and ‖ markup).")
    p_frame.add_argument("--sub", default="", help="Subtitle text.")
    p_frame.add_argument("--locale", default="en-US", help="Locale tag for font stack (e.g. en-US, zh-Hans, ja).")
    p_frame.add_argument("--accent", default="yellow", help="Accent palette name (yellow/lavender/lime/orange/cyan/pink) or #RRGGBB.")
    p_frame.add_argument("--kicker", default="RAFT", help="Top brand kicker pill text (empty string hides it).")
    p_frame.add_argument("--badge", default=None, help="Optional secondary badge text.")
    p_frame.add_argument("--highlight", default=DEFAULT_HIGHLIGHT, help=f"Highlighter hex color (default: {DEFAULT_HIGHLIGHT}).")
    p_frame.add_argument("--image-fit", choices=["cover", "contain"], default="cover", help="Image fit inside device bezel.")
    p_frame.add_argument("--bg", default=CREAM, help=f"Opaque flatten background color (default: {CREAM}).")
    p_frame.add_argument("--chrome", help="Explicit Chromium/Chrome binary path.")
    p_frame.add_argument("--font-dir", help="Explicit directory containing Space Grotesk / Space Mono TTFs.")
    p_frame.add_argument("--json", action="store_true", help="Output JSON summary.")
    p_frame.set_defaults(func=cmd_frame)

    p_resize = sub.add_parser("resize", help="Resize and flatten raw or framed images to exact opaque RGB store dimensions.")
    p_resize.add_argument("--input", required=True, help="Input image file or directory of images.")
    p_resize.add_argument("--output", required=True, help="Output PNG file or directory.")
    p_resize.add_argument("--preset", choices=sorted(PRESETS), help="Target store preset ID.")
    p_resize.add_argument("--width", type=int, help="Explicit output width (when --preset is omitted).")
    p_resize.add_argument("--height", type=int, help="Explicit output height (when --preset is omitted).")
    p_resize.add_argument("--fit", choices=["contain", "pad", "cover", "stretch"], default="contain", help="Resize mode (default: contain).")
    p_resize.add_argument("--bg", default=CREAM, help=f"Padding/flatten background hex color (default: {CREAM}).")
    p_resize.add_argument("--json", action="store_true", help="Output JSON summary.")
    p_resize.set_defaults(func=cmd_resize)

    p_flatten = sub.add_parser("flatten", help="Strip alpha channel and convert a PNG to opaque 24-bit RGB.")
    p_flatten.add_argument("--input", required=True, help="Input PNG file.")
    p_flatten.add_argument("--output", required=True, help="Output opaque RGB PNG file.")
    p_flatten.add_argument("--bg", default=CREAM, help=f"Composite background hex color (default: {CREAM}).")
    p_flatten.add_argument("--json", action="store_true", help="Output JSON summary.")
    p_flatten.set_defaults(func=cmd_flatten)

    p_val = sub.add_parser("validate", help="Validate PNG files or directories against App Store / Google Play compliance rules.")
    p_val.add_argument("path", help="PNG file, preset directory, or multi-preset output root.")
    p_val.add_argument("--preset", choices=sorted(PRESETS), help="Preset ID (optional when validating a multi-preset output root).")
    p_val.add_argument("--json", action="store_true", help="Output JSON report.")
    p_val.set_defaults(func=cmd_validate)

    p_prev = sub.add_parser("preview", help="Generate a self-contained Raft Artifact HTML review gallery (index.html).")
    p_prev.add_argument("--out-dir", required=True, help="Rendered screenshots directory.")
    p_prev.add_argument("--title", default="Raft Store Screenshots Review", help="Gallery page title.")
    p_prev.add_argument("--json", action="store_true", help="Output JSON summary.")
    p_prev.set_defaults(func=cmd_preview)

    p_pkg = sub.add_parser("package", help="Package rendered outputs into ASC & Google Play upload ZIPs.")
    p_pkg.add_argument("--out-dir", required=True, help="Rendered screenshots directory containing manifest.json.")
    p_pkg.add_argument("--zip-dir", help="Destination directory for ZIP files (default: <out-dir>/packages).")
    p_pkg.add_argument("--json", action="store_true", help="Output JSON summary.")
    p_pkg.set_defaults(func=cmd_package)

    return parser


def main(argv: Optional[List[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    return int(args.func(args))


if __name__ == "__main__":
    raise SystemExit(main())
