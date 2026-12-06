#!/usr/bin/env python3
from __future__ import annotations

import argparse
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path
from typing import Callable, Sequence
from urllib.parse import urlparse

REPO_ROOT = Path(__file__).resolve().parents[1]
AEA_HELPER = REPO_ROOT / "scripts" / "ios_ipsw_aea_decrypt.go"
Runner = Callable[..., str]


class CliError(RuntimeError):
    pass


def parse_hex(value: str) -> int:
    try:
        return int(value, 0)
    except ValueError as error:
        raise argparse.ArgumentTypeError(f"expected an integer address such as 0x1846d5000: {value}") from error


def require_apple_cdn_url(value: str) -> str:
    parsed = urlparse(value)
    if parsed.scheme != "https" or parsed.hostname != "updates.cdn-apple.com":
        raise CliError("remote input must be an official https://updates.cdn-apple.com IPSW URL")
    return value


def run_command(argv: Sequence[str], *, cwd: Path | None = None, stdout_path: Path | None = None) -> str:
    printable = " ".join(str(part) for part in argv)
    print(f"+ {printable}", file=sys.stderr)
    result = subprocess.run(
        [str(part) for part in argv],
        cwd=str(cwd) if cwd else None,
        text=True,
        capture_output=True,
        check=False,
    )
    combined = result.stdout + result.stderr
    if stdout_path:
        stdout_path.parent.mkdir(parents=True, exist_ok=True)
        stdout_path.write_text(combined, encoding="utf-8")
    if result.returncode != 0:
        tail = "\n".join(combined.splitlines()[-30:])
        raise CliError(f"command failed ({result.returncode}): {printable}\n{tail}")
    return result.stdout


def parse_remote_info(text: str) -> dict[str, str]:
    result: dict[str, str] = {}
    for line in text.splitlines():
        match = re.match(r"^(Version|BuildVersion|SystemOS|AppOS)\s*=\s*(\S+)\s*$", line.strip())
        if match:
            result[match.group(1)] = match.group(2)
    for key in ("Version", "BuildVersion", "SystemOS"):
        if key not in result:
            raise CliError(f"ipsw info did not report {key}; refusing to guess the SystemOS image")
    return result


def parse_mount_point(text: str) -> Path:
    matches = re.findall(r"\s(/Volumes/[^\r\n]+?)\s*$", text, flags=re.MULTILINE)
    if len(matches) != 1:
        raise CliError("hdiutil attach did not report exactly one /Volumes mount point")
    return Path(matches[0])


def parse_uuid(text: str) -> str:
    match = re.search(r"\bUUID:\s*([0-9A-Fa-f-]{36})\b", text)
    if not match:
        raise CliError("dwarfdump did not report a Mach-O UUID")
    return match.group(1).upper()


def verify_uuid(actual: str, expected: str) -> None:
    if actual.upper() != expected.upper():
        raise CliError(f"symbol UUID mismatch: expected {expected.upper()}, got {actual.upper()}")


def select_cache(mount_point: Path, requested_name: str | None) -> Path:
    cache_root = mount_point / "System" / "Library" / "Caches" / "com.apple.dyld"
    if requested_name:
        candidate = cache_root / requested_name
        if not candidate.is_file():
            raise CliError(f"requested dyld cache does not exist: {candidate}")
        return candidate
    candidates = sorted(
        path for path in cache_root.glob("dyld_shared_cache_*") if path.is_file() and "." not in path.name
    )
    for name in ("dyld_shared_cache_arm64e_x1", "dyld_shared_cache_arm64e", "dyld_shared_cache_arm64"):
        for candidate in candidates:
            if candidate.name == name:
                return candidate
    if len(candidates) == 1:
        return candidates[0]
    names = ", ".join(path.name for path in candidates) or "<none>"
    raise CliError(f"cannot choose a dyld cache; pass --cache-name. Candidates: {names}")


def symbolicate(
    *,
    ipsw_bin: Path,
    cache: Path,
    image: str,
    preferred_base: int,
    offsets: Sequence[int],
    frames: Sequence[str] | None,
    output: Path,
    runner: Runner = run_command,
) -> list[dict[str, object]]:
    if not offsets:
        raise CliError("at least one --offset is required")
    if frames and len(frames) != len(offsets):
        raise CliError("--frame count must match --offset count")
    records: list[dict[str, object]] = []
    lines: list[str] = []
    for index, offset in enumerate(offsets):
        frame = frames[index] if frames else str(index + 2)
        address = preferred_base + offset
        address_hex = hex(address)
        result = runner([ipsw_bin, "dyld", "a2s", cache, address_hex, "-i"])
        if f"/{image}.framework/{image}" not in result:
            raise CliError(f"frame #{frame} did not resolve inside {image}.framework/{image}")
        symbol_line = next(
            (line.strip() for line in result.splitlines() if line.strip().startswith(f"{address_hex}:")),
            None,
        )
        if not symbol_line:
            raise CliError(f"ipsw dyld a2s returned no symbol for frame #{frame} at {address_hex}")
        lines.append(f"#{frame} offset={hex(offset)} unslid={address_hex} {symbol_line}")
        records.append({"frame": frame, "offset": hex(offset), "unslid": address_hex, "symbol": symbol_line})
    output.parent.mkdir(parents=True, exist_ok=True)
    output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return records


def prepare(
    args: argparse.Namespace,
    *,
    runner: Runner = run_command,
) -> tuple[dict[str, object], Path | None]:
    require_apple_cdn_url(args.url)
    work_dir = args.work_dir.resolve()
    work_dir.mkdir(parents=True, exist_ok=True)
    ipsw_bin = args.ipsw_bin.resolve()
    ipsw_source = args.ipsw_source.resolve()
    if not ipsw_bin.is_file():
        raise CliError(f"ipsw binary not found: {ipsw_bin}")
    if not (ipsw_source / "go.mod").is_file():
        raise CliError(f"ipsw source checkout with go.mod not found: {ipsw_source}")
    if not AEA_HELPER.is_file():
        raise CliError(f"AEA helper not found: {AEA_HELPER}")

    info_text = runner([ipsw_bin, "info", "--remote", args.url], stdout_path=work_dir / "ipsw-info.txt")
    info = parse_remote_info(info_text)
    system_dmg = info["SystemOS"]
    runner(
        [ipsw_bin, "extract", "--remote", "--pattern", f"^{re.escape(system_dmg)}$", "-o", work_dir, args.url],
        stdout_path=work_dir / "ipsw-extract-system-os.txt",
    )
    aea_matches = sorted(work_dir.rglob(system_dmg))
    if len(aea_matches) != 1:
        raise CliError(f"expected one extracted {system_dmg}, found {len(aea_matches)}")
    aea_path = aea_matches[0]
    runner(
        ["go", "run", AEA_HELPER, aea_path, aea_path.parent],
        cwd=ipsw_source,
        stdout_path=work_dir / "aea-decrypt.txt",
    )
    dmg_path = aea_path.with_suffix("")
    if not dmg_path.is_file():
        raise CliError(f"AEA decryption did not produce {dmg_path}")

    mount_text = runner(
        ["hdiutil", "attach", "-readonly", "-nobrowse", dmg_path],
        stdout_path=work_dir / "hdiutil-attach.txt",
    )
    mount_point = parse_mount_point(mount_text)
    manifest: dict[str, object] = {
        "schemaVersion": 1,
        "sourceUrl": args.url,
        "version": info["Version"],
        "build": info["BuildVersion"],
        "systemDmg": str(dmg_path),
        "image": args.image,
    }
    try:
        cache = select_cache(mount_point, args.cache_name)
        runner(
            [ipsw_bin, "dyld", "extract", cache, args.image, "-o", work_dir],
            stdout_path=work_dir / "dyld-extract.txt",
        )
        image_path = work_dir / args.image
        if not image_path.is_file():
            raise CliError(f"dyld extraction did not produce {image_path}")
        uuid_text = runner(["dwarfdump", "--uuid", image_path], stdout_path=work_dir / "dwarfdump-uuid.txt")
        actual_uuid = parse_uuid(uuid_text)
        verify_uuid(actual_uuid, args.expected_uuid)
        output = work_dir / f"a2s-{args.image}.txt"
        records = symbolicate(
            ipsw_bin=ipsw_bin,
            cache=cache,
            image=args.image,
            preferred_base=args.preferred_base,
            offsets=args.offsets,
            frames=args.frames,
            output=output,
            runner=runner,
        )
        manifest.update(
            {
                "cacheName": cache.name,
                "imagePath": str(image_path),
                "uuid": actual_uuid,
                "preferredBase": hex(args.preferred_base),
                "symbolsPath": str(output),
                "frames": records,
            }
        )
    finally:
        if not args.keep_mounted:
            runner(["hdiutil", "detach", mount_point], stdout_path=work_dir / "hdiutil-detach.txt")

    manifest["mountPoint"] = str(mount_point) if args.keep_mounted else None
    manifest_path = work_dir / "manifest.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    return manifest, mount_point if args.keep_mounted else None


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Extract same-UUID iOS system symbols from an official IPSW and symbolicate dyld-cache offsets."
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    def add_symbolication_arguments(subparser: argparse.ArgumentParser) -> None:
        subparser.add_argument("--ipsw-bin", type=Path, default=Path(shutil.which("ipsw") or "ipsw"))
        subparser.add_argument("--image", default="UIKitCore")
        subparser.add_argument("--preferred-base", type=parse_hex, required=True)
        subparser.add_argument("--offset", dest="offsets", type=parse_hex, action="append", required=True)
        subparser.add_argument("--frame", dest="frames", action="append")

    run_parser = subparsers.add_parser("run", help="download SystemOS, extract an image and symbolicate offsets")
    run_parser.add_argument("--url", required=True)
    run_parser.add_argument("--work-dir", type=Path, required=True)
    run_parser.add_argument("--ipsw-source", type=Path, required=True)
    run_parser.add_argument("--expected-uuid", required=True)
    run_parser.add_argument("--cache-name")
    run_parser.add_argument("--keep-mounted", action="store_true")
    add_symbolication_arguments(run_parser)

    symbols_parser = subparsers.add_parser("symbolicate", help="symbolicate offsets in an existing mounted cache")
    symbols_parser.add_argument("--cache", type=Path, required=True)
    symbols_parser.add_argument("--output", type=Path, required=True)
    add_symbolication_arguments(symbols_parser)
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        if args.command == "run":
            manifest, _ = prepare(args)
            print(json.dumps(manifest, indent=2, ensure_ascii=False))
        else:
            records = symbolicate(
                ipsw_bin=args.ipsw_bin.resolve(),
                cache=args.cache.resolve(),
                image=args.image,
                preferred_base=args.preferred_base,
                offsets=args.offsets,
                frames=args.frames,
                output=args.output.resolve(),
            )
            print(json.dumps({"symbolsPath": str(args.output.resolve()), "frames": records}, indent=2, ensure_ascii=False))
        return 0
    except (CliError, OSError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
