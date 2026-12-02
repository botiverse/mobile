from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


DEFAULT_HDC = "/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony/toolchains/hdc"
DEFAULT_EMULATOR = "/Applications/DevEco-Studio.app/Contents/tools/emulator/Emulator"


@dataclass(frozen=True)
class OhosConfig:
    hdc: str
    emulator: str
    device: str | None = None

    @classmethod
    def from_defaults(
        cls,
        *,
        hdc: str | None = None,
        emulator: str | None = None,
        device: str | None = None,
    ) -> OhosConfig:
        return cls(
            hdc=hdc or os.environ.get("OHOS_HDC", DEFAULT_HDC),
            emulator=emulator or os.environ.get("OHOS_EMULATOR", DEFAULT_EMULATOR),
            device=device or os.environ.get("OHOS_DEVICE") or None,
        )

    def tool_status(self) -> dict[str, object]:
        return {
            "hdc": {"path": self.hdc, "exists": Path(self.hdc).is_file()},
            "emulator": {"path": self.emulator, "exists": Path(self.emulator).is_file()},
            "device": self.device,
        }
