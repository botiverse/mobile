#!/usr/bin/env python3
"""CI boundary guard for `:message-sync-core` (Unified Message Sync Engine RFC v9).

Enforces that `compose/message-sync-core/` stays 100% pure-common Kotlin (future `wasmJs`-ready)
with ZERO platform, UI, SQLDelight, MMKV, Ktor, `:core`, `:shared-data`, `:shared`, `:ui-cmp`,
or `:designsystem` dependencies or imports.

Usage:
  python3 scripts/ci/check_message_sync_core_boundary.py
  python3 scripts/ci/check_message_sync_core_boundary.py --self-test
"""

from __future__ import annotations

import argparse
import pathlib
import re
import sys
import tempfile

REPO_ROOT = pathlib.Path(__file__).resolve().parents[2]
MODULE_ROOT = REPO_ROOT / "compose" / "message-sync-core"

FORBIDDEN_BUILD_TOKENS = (
    'project(":shared-data")',
    'project(":shared")',
    'project(":core")',
    'project(":ui-cmp")',
    'project(":designsystem")',
    'project(":realtime-socket")',
    'project(":dictation-core")',
    'project(":web-container")',
    "sqldelight",
    "ktor",
    "mmkv",
    "cmp.",
    "compose.",
    "androidx",
    "robolectric",
)

FORBIDDEN_IMPORT_PREFIXES = (
    "android.",
    "androidx.",
    "platform.",
    "java.",
    "javax.",
    "app.cash.sqldelight.",
    "io.ktor.",
    "build.raft.app.",
    "build.raft.designsystem.",
    "com.tencent.mmkv.",
)

IMPORT_RE = re.compile(r"^\s*import\s+([A-Za-z0-9_.*]+)")
FQCN_RE = re.compile(
    r"\b(?:android|androidx|platform|java|javax|app\.cash\.sqldelight|io\.ktor|build\.raft\.app|build\.raft\.designsystem)\.[A-Za-z_]"
)


def strip_line_comments_and_block_comments(source: str) -> list[tuple[int, str]]:
    """Yields (1-based line number, code without comments) for scanning imports and FQCNs."""
    in_block = False
    out: list[tuple[int, str]] = []
    for idx, raw_line in enumerate(source.splitlines(), start=1):
        line = raw_line
        buf: list[str] = []
        i = 0
        n = len(line)
        while i < n:
            if in_block:
                end = line.find("*/", i)
                if end == -1:
                    i = n
                else:
                    in_block = False
                    i = end + 2
            else:
                if line.startswith("/*", i):
                    in_block = True
                    i += 2
                elif line.startswith("//", i):
                    break
                else:
                    buf.append(line[i])
                    i += 1
        out.append((idx, "".join(buf)))
    return out


def check_build_gradle(build_file: pathlib.Path) -> list[str]:
    violations: list[str] = []
    if not build_file.is_file():
        return [f"Missing module build file: {build_file}"]
    content = build_file.read_text(encoding="utf-8")
    for line_no, code in strip_line_comments_and_block_comments(content):
        lower = code.lower()
        for token in FORBIDDEN_BUILD_TOKENS:
            if token.lower() in lower:
                violations.append(
                    f"{build_file}:{line_no}: forbidden dependency/token '{token}' in :message-sync-core build.gradle.kts"
                )
    return violations


def check_common_main_sources(common_main_dir: pathlib.Path) -> list[str]:
    violations: list[str] = []
    if not common_main_dir.is_dir():
        return [f"Missing commonMain source directory: {common_main_dir}"]
    kt_files = sorted(common_main_dir.rglob("*.kt"))
    if not kt_files:
        return [f"No Kotlin source files found under {common_main_dir}"]
    for kt_file in kt_files:
        text = kt_file.read_text(encoding="utf-8")
        for line_no, code in strip_line_comments_and_block_comments(text):
            m = IMPORT_RE.match(code)
            if m:
                imported = m.group(1)
                for prefix in FORBIDDEN_IMPORT_PREFIXES:
                    if imported.startswith(prefix):
                        violations.append(
                            f"{kt_file}:{line_no}: forbidden platform/app import '{imported}' in :message-sync-core commonMain"
                        )
            elif FQCN_RE.search(code):
                violations.append(
                    f"{kt_file}:{line_no}: forbidden fully-qualified platform/app reference in :message-sync-core commonMain: {code.strip()}"
                )
    return violations


def check_module(module_root: pathlib.Path) -> list[str]:
    violations = []
    violations.extend(check_build_gradle(module_root / "build.gradle.kts"))
    violations.extend(check_common_main_sources(module_root / "src" / "commonMain"))
    return violations


def run_self_test() -> int:
    with tempfile.TemporaryDirectory() as tmp:
        root = pathlib.Path(tmp) / "message-sync-core"
        common_main = root / "src" / "commonMain" / "kotlin" / "build" / "raft" / "messagesync" / "core"
        common_main.mkdir(parents=True)

        # Clean module passes.
        (root / "build.gradle.kts").write_text(
            'plugins { kotlin("multiplatform") }\n'
            'kotlin { sourceSets { val commonMain by getting { dependencies { implementation(libs.kotlinx.serialization.json) } } } }\n',
            encoding="utf-8",
        )
        (common_main / "Clean.kt").write_text(
            "package build.raft.messagesync.core\n"
            "// Comment mentioning android.os.Build or build.raft.app.Foo is ignored.\n"
            "fun ok(): Int = 1\n",
            encoding="utf-8",
        )
        assert check_module(root) == [], f"Expected clean module to pass, got {check_module(root)}"

        # Forbidden import caught.
        (common_main / "BadImport.kt").write_text(
            "package build.raft.messagesync.core\nimport android.content.Context\nfun bad() = Unit\n",
            encoding="utf-8",
        )
        bad_import_violations = check_module(root)
        assert any("android.content.Context" in v for v in bad_import_violations), bad_import_violations
        (common_main / "BadImport.kt").unlink()

        # Forbidden build dependency caught.
        (root / "build.gradle.kts").write_text(
            'dependencies { api(project(":shared-data")) }\n',
            encoding="utf-8",
        )
        bad_dep_violations = check_module(root)
        assert any('project(":shared-data")' in v for v in bad_dep_violations), bad_dep_violations

    print("check_message_sync_core_boundary.py self-test OK")
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify :message-sync-core pure-common dependency boundary.")
    parser.add_argument("--self-test", action="store_true", help="Run internal unit self-tests.")
    args = parser.parse_args(argv)

    if args.self_test:
        return run_self_test()

    violations = check_module(MODULE_ROOT)
    if violations:
        print(":message-sync-core boundary violations found:", file=sys.stderr)
        for v in violations:
            print(f"  - {v}", file=sys.stderr)
        return 1
    print(":message-sync-core boundary check OK (0 platform/app dependencies or imports)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
