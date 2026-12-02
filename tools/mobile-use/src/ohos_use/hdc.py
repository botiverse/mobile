from __future__ import annotations

import re
import uuid
from datetime import datetime
from pathlib import Path
from typing import Any

from device_use.runner import CommandResult, DeviceUseError, run_command

from .config import OhosConfig


class OhosUseError(DeviceUseError):
    pass


class OhosDevice:
    def __init__(self, config: OhosConfig):
        self.config = config

    def hdc(
        self,
        args: list[str],
        *,
        device: bool = True,
        check: bool = True,
        timeout: float | None = None,
    ) -> CommandResult:
        argv = [self.config.hdc]
        if device:
            argv.extend(["-t", self.ensure_device()])
        argv.extend(args)
        try:
            return run_command(argv, check=check, timeout=timeout)
        except DeviceUseError as exc:
            raise OhosUseError(str(exc)) from exc

    def devices(self) -> list[dict[str, str]]:
        result = self.hdc(["list", "targets", "-v"], device=False)
        devices: list[dict[str, str]] = []
        for line in result.stdout.splitlines():
            parts = line.split()
            if len(parts) >= 3 and parts[1] in {"TCP", "USB", "UART"}:
                devices.append(
                    {
                        "target": parts[0],
                        "transport": parts[1],
                        "state": parts[2],
                        "host": parts[3] if len(parts) > 3 else "",
                    }
                )
        return devices

    def ensure_device(self) -> str:
        if self.config.device:
            return self.config.device
        online = [item["target"] for item in self.devices() if item["state"] == "Connected"]
        if not online:
            raise OhosUseError("no connected HarmonyOS devices; start an emulator/device or pass --device")
        if len(online) > 1:
            raise OhosUseError(f"multiple connected HarmonyOS devices; pass --device explicitly: {', '.join(online)}")
        return online[0]

    def sysinfo(self) -> dict[str, object]:
        keys = {
            "model": "const.product.model",
            "api_version": "const.ohos.apiversion",
            "software_version": "const.product.software.version",
        }
        values: dict[str, object] = {"device": self.ensure_device()}
        for name, key in keys.items():
            values[name] = self.shell(f"param get {key}").stdout.strip()
        values["kernel"] = self.shell("uname -a").stdout.strip()
        return values

    def shell(self, command: str, *, timeout: float | None = 30) -> CommandResult:
        if not command.strip():
            raise OhosUseError("shell command must not be empty")
        return self.hdc(["shell", command], timeout=timeout)

    def screenshot(self, *, out: Path, prefix: str = "state") -> dict[str, Any]:
        out.mkdir(parents=True, exist_ok=True)
        local = out / f"{safe_prefix(prefix)}-{now_id()}.jpeg"
        remote = f"/data/local/tmp/ohos-use-{uuid.uuid4().hex}.jpeg"
        capture = self.shell(f"snapshot_display -f {remote}")
        self.hdc(["file", "recv", remote, str(local)])
        self.hdc(["shell", f"rm -f {remote}"], check=False)
        if not local.is_file() or local.stat().st_size == 0:
            raise OhosUseError(f"screenshot was not created: {local}; {capture.stdout.strip()} {capture.stderr.strip()}")
        return {"device": self.ensure_device(), "path": str(local), "bytes": local.stat().st_size}

    def dump_layout(self, *, out: Path, prefix: str = "state") -> dict[str, Any]:
        out.mkdir(parents=True, exist_ok=True)
        local = out / f"{safe_prefix(prefix)}-{now_id()}.json"
        remote = f"/data/local/tmp/ohos-use-{uuid.uuid4().hex}.json"
        self.shell(f"uitest dumpLayout -p {remote}")
        self.hdc(["file", "recv", remote, str(local)])
        self.hdc(["shell", f"rm -f {remote}"], check=False)
        if not local.is_file() or local.stat().st_size == 0:
            raise OhosUseError(f"layout dump was not created: {local}")
        return {"device": self.ensure_device(), "path": str(local), "bytes": local.stat().st_size}

    def state(self, *, out: Path, prefix: str = "state") -> dict[str, Any]:
        return {
            "screenshot": self.screenshot(out=out, prefix=prefix),
            "layout": self.dump_layout(out=out, prefix=prefix),
        }

    def tap(self, x: int, y: int) -> CommandResult:
        return self.shell(f"uitest uiInput click {x} {y}")

    def swipe(self, *, x1: int, y1: int, x2: int, y2: int, velocity: int = 600) -> CommandResult:
        if not 200 <= velocity <= 40000:
            raise OhosUseError("swipe velocity must be between 200 and 40000")
        return self.shell(f"uitest uiInput swipe {x1} {y1} {x2} {y2} {velocity}")

    def key(self, key_name: str) -> CommandResult:
        if not re.fullmatch(r"[A-Za-z0-9_]+", key_name):
            raise OhosUseError(f"unsupported key name: {key_name}")
        aliases = {"back": "Back", "home": "Home", "power": "Power"}
        key = aliases.get(key_name.lower(), key_name)
        return self.shell(f"uitest uiInput keyEvent {key}")

    def capture_hilog(
        self,
        *,
        out: Path,
        prefix: str = "state",
        duration_seconds: float = 10,
        filter_regex: str | None = None,
    ) -> dict[str, Any]:
        if duration_seconds <= 0:
            raise OhosUseError("hilog duration must be greater than zero")
        out.mkdir(parents=True, exist_ok=True)
        path = out / f"{safe_prefix(prefix)}-{now_id()}-hilog.txt"
        result = self.hdc(["hilog"], timeout=duration_seconds, check=False)
        path.write_text(result.stdout + result.stderr, encoding="utf-8", errors="replace")
        payload: dict[str, Any] = {
            "device": self.ensure_device(),
            "path": str(path),
            "bytes": path.stat().st_size,
            "returncode": result.returncode,
        }
        if filter_regex:
            regex = re.compile(filter_regex, re.IGNORECASE)
            filtered = "\n".join(line for line in path.read_text(encoding="utf-8", errors="replace").splitlines() if regex.search(line))
            filtered_path = out / f"{safe_prefix(prefix)}-{now_id()}-hilog-filtered.txt"
            filtered_path.write_text(filtered + ("\n" if filtered else ""), encoding="utf-8")
            payload["filtered_path"] = str(filtered_path)
            payload["filtered_lines"] = len(filtered.splitlines()) if filtered else 0
        return payload


def safe_prefix(value: str) -> str:
    return re.sub(r"[^A-Za-z0-9_.-]+", "_", value.strip() or "state")


def now_id() -> str:
    return datetime.now().strftime("%Y%m%d-%H%M%S")
