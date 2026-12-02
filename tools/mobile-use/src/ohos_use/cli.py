from __future__ import annotations

import argparse
import json
from pathlib import Path
from typing import Any

from device_use.runner import DeviceUseError

from .config import OhosConfig
from .emulator import OhosEmulator
from .hdc import OhosDevice, OhosUseError


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not hasattr(args, "func"):
        parser.print_help()
        return 2
    config = OhosConfig.from_defaults(hdc=args.hdc, emulator=args.emulator, device=args.device)
    try:
        payload = args.func(args, config)
    except (OhosUseError, DeviceUseError) as exc:
        print_payload({"ok": False, "error": str(exc)}, pretty=args.pretty)
        return 1
    print_payload({"ok": True, **payload}, pretty=args.pretty)
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="ohos-use", description="HarmonyOS hdc and Emulator automation CLI.")
    parser.add_argument("--hdc", default=None, help="hdc executable path (or OHOS_HDC)")
    parser.add_argument("--emulator", default=None, help="Emulator executable path (or OHOS_EMULATOR)")
    parser.add_argument("--device", default=None, help="hdc target (or OHOS_DEVICE)")
    parser.add_argument("--pretty", action="store_true", help="Pretty-print JSON")
    sub = parser.add_subparsers(dest="command")

    add(sub, "doctor", cmd_doctor, "Inspect hdc and Emulator setup")
    add(sub, "devices", cmd_devices, "List hdc targets")
    add(sub, "sysinfo", cmd_sysinfo, "Read HarmonyOS system information")

    images = add(sub, "emulator-images", cmd_emulator_images, "List Emulator images")
    images.add_argument("--device-type", default="Phone")
    images.add_argument("--all", action="store_true", help="Include images not downloaded")

    add(sub, "emulator-list", cmd_emulator_list, "List Emulator instances")

    create = add(sub, "emulator-create", cmd_emulator_create, "Create an Emulator instance")
    add_emulator_name(create)
    create.add_argument("--os-version", required=True)
    create.add_argument("--device-type", default="Phone")
    create.add_argument("--memory", type=int, default=4)
    create.add_argument("--hot-boot", action=argparse.BooleanOptionalAction, default=False)

    start = add(sub, "emulator-start", cmd_emulator_start, "Start an Emulator in the foreground")
    add_emulator_name(start)
    start.add_argument("--memory", type=int, default=4)

    stop = add(sub, "emulator-stop", cmd_emulator_stop, "Stop an Emulator instance")
    add_emulator_name(stop)

    state = add(sub, "state", cmd_state, "Capture screenshot and UI layout")
    add_artifact_args(state)
    screenshot = add(sub, "screenshot", cmd_screenshot, "Capture a JPEG screenshot")
    add_artifact_args(screenshot)
    layout = add(sub, "dump-layout", cmd_dump_layout, "Capture UI layout JSON")
    add_artifact_args(layout)

    tap = add(sub, "tap", cmd_tap, "Tap device-pixel coordinates", aliases=["click"])
    tap.add_argument("x", type=int)
    tap.add_argument("y", type=int)

    swipe = add(sub, "swipe", cmd_swipe, "Swipe device-pixel coordinates")
    swipe.add_argument("x1", type=int)
    swipe.add_argument("y1", type=int)
    swipe.add_argument("x2", type=int)
    swipe.add_argument("y2", type=int)
    swipe.add_argument("--velocity", type=int, default=600)

    key = add(sub, "key", cmd_key, "Send Back/Home/Power or a numeric key ID")
    key.add_argument("key_name")

    shell = add(sub, "shell", cmd_shell, "Run a shell command on the device")
    shell.add_argument("command", nargs=argparse.REMAINDER)

    hilog = add(sub, "hilog", cmd_hilog, "Capture hilog for a bounded duration")
    add_artifact_args(hilog)
    hilog.add_argument("--duration", type=float, default=10)
    hilog.add_argument("--filter-regex", default=None)
    return parser


def add(
    sub: argparse._SubParsersAction[argparse.ArgumentParser],
    name: str,
    func: Any,
    help_text: str,
    *,
    aliases: list[str] | None = None,
) -> argparse.ArgumentParser:
    parser = sub.add_parser(name, aliases=aliases or [], help=help_text)
    parser.add_argument("--pretty", action="store_true", help=argparse.SUPPRESS)
    parser.set_defaults(func=func)
    return parser


def add_artifact_args(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--out", default="/tmp/ohos-use")
    parser.add_argument("--prefix", default="state")


def add_emulator_name(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--name", required=True)


def cmd_doctor(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return {
        "tools": config.tool_status(),
        "hdc_version": OhosDevice(config).hdc(["-v"], device=False).stdout.strip(),
        "emulator_version": OhosEmulator(config).version(),
    }


def cmd_devices(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return {"devices": OhosDevice(config).devices()}


def cmd_sysinfo(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return OhosDevice(config).sysinfo()


def cmd_emulator_images(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return {"images": OhosEmulator(config).images(device_type=args.device_type, downloaded=not args.all)}


def cmd_emulator_list(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return {"instances": OhosEmulator(config).instances()}


def cmd_emulator_create(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    result = OhosEmulator(config).create(
        name=args.name,
        os_version=args.os_version,
        device_type=args.device_type,
        memory=args.memory,
        hot_boot=args.hot_boot,
    )
    return {"result": result.as_dict()}


def cmd_emulator_start(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    result = OhosEmulator(config).start(name=args.name, memory=args.memory)
    return {"result": result.as_dict()}


def cmd_emulator_stop(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    result = OhosEmulator(config).stop(name=args.name)
    return {"result": result.as_dict()}


def cmd_state(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return OhosDevice(config).state(out=Path(args.out).expanduser(), prefix=args.prefix)


def cmd_screenshot(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return OhosDevice(config).screenshot(out=Path(args.out).expanduser(), prefix=args.prefix)


def cmd_dump_layout(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return OhosDevice(config).dump_layout(out=Path(args.out).expanduser(), prefix=args.prefix)


def cmd_tap(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    result = OhosDevice(config).tap(args.x, args.y)
    return {"x": args.x, "y": args.y, "coordinate_space": "device_pixels", "result": result.as_dict()}


def cmd_swipe(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    result = OhosDevice(config).swipe(x1=args.x1, y1=args.y1, x2=args.x2, y2=args.y2, velocity=args.velocity)
    return {
        "x1": args.x1,
        "y1": args.y1,
        "x2": args.x2,
        "y2": args.y2,
        "velocity": args.velocity,
        "coordinate_space": "device_pixels",
        "result": result.as_dict(),
    }


def cmd_key(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    result = OhosDevice(config).key(args.key_name)
    return {"key": args.key_name, "result": result.as_dict()}


def cmd_shell(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    command = list(args.command)
    if command and command[0] == "--":
        command = command[1:]
    if not command:
        raise OhosUseError("shell requires a command, usually after --")
    result = OhosDevice(config).shell(" ".join(command))
    return {"result": result.as_dict()}


def cmd_hilog(args: argparse.Namespace, config: OhosConfig) -> dict[str, object]:
    return OhosDevice(config).capture_hilog(
        out=Path(args.out).expanduser(),
        prefix=args.prefix,
        duration_seconds=args.duration,
        filter_regex=args.filter_regex,
    )


def print_payload(payload: dict[str, object], *, pretty: bool) -> None:
    print(json.dumps(payload, ensure_ascii=False, sort_keys=True, indent=2 if pretty else None))
