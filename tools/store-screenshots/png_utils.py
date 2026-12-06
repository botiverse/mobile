"""Zero-dependency PNG header inspector, RGB flattener, and aspect-preserving resizer.

Uses Pillow when installed, falls back to `ffmpeg` when available, and provides a pure-Python
PNG RGBA->RGB flattener so opaque 24-bit RGB output works on every environment without pip installs.
"""
from __future__ import annotations

import hashlib
import os
import shutil
import struct
import subprocess
import zlib
from dataclasses import dataclass
from typing import Optional, Tuple

try:
    from PIL import Image as _PilImage  # type: ignore
except Exception:
    _PilImage = None


PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"
# PNG color types:
# 0 = Grayscale, 2 = Truecolor (RGB), 3 = Indexed, 4 = Grayscale+Alpha, 6 = Truecolor+Alpha (RGBA)
COLOR_TYPE_NAMES = {
    0: "grayscale",
    2: "rgb",
    3: "indexed",
    4: "grayscale-alpha",
    6: "rgba",
}


@dataclass(frozen=True)
class PngInfo:
    path: str
    width: int
    height: int
    bit_depth: int
    color_type: int
    has_trns: bool
    file_size: int
    sha256: str

    @property
    def has_alpha(self) -> bool:
        return self.color_type in (4, 6) or self.has_trns

    @property
    def is_opaque_rgb(self) -> bool:
        return self.color_type == 2 and self.bit_depth == 8 and not self.has_trns

    @property
    def color_mode(self) -> str:
        base = COLOR_TYPE_NAMES.get(self.color_type, f"unknown({self.color_type})")
        return f"{base}+tRNS" if self.has_trns else base


def parse_hex_color(color: str) -> Tuple[int, int, int]:
    cleaned = color.strip().lstrip("#")
    if len(cleaned) == 3:
        cleaned = "".join(ch * 2 for ch in cleaned)
    if len(cleaned) != 6:
        raise ValueError(f"Expected 6-digit hex color, got '{color}'")
    return int(cleaned[0:2], 16), int(cleaned[2:4], 16), int(cleaned[4:6], 16)


def inspect_png(path: str) -> PngInfo:
    with open(path, "rb") as f:
        data = f.read()
    if len(data) < 33 or data[:8] != PNG_SIGNATURE:
        raise ValueError(f"Not a valid PNG file: {path}")
    width = height = bit_depth = color_type = -1
    has_trns = False
    pos = 8
    while pos + 8 <= len(data):
        length, chunk_type = struct.unpack(">I4s", data[pos : pos + 8])
        chunk_start = pos + 8
        chunk_end = chunk_start + length
        if chunk_end + 4 > len(data):
            raise ValueError(f"Truncated PNG chunk in {path}")
        if chunk_type == b"IHDR":
            if length < 13:
                raise ValueError(f"Invalid IHDR length in {path}")
            width, height, bit_depth, color_type = struct.unpack(
                ">IIBB", data[chunk_start : chunk_start + 10]
            )
        elif chunk_type == b"tRNS":
            has_trns = True
        elif chunk_type == b"IEND":
            break
        pos = chunk_end + 4
    if width <= 0 or height <= 0:
        raise ValueError(f"Missing IHDR in PNG: {path}")
    return PngInfo(
        path=path,
        width=width,
        height=height,
        bit_depth=bit_depth,
        color_type=color_type,
        has_trns=has_trns,
        file_size=len(data),
        sha256=hashlib.sha256(data).hexdigest(),
    )


def _png_chunk(chunk_type: bytes, payload: bytes) -> bytes:
    crc = zlib.crc32(chunk_type + payload) & 0xFFFFFFFF
    return struct.pack(">I", len(payload)) + chunk_type + payload + struct.pack(">I", crc)


def write_rgb_png_bytes(width: int, height: int, rgb_rows: bytes) -> bytes:
    """Encode raw tightly-packed 24-bit RGB scanlines (`height * width * 3` bytes) as a valid opaque RGB PNG."""
    stride = width * 3
    if len(rgb_rows) != height * stride:
        raise ValueError(f"Expected {height * stride} RGB bytes, got {len(rgb_rows)}")
    raw = bytearray((stride + 1) * height)
    for y in range(height):
        src = y * stride
        dst = y * (stride + 1)
        raw[dst] = 0  # filter type None
        raw[dst + 1 : dst + 1 + stride] = rgb_rows[src : src + stride]
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    idat = zlib.compress(bytes(raw), level=6)
    return PNG_SIGNATURE + _png_chunk(b"IHDR", ihdr) + _png_chunk(b"IDAT", idat) + _png_chunk(b"IEND", b"")


def write_solid_rgb_png(path: str, width: int, height: int, color_hex: str = "#FFFAEF") -> PngInfo:
    """Create a solid 24-bit opaque RGB PNG (useful for synthetic fixtures and tests)."""
    r, g, b = parse_hex_color(color_hex)
    row = bytes((r, g, b)) * width
    data = write_rgb_png_bytes(width, height, row * height)
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)
    return inspect_png(path)


def _paeth(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa = abs(p - a)
    pb = abs(p - b)
    pc = abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    if pb <= pc:
        return b
    return c


def _pure_python_flatten_rgba_png(src_path: str, dst_path: str, bg_hex: str) -> None:
    """Flatten an 8-bit non-interlaced RGB/RGBA PNG over an opaque background using stdlib only."""
    with open(src_path, "rb") as f:
        data = f.read()
    if data[:8] != PNG_SIGNATURE:
        raise ValueError(f"Not a PNG file: {src_path}")
    width = height = bit_depth = color_type = interlace = 0
    idat_parts = []
    pos = 8
    while pos + 8 <= len(data):
        length, ctype = struct.unpack(">I4s", data[pos : pos + 8])
        cstart = pos + 8
        cend = cstart + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, _comp, _filt, interlace = struct.unpack(
                ">IIBBBBB", data[cstart : cstart + 13]
            )
        elif ctype == b"IDAT":
            idat_parts.append(data[cstart:cend])
        elif ctype == b"IEND":
            break
        pos = cend + 4
    if bit_depth != 8 or interlace != 0 or color_type not in (2, 6):
        raise RuntimeError(
            f"Pure-Python PNG flattener supports 8-bit non-interlaced RGB/RGBA only "
            f"(got bit_depth={bit_depth}, color_type={color_type}, interlace={interlace}); install Pillow or ffmpeg."
        )
    bpp = 3 if color_type == 2 else 4
    stride = width * bpp
    raw = zlib.decompress(b"".join(idat_parts))
    bg_r, bg_g, bg_b = parse_hex_color(bg_hex)
    prev = bytearray(stride)
    out_rgb = bytearray(width * height * 3)
    idx = 0
    for y in range(height):
        flt = raw[idx]
        idx += 1
        row = bytearray(raw[idx : idx + stride])
        idx += stride
        if flt == 1:  # Sub
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 0xFF
        elif flt == 2:  # Up
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif flt == 3:  # Average
            for i in range(stride):
                left = row[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif flt == 4:  # Paeth
            for i in range(stride):
                left = row[i - bpp] if i >= bpp else 0
                up = prev[i]
                up_left = prev[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + _paeth(left, up, up_left)) & 0xFF
        elif flt != 0:
            raise ValueError(f"Unsupported PNG filter {flt}")
        prev = row
        dst_row = y * width * 3
        if bpp == 3:
            out_rgb[dst_row : dst_row + width * 3] = row
        else:
            for x in range(width):
                s = x * 4
                d = dst_row + x * 3
                a = row[s + 3]
                if a == 255:
                    out_rgb[d] = row[s]
                    out_rgb[d + 1] = row[s + 1]
                    out_rgb[d + 2] = row[s + 2]
                elif a == 0:
                    out_rgb[d] = bg_r
                    out_rgb[d + 1] = bg_g
                    out_rgb[d + 2] = bg_b
                else:
                    inv = 255 - a
                    out_rgb[d] = (row[s] * a + bg_r * inv + 127) // 255
                    out_rgb[d + 1] = (row[s + 1] * a + bg_g * inv + 127) // 255
                    out_rgb[d + 2] = (row[s + 2] * a + bg_b * inv + 127) // 255
    encoded = write_rgb_png_bytes(width, height, bytes(out_rgb))
    os.makedirs(os.path.dirname(os.path.abspath(dst_path)), exist_ok=True)
    with open(dst_path, "wb") as f:
        f.write(encoded)


def find_ffmpeg() -> Optional[str]:
    return shutil.which("ffmpeg")


def flatten_to_opaque_rgb_png(src_path: str, dst_path: str, bg_hex: str = "#FFFFFF") -> PngInfo:
    """Convert any PNG (including RGBA/indexed) into a 24-bit opaque RGB PNG with zero alpha."""
    os.makedirs(os.path.dirname(os.path.abspath(dst_path)), exist_ok=True)
    if _PilImage is not None:
        with _PilImage.open(src_path) as im:
            bg = parse_hex_color(bg_hex)
            if im.mode in ("RGBA", "LA") or ("transparency" in im.info):
                rgba = im.convert("RGBA")
                canvas = _PilImage.new("RGB", rgba.size, bg)
                canvas.paste(rgba, mask=rgba.split()[3])
                canvas.save(dst_path, "PNG", optimize=True)
            else:
                im.convert("RGB").save(dst_path, "PNG", optimize=True)
        return inspect_png(dst_path)

    ffmpeg = find_ffmpeg()
    if ffmpeg:
        r, g, b = parse_hex_color(bg_hex)
        hex_color = f"0x{r:02x}{g:02x}{b:02x}"
        info = inspect_png(src_path)
        tmp_out = dst_path + ".rgb.tmp.png"
        subprocess.run(
            [
                ffmpeg,
                "-y",
                "-loglevel",
                "error",
                "-f",
                "lavfi",
                "-i",
                f"color=c={hex_color}:s={info.width}x{info.height}",
                "-i",
                src_path,
                "-filter_complex",
                "[0:v][1:v]overlay=0:0:shortest=1,format=rgb24",
                "-frames:v",
                "1",
                tmp_out,
            ],
            check=True,
            timeout=60,
        )
        os.replace(tmp_out, dst_path)
        return inspect_png(dst_path)

    _pure_python_flatten_rgba_png(src_path, dst_path, bg_hex)
    return inspect_png(dst_path)


def resize_image_to_rgb_png(
    src_path: str,
    dst_path: str,
    target_w: int,
    target_h: int,
    fit: str = "contain",
    bg_hex: str = "#FFFAEF",
) -> PngInfo:
    """Resize/crop/pad an image to exact `(target_w, target_h)` as a 24-bit opaque RGB PNG.

    Modes:
    - `contain` / `pad`: preserve full aspect ratio without cropping; pad excess with `bg_hex`.
    - `cover`: fill target completely preserving aspect ratio, center-cropping excess.
    - `stretch`: exact scale (not recommended for UI screenshots; available when aspect matches).
    """
    if fit not in ("contain", "pad", "cover", "stretch"):
        raise ValueError(f"Unsupported fit mode '{fit}'. Use contain, pad, cover, or stretch.")
    os.makedirs(os.path.dirname(os.path.abspath(dst_path)), exist_ok=True)
    bg = parse_hex_color(bg_hex)

    if _PilImage is not None:
        with _PilImage.open(src_path) as raw:
            if raw.mode in ("RGBA", "LA") or ("transparency" in raw.info):
                rgba = raw.convert("RGBA")
                im = _PilImage.new("RGB", rgba.size, bg)
                im.paste(rgba, mask=rgba.split()[3])
            else:
                im = raw.convert("RGB")
            src_w, src_h = im.size
            resample = _PilImage.Resampling.LANCZOS if hasattr(_PilImage, "Resampling") else _PilImage.LANCZOS
            if fit in ("contain", "pad"):
                scale = min(target_w / src_w, target_h / src_h)
                new_w = max(1, round(src_w * scale))
                new_h = max(1, round(src_h * scale))
                resized = im.resize((new_w, new_h), resample)
                out = _PilImage.new("RGB", (target_w, target_h), bg)
                out.paste(resized, ((target_w - new_w) // 2, (target_h - new_h) // 2))
            elif fit == "cover":
                scale = max(target_w / src_w, target_h / src_h)
                new_w = max(target_w, round(src_w * scale))
                new_h = max(target_h, round(src_h * scale))
                resized = im.resize((new_w, new_h), resample)
                left = (new_w - target_w) // 2
                top = (new_h - target_h) // 2
                out = resized.crop((left, top, left + target_w, top + target_h))
            else:
                out = im.resize((target_w, target_h), resample)
            out.save(dst_path, "PNG", optimize=True)
        return inspect_png(dst_path)

    ffmpeg = find_ffmpeg()
    if not ffmpeg:
        raise RuntimeError("Resize requires Pillow or ffmpeg in PATH.")
    r, g, b = bg
    hex_color = f"0x{r:02x}{g:02x}{b:02x}"
    if fit in ("contain", "pad"):
        vf = (
            f"scale={target_w}:{target_h}:force_original_aspect_ratio=decrease:flags=lanczos,"
            f"pad={target_w}:{target_h}:(ow-iw)/2:(oh-ih)/2:color={hex_color},format=rgb24"
        )
    elif fit == "cover":
        vf = (
            f"scale={target_w}:{target_h}:force_original_aspect_ratio=increase:flags=lanczos,"
            f"crop={target_w}:{target_h}:(iw-ow)/2:(ih-oh)/2,format=rgb24"
        )
    else:
        vf = f"scale={target_w}:{target_h}:flags=lanczos,format=rgb24"

    tmp_out = dst_path + ".resize.tmp.png"
    subprocess.run(
        [
            ffmpeg,
            "-y",
            "-loglevel",
            "error",
            "-i",
            src_path,
            "-vf",
            vf,
            "-frames:v",
            "1",
            tmp_out,
        ],
        check=True,
        timeout=60,
    )
    os.replace(tmp_out, dst_path)
    return inspect_png(dst_path)
