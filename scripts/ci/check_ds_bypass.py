#!/usr/bin/env python3
"""Haptics and press feedback go through the design system (#proj-mobile:#539).

The design system owns what a tap feels and looks like: `RaftHaptics` is the app's one haptic
vocabulary (which kind, on which frame: raft-design foundations/haptics), and
`Modifier.raftClickable` / the DS components own the press (shape, colour, timing). Two ways
around them crept in (#537: a message sheet buzzed `TextHandleMove` on every item), so over the
production Kotlin outside compose/designsystem (every `compose/<module>/src/<set>/` whose source
set is not a test, vcase or fixture set):

- `performHapticFeedback(` and `LocalHapticFeedback` are not used. Play a kind through
  `rememberRaftHaptics()` (or `Modifier.raftClickable(haptic = …)`).
- A custom `indication = <something>` and `LocalIndication provides` are not used. Use
  `Modifier.raftClickable(shape = …, surface = …)` or a DS component; `indication = null`
  (a raw gesture that draws its own state, checked by check_raw_clickables.py) is fine.

ui-cmp's RaftCmpRoot provides the app's fallback indication (RaftPressIndication), by design.
Sites that predate this check are listed per file, with their count, in
scripts/ci/ds_bypass_baseline.txt. A file may not gain a site; when a migration removes one, the
count is lowered in the same change (`--write-baseline`), so the list is always the exact
remaining work.

Exit codes: 0 = clean; 1 = violations; 2 = usage error.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from check_raw_clickables import _strip, parse_baseline  # noqa: E402  (same directory)

REPO_ROOT = Path(__file__).resolve().parents[2]
COMPOSE = "compose"
EXCLUDED_MODULES = {"designsystem"}
# A source set whose name contains one of these is not production code.
NON_PRODUCTION_SETS = ("test", "Test", "vcase", "Vcase", "visualFixture", "Fixture")
BASELINE = "scripts/ci/ds_bypass_baseline.txt"
# Where a rule is the design, not a debt: path -> the rules it may use, and why.
PERMANENT = {
    "compose/ui-cmp/src/commonMain/kotlin/build/raft/app/cmp/RaftCmpRoot.kt": (
        {"LocalIndication provides"},
        "provides the app-wide fallback press (RaftPressIndication)",
    ),
}
RULES = [
    ("performHapticFeedback", re.compile(r"(?<![\w$])performHapticFeedback\s*\(")),
    ("LocalHapticFeedback", re.compile(r"(?<![\w$])LocalHapticFeedback(?![\w$])")),
    ("indication =", re.compile(r"(?<![\w$.])indication\s*=(?!=)\s*(?!null(?![\w$]))\S")),
    ("LocalIndication provides", re.compile(r"(?<![\w$])LocalIndication\s+provides(?![\w$])")),
]


def bypass_sites(text: str) -> list[tuple[int, str]]:
    """(1-based line, rule) for every design-system bypass in a Kotlin file."""
    lines = text.split("\n")
    sites: list[tuple[int, str]] = []
    for i, code in enumerate(_strip(lines)):
        stripped = code.lstrip()
        if stripped.startswith("import ") or stripped.startswith("package "):
            continue
        for name, pattern in RULES:
            if name == "indication =" and re.match(r"(val|var)\s", stripped):
                continue  # a local named `indication`, not an argument
            for _ in pattern.finditer(code):
                sites.append((i + 1, name))
    return sites


def production_files(root: Path) -> list[Path]:
    files: list[Path] = []
    compose = root / COMPOSE
    for module in sorted(p for p in compose.iterdir() if p.is_dir() and p.name not in EXCLUDED_MODULES):
        src = module / "src"
        if not src.is_dir():
            continue
        for source_set in sorted(p for p in src.iterdir() if p.is_dir()):
            if any(marker in source_set.name for marker in NON_PRODUCTION_SETS):
                continue
            files.extend(sorted(source_set.rglob("*.kt")))
    return files


def scan(root: Path) -> dict[str, list[tuple[int, str]]]:
    found: dict[str, list[tuple[int, str]]] = {}
    for path in production_files(root):
        rel = str(path.relative_to(root))
        sites = bypass_sites(path.read_text(encoding="utf-8"))
        allowed = PERMANENT.get(rel, (set(), ""))[0]
        sites = [s for s in sites if s[1] not in allowed]
        if sites:
            found[rel] = sites
    return found


def compare(found: dict[str, list[tuple[int, str]]], baseline: dict[str, int]) -> list[str]:
    problems: list[str] = []
    for rel, sites in found.items():
        allowed = baseline.get(rel, 0)
        if len(sites) > allowed:
            where = ", ".join(f"{rel}:{line} {rule}" for line, rule in sites)
            problems.append(
                f"{rel}: {len(sites)} design-system bypass(es), the baseline allows {allowed}. Play haptics through "
                f"rememberRaftHaptics() / raftClickable(haptic = …), and press feedback through "
                f"Modifier.raftClickable(shape, surface) or a DS component. Sites: {where}"
            )
        elif len(sites) < allowed:
            problems.append(f"{rel}: {len(sites)} bypass(es) left, the baseline still says {allowed}; lower it (--write-baseline)")
    for rel, allowed in baseline.items():
        if rel not in found and allowed:
            problems.append(f"{rel}: no bypasses left, the baseline still says {allowed}; drop it (--write-baseline)")
    return problems


def render_baseline(found: dict[str, list[tuple[int, str]]]) -> str:
    total = sum(len(s) for s in found.values())
    head = [
        "# Direct haptics (performHapticFeedback / LocalHapticFeedback) and custom indications outside",
        "# compose/designsystem that predate scripts/ci/check_ds_bypass.py (#proj-mobile:#539). `<count> <path>`.",
        "# Migrate them to RaftHaptics / Modifier.raftClickable / a DS component, then regenerate:",
        "# python3 scripts/ci/check_ds_bypass.py --write-baseline",
        f"# Total: {total} site(s) in {len(found)} file(s).",
    ]
    body = [f"{len(sites)} {rel}" for rel, sites in sorted(found.items())]
    return "\n".join(head + body) + "\n"


def self_test() -> None:
    assert bypass_sites("    val haptic = LocalHapticFeedback.current") == [(1, "LocalHapticFeedback")]
    assert bypass_sites("    haptic.performHapticFeedback(HapticFeedbackType.LongPress)") == [(1, "performHapticFeedback")]
    assert bypass_sites("    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)") == [(1, "performHapticFeedback")]
    assert bypass_sites("    CompositionLocalProvider(LocalHapticFeedback provides fake) {") == [(1, "LocalHapticFeedback")]
    assert bypass_sites("    .clickable(interactionSource = s, indication = ripple()) { }") == [(1, "indication =")]
    assert bypass_sites("        indication = LocalIndication.current,") == [(1, "indication =")]
    assert bypass_sites("    LocalIndication provides RaftPressIndication(wash),") == [(1, "LocalIndication provides")]
    assert bypass_sites("    .clickable(interactionSource = s, indication = null) { }") == [], "no indication"
    assert bypass_sites("        indication = null,") == [], "no indication, own line"
    assert bypass_sites("    val indication = remember { RaftPressIndication(wash) }") == [], "a local"
    assert bypass_sites("    if (indication == other) {}") == [], "a comparison"
    assert bypass_sites("    val h = rememberRaftHaptics()") == [], "the DS entry point"
    assert bypass_sites("import androidx.compose.ui.platform.LocalHapticFeedback") == [], "an import"
    assert bypass_sites("    // LocalHapticFeedback would bypass RaftHaptics") == [], "a comment"
    assert bypass_sites('    val s = "performHapticFeedback(x)"') == [], "a string"
    assert bypass_sites("    /**\n     * not `indication = ripple()`\n     */") == [], "a doc comment"
    found = {"a.kt": [(3, "LocalHapticFeedback"), (9, "performHapticFeedback")]}
    assert compare(found, {"a.kt": 2}) == []
    assert compare(found, {"a.kt": 1}), "a new site"
    assert compare(found, {"a.kt": 3}), "a stale count"
    assert compare(found, {}), "a file not on the list"
    assert compare({}, {"a.kt": 1}), "a migrated file still listed"
    assert parse_baseline(render_baseline(found)) == {"a.kt": 2}
    print("check_ds_bypass self-test: ok")


def main(argv: list[str]) -> int:
    if argv[1:] == ["--self-test"]:
        self_test()
        return 0
    found = scan(REPO_ROOT)
    if argv[1:] == ["--write-baseline"]:
        (REPO_ROOT / BASELINE).write_text(render_baseline(found))
        print(f"wrote {BASELINE}: {sum(len(s) for s in found.values())} site(s) in {len(found)} file(s)")
        return 0
    if argv[1:]:
        print("usage: check_ds_bypass.py [--self-test | --write-baseline]", file=sys.stderr)
        return 2
    baseline_path = REPO_ROOT / BASELINE
    baseline = parse_baseline(baseline_path.read_text()) if baseline_path.exists() else {}
    problems = compare(found, baseline)
    if problems:
        print("Haptics or press feedback around the design system (scripts/ci/check_ds_bypass.py):")
        for p in problems:
            print(f"  {p}")
        return 1
    total = sum(len(s) for s in found.values())
    print(f"design-system bypasses: no new sites; {total} listed in {BASELINE} across {len(found)} file(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
