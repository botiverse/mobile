from __future__ import annotations

import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from device_use.runner import CommandResult
from ohos_use.config import OhosConfig
from ohos_use.emulator import OhosEmulator
from ohos_use.hdc import OhosDevice, OhosUseError


class OhosDeviceTest(unittest.TestCase):
    def config(self, device: str | None = None) -> OhosConfig:
        return OhosConfig(hdc="/opt/hdc", emulator="/opt/Emulator", device=device)

    def result(self, argv, stdout: str = "") -> CommandResult:
        return CommandResult(argv=[str(value) for value in argv], returncode=0, stdout=stdout, stderr="")

    def test_devices_parses_targets_and_requires_one_online_device(self) -> None:
        output = "127.0.0.1:5555\tTCP\tConnected\tlocalhost\n192.0.2.1:5555\tTCP\tOffline\tremote\n"
        with patch("ohos_use.hdc.run_command", side_effect=lambda argv, **kwargs: self.result(argv, output)) as run:
            device = OhosDevice(self.config())
            self.assertEqual(device.ensure_device(), "127.0.0.1:5555")
            self.assertEqual(device.devices()[1]["state"], "Offline")
        self.assertEqual(run.call_args[0][0][:2], ["/opt/hdc", "list"])

    def test_multiple_online_devices_require_explicit_target(self) -> None:
        output = "127.0.0.1:5555 TCP Connected localhost\n127.0.0.1:5556 TCP Connected localhost\n"
        with patch("ohos_use.hdc.run_command", side_effect=lambda argv, **kwargs: self.result(argv, output)):
            with self.assertRaisesRegex(OhosUseError, "multiple connected"):
                OhosDevice(self.config()).ensure_device()
        self.assertEqual(OhosDevice(self.config("127.0.0.1:5556")).ensure_device(), "127.0.0.1:5556")

    def test_input_commands_use_device_pixels_and_explicit_target(self) -> None:
        calls: list[list[str]] = []

        def fake(argv, **kwargs):
            calls.append([str(value) for value in argv])
            return self.result(argv)

        with patch("ohos_use.hdc.run_command", side_effect=fake):
            device = OhosDevice(self.config("127.0.0.1:5555"))
            device.tap(180, 300)
            device.swipe(x1=600, y1=2400, x2=600, y2=800, velocity=1200)
            device.key("Home")
        self.assertEqual(calls[0][:4], ["/opt/hdc", "-t", "127.0.0.1:5555", "shell"])
        self.assertEqual(calls[0][4], "uitest uiInput click 180 300")
        self.assertEqual(calls[1][4], "uitest uiInput swipe 600 2400 600 800 1200")
        self.assertEqual(calls[2][4], "uitest uiInput keyEvent Home")

    def test_swipe_rejects_out_of_range_velocity(self) -> None:
        with self.assertRaisesRegex(OhosUseError, "velocity"):
            OhosDevice(self.config("target")).swipe(x1=1, y1=2, x2=3, y2=4, velocity=100)

    def test_state_writes_screenshot_and_layout(self) -> None:
        calls: list[list[str]] = []

        def fake(argv, **kwargs):
            argv = [str(value) for value in argv]
            calls.append(argv)
            if argv[-4:-2] == ["file", "recv"]:
                Path(argv[-1]).write_bytes(b"payload")
            return self.result(argv)

        with tempfile.TemporaryDirectory() as temp, patch("ohos_use.hdc.run_command", side_effect=fake):
            payload = OhosDevice(self.config("target")).state(out=Path(temp), prefix="qa")
            screenshot = Path(payload["screenshot"]["path"])
            layout = Path(payload["layout"]["path"])
            self.assertEqual(screenshot.suffix, ".jpeg")
            self.assertEqual(layout.suffix, ".json")
            self.assertEqual(screenshot.read_bytes(), b"payload")
            self.assertEqual(layout.read_bytes(), b"payload")
        self.assertTrue(any("snapshot_display" in " ".join(call) for call in calls))
        self.assertTrue(any("dumpLayout" in " ".join(call) for call in calls))


class OhosEmulatorTest(unittest.TestCase):
    def test_create_start_stop_commands(self) -> None:
        calls: list[list[str]] = []

        def fake(argv, **kwargs):
            calls.append([str(value) for value in argv])
            return CommandResult(argv=[str(value) for value in argv], returncode=0, stdout="", stderr="")

        config = OhosConfig(hdc="/opt/hdc", emulator="/opt/Emulator")
        with patch("ohos_use.emulator.run_command", side_effect=fake):
            emulator = OhosEmulator(config)
            emulator.create(name="Raft QA", os_version="HarmonyOS 6.1.1(24)", memory=2)
            emulator.start(name="Raft QA", memory=2)
            emulator.stop(name="Raft QA")
        self.assertEqual(
            calls[0],
            [
                "/opt/Emulator",
                "-create",
                "Raft QA",
                "-deviceType",
                "Phone",
                "-osVersion",
                "HarmonyOS 6.1.1(24)",
                "-memory",
                "2",
                "-hotBoot",
                "false",
            ],
        )
        self.assertEqual(calls[1], ["/opt/Emulator", "-start", "Raft QA", "-memory", "2"])
        self.assertEqual(calls[2], ["/opt/Emulator", "-stop", "Raft QA"])

    def test_images_parse_json_and_memory_validation(self) -> None:
        config = OhosConfig(hdc="/opt/hdc", emulator="/opt/Emulator")
        result = CommandResult(argv=["/opt/Emulator"], returncode=0, stdout='[{"osVersion":"HarmonyOS 6.1.1(24)"}]', stderr="")
        with patch("ohos_use.emulator.run_command", return_value=result):
            self.assertEqual(OhosEmulator(config).images()[0]["osVersion"], "HarmonyOS 6.1.1(24)")
        with self.assertRaisesRegex(OhosUseError, "memory"):
            OhosEmulator(config).start(name="Raft QA", memory=1)


if __name__ == "__main__":
    unittest.main()
