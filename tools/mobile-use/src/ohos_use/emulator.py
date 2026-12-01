from __future__ import annotations

import json
from typing import Any

from device_use.runner import CommandResult, DeviceUseError, run_command

from .config import OhosConfig
from .hdc import OhosUseError


class OhosEmulator:
    def __init__(self, config: OhosConfig):
        self.config = config

    def run(self, args: list[str], *, timeout: float | None = None) -> CommandResult:
        try:
            return run_command([self.config.emulator, *args], timeout=timeout)
        except DeviceUseError as exc:
            raise OhosUseError(str(exc)) from exc

    def version(self) -> str:
        return self.run(["-version"], timeout=30).stdout.strip()

    def images(self, *, device_type: str = "Phone", downloaded: bool = True) -> list[dict[str, Any]]:
        args = ["-imageList", "-deviceType", device_type, "-downloaded", "true" if downloaded else "false"]
        return self._json_list(self.run(args, timeout=60).stdout, "emulator image list")

    def instances(self) -> list[dict[str, Any]]:
        return self._json_list(self.run(["-list", "-details"], timeout=60).stdout, "emulator instance list")

    def create(
        self,
        *,
        name: str,
        os_version: str,
        device_type: str = "Phone",
        memory: int = 4,
        hot_boot: bool = False,
    ) -> CommandResult:
        self._validate(name=name, os_version=os_version, memory=memory)
        return self.run(
            [
                "-create",
                name,
                "-deviceType",
                device_type,
                "-osVersion",
                os_version,
                "-memory",
                str(memory),
                "-hotBoot",
                "true" if hot_boot else "false",
            ],
            timeout=120,
        )

    def start(self, *, name: str, memory: int = 4) -> CommandResult:
        self._validate(name=name, memory=memory)
        return self.run(["-start", name, "-memory", str(memory)])

    def stop(self, *, name: str) -> CommandResult:
        if not name.strip():
            raise OhosUseError("emulator name must not be empty")
        return self.run(["-stop", name], timeout=60)

    def _validate(self, *, name: str, os_version: str = "HarmonyOS 6.1.1(24)", memory: int) -> None:
        if not name.strip():
            raise OhosUseError("emulator name must not be empty")
        if not os_version.strip():
            raise OhosUseError("HarmonyOS version must not be empty")
        if not 2 <= memory <= 32:
            raise OhosUseError("emulator memory must be between 2 and 32 GB")

    def _json_list(self, text: str, label: str) -> list[dict[str, Any]]:
        try:
            value = json.loads(text)
        except json.JSONDecodeError as exc:
            raise OhosUseError(f"unable to parse {label}: {exc}") from exc
        if not isinstance(value, list) or any(not isinstance(item, dict) for item in value):
            raise OhosUseError(f"unexpected {label} shape")
        return value
