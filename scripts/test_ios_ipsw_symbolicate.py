from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
SCRIPT_PATH = REPO_ROOT / "scripts" / "ios_ipsw_symbolicate.py"


def load_helper():
    spec = importlib.util.spec_from_file_location("ios_ipsw_symbolicate", SCRIPT_PATH)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"unable to load {SCRIPT_PATH}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class IosIpswSymbolicateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.helper = load_helper()

    def test_remote_info_requires_exact_system_os_image(self) -> None:
        info = self.helper.parse_remote_info(
            "Version        = 27.2.1\n"
            "BuildVersion   = 24B91034\n"
            "FileSystem     = 141-28898-100.dmg.aea\n"
            "SystemOS       = 141-28400-104.dmg.aea\n"
            "AppOS          = 141-28395-112.dmg\n"
        )
        self.assertEqual(info["SystemOS"], "141-28400-104.dmg.aea")
        self.assertEqual(info["BuildVersion"], "24B91034")
        with self.assertRaisesRegex(self.helper.CliError, "SystemOS"):
            self.helper.parse_remote_info("Version = 27.2.1\nBuildVersion = 24B91034\n")

    def test_mount_point_and_apple_url_are_validated(self) -> None:
        mount = self.helper.parse_mount_point(
            "/dev/disk15s1\t41504653-0000-11AA-AA11-0030654\t/Volumes/RavePopB24B91034.V68SystemCryptex\n"
        )
        self.assertEqual(mount.name, "RavePopB24B91034.V68SystemCryptex")
        with self.assertRaisesRegex(self.helper.CliError, "official"):
            self.helper.require_apple_cdn_url("https://example.com/fake.ipsw")

    def test_symbolication_uses_preferred_base_and_checks_image(self) -> None:
        calls = []

        def fake_runner(argv, **_kwargs):
            calls.append([str(part) for part in argv])
            address = argv[4]
            return (
                "IMAGE\n-----\n"
                " > /System/Library/PrivateFrameworks/UIKitCore.framework/UIKitCore (__TEXT.__text)\n\n"
                f"{address}: -[UIKeyboardMenuView supplementalVisibleFramesInView:] + 284\n"
            )

        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "a2s.txt"
            records = self.helper.symbolicate(
                ipsw_bin=Path("/tmp/ipsw"),
                cache=Path("/tmp/dyld_shared_cache_arm64e_x1"),
                image="UIKitCore",
                preferred_base=0x1846D5000,
                offsets=[0xEA7584],
                frames=["2"],
                output=output,
                runner=fake_runner,
            )
            self.assertEqual(records[0]["unslid"], "0x18557c584")
            self.assertIn("#2 offset=0xea7584 unslid=0x18557c584", output.read_text())
        self.assertEqual(calls[0][1:4], ["dyld", "a2s", "/tmp/dyld_shared_cache_arm64e_x1"])
        self.assertEqual(calls[0][4], "0x18557c584")

    def test_symbolication_rejects_wrong_image_or_missing_symbol(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaisesRegex(self.helper.CliError, "did not resolve inside"):
                self.helper.symbolicate(
                    ipsw_bin=Path("/tmp/ipsw"),
                    cache=Path("/tmp/cache"),
                    image="UIKitCore",
                    preferred_base=0x1000,
                    offsets=[0x100],
                    frames=None,
                    output=Path(temp) / "a2s.txt",
                    runner=lambda *_args, **_kwargs: "/System/Library/Frameworks/Foundation.framework/Foundation\n0x1100: foo\n",
                )

    def test_uuid_mismatch_fails_closed(self) -> None:
        with self.assertRaisesRegex(self.helper.CliError, "UUID mismatch"):
            self.helper.verify_uuid("9EE8C19A-A370-3599-823B-34B84131AAD7", "235D7342-AB15-3396-9F74-3E48D69EDC51")


if __name__ == "__main__":
    unittest.main()
