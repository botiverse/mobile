from __future__ import annotations

import importlib.util
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[1]
SCRIPT_PATH = REPO_ROOT / "scripts" / "ios_ipsw_cdn_compat.py"


def load_helper():
    spec = importlib.util.spec_from_file_location("ios_ipsw_cdn_compat", SCRIPT_PATH)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"unable to load {SCRIPT_PATH}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class IosIpswCdnCompatTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.helper = load_helper()

    def test_replacements_enable_ranged_download_and_stable_agent(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp)
            remote = source / "internal" / "download" / "remote.go"
            agent = source / "internal" / "utils" / "utils.go"
            remote.parent.mkdir(parents=True)
            agent.parent.mkdir(parents=True)
            remote.write_text(f"prefix\n{self.helper.REMOTE_OLD}\nsuffix\n")
            agent.write_text(
                f"import (\n{self.helper.AGENT_OLD})\n{self.helper.AGENT_RETURN_OLD}\n"
            )
            self.helper.apply_replacements(source, write=True)
            self.assertIn("DisableAcceptRangesHeaderCheck: true", remote.read_text())
            agent_text = agent.read_text()
            self.assertNotIn("math/rand", agent_text)
            self.assertIn("return userAgents[0]", agent_text)

    def test_changed_upstream_fails_without_writing(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp)
            remote = source / "internal" / "download" / "remote.go"
            agent = source / "internal" / "utils" / "utils.go"
            remote.parent.mkdir(parents=True)
            agent.parent.mkdir(parents=True)
            remote.write_text("upstream changed\n")
            agent.write_text("")
            with self.assertRaisesRegex(self.helper.CliError, "revalidate"):
                self.helper.apply_replacements(source, write=True)
            self.assertEqual(remote.read_text(), "upstream changed\n")


if __name__ == "__main__":
    unittest.main()
