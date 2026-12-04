#!/usr/bin/env python3
"""A tappable element under 44dp takes taps up to 44dp round it (#proj-mobile:#547).

raft-ui gives every small control an overhanging `::after` so a finger reaches 44px (Apple's
44pt, Material's 48dp). In Compose the design system does it without changing layout:
`Modifier.raftClickable` widens by default (`raftTouchTarget`), DS buttons and controls widen
under 44dp, and `raftTouchTarget` / `raftTouchReachArea` widen anything else. A raw tap handler on
an element sized under 44dp gets none of that. So, over the production Kotlin of every
`compose/<module>/src/<set>/` (not test, vcase or fixture sets):

- A modifier chain that sizes an element under 44dp with a literal (`.size(28.dp)`,
  `.height(22.dp)`, `.width(30.dp)`, `requiredSize`, ...) and takes taps with `clickable`,
  `combinedClickable`, `selectable`, `toggleable`, `triStateToggleable` or `detectTapGestures`
  also widens: `raftTouchTarget(`, `raftTouchReachArea(` or `minimumInteractiveComponentSize(`.
  `raftClickable` widens by itself and never counts; `raftClickable(touchTargetOptOut = "...")`
  states its reason in the call.
- Otherwise the site says why not with `// touch-target: <reason>` on the same line or in the
  comment block right above it (a grid whose cells must not reach each other).
- The chain is the tap's line plus the `.`-continued lines round it; a size from a constant
  (`.size(RowActionSize)`) is not read, so this catches the literal cases, not all of them.
- Sites that predate this check are listed per file, with their count, in
  scripts/ci/touch_targets_baseline.txt (TODO #proj-mobile:#546 Batch 3: burn it down). A file may
  not gain a site; when a fix removes one, lower the count in the same change (`--write-baseline`).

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
# A source set whose name contains one of these is not production code.
NON_PRODUCTION_SETS = ("test", "Test", "vcase", "Vcase", "visualFixture", "Fixture")
BASELINE = "scripts/ci/touch_targets_baseline.txt"
MIN_DP = 44.0
MARKER = re.compile(r"//\s*touch-target:\s*\S")
TAP = re.compile(r"(?<![\w$])(clickable|combinedClickable|selectable|toggleable|triStateToggleable|detectTapGestures)\s*[({]")
WIDENS = re.compile(r"(?<![\w$])(raftTouchTarget|raftTouchReachArea|minimumInteractiveComponentSize)\s*\(")
SIZE = re.compile(
    r"\.(size|requiredSize|height|requiredHeight|width|requiredWidth)\(\s*"
    r"(?:(?:width|height|size)\s*=\s*)?([0-9]+(?:\.[0-9]+)?)\s*\.dp"
    r"(?:\s*,\s*(?:(?:width|height)\s*=\s*)?([0-9]+(?:\.[0-9]+)?)\s*\.dp)?"
)


def _marked(raw: list[str], i: int) -> bool:
    if MARKER.search(raw[i]):
        return True
    j = i - 1
    while j >= 0 and raw[j].strip().startswith("//"):
        if MARKER.search(raw[j]):
            return True
        j -= 1
    return False


def _then_owner(code: list[str], i: int, col: int) -> int | None:
    """The line of the `.then(` that encloses column [col] of line [i], if one does."""
    depth = 0
    line, c = i, col - 1
    while line >= 0:
        text = code[line]
        while c >= 0:
            ch = text[c]
            if ch in ")]}":
                depth += 1
            elif ch in "([{":
                if depth > 0:
                    depth -= 1
                elif ch == "(" and re.search(r"\.then\s*$", text[:c]):
                    return line
                # else: an enclosing `if (...) {` / `else {` / call; keep looking outwards.
            c -= 1
        line -= 1
        if line >= 0:
            c = len(code[line]) - 1
        if i - line > 12:
            return None
    return None


def _chain(code: list[str], i: int, col: int = 0) -> tuple[int, int]:
    """The lines of the modifier chain round line [i]: `.`-continued lines and the line they hang on,
    widened to the chain of an enclosing `.then(` (a tap added under a condition)."""
    owner = _then_owner(code, i, col)
    anchor = owner if owner is not None else i
    start = anchor
    while start > 0 and code[start].lstrip().startswith("."):
        start -= 1
    end = max(i, anchor)
    while end + 1 < len(code) and code[end + 1].lstrip().startswith("."):
        end += 1
    return start, end


def _smallest(text: str) -> float | None:
    sizes: list[float] = []
    for m in SIZE.finditer(text):
        sizes.append(float(m.group(2)))
        if m.group(3):
            sizes.append(float(m.group(3)))
    return min(sizes) if sizes else None


def small_tap_sites(text: str) -> list[tuple[int, str]]:
    """(1-based line, what) for every tap on an element sized under 44dp that does not widen."""
    raw = text.split("\n")
    code = _strip(raw)
    sites: list[tuple[int, str]] = []
    for i, line in enumerate(code):
        stripped = line.lstrip()
        if stripped.startswith("import ") or stripped.startswith("package "):
            continue
        tap = TAP.search(line)
        if not tap:
            continue
        start, end = _chain(code, i, tap.start())
        chain = "\n".join(code[start : end + 1])
        smallest = _smallest(chain)
        if smallest is None or smallest >= MIN_DP:
            continue
        if WIDENS.search(chain):
            continue
        if any(_marked(raw, k) for k in range(start, end + 1)):
            continue
        sites.append((i + 1, f"{tap.group(1)} on {smallest:g}dp"))
    return sites


def production_files(root: Path) -> list[Path]:
    files: list[Path] = []
    compose = root / COMPOSE
    for module in sorted(p for p in compose.iterdir() if p.is_dir()):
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
        sites = small_tap_sites(path.read_text(encoding="utf-8"))
        if sites:
            found[str(path.relative_to(root))] = sites
    return found


def compare(found: dict[str, list[tuple[int, str]]], baseline: dict[str, int]) -> list[str]:
    problems: list[str] = []
    for rel, sites in found.items():
        allowed = baseline.get(rel, 0)
        if len(sites) > allowed:
            where = ", ".join(f"{rel}:{line} {what}" for line, what in sites)
            problems.append(
                f"{rel}: {len(sites)} tap(s) on an element under 44dp that doesn't widen, the baseline allows "
                f"{allowed}. Use Modifier.raftClickable or a DS control, add Modifier.raftTouchTarget, or say why "
                f"with `// touch-target: <reason>`. Sites: {where}"
            )
        elif len(sites) < allowed:
            problems.append(f"{rel}: {len(sites)} small tap(s) left, the baseline still says {allowed}; lower it (--write-baseline)")
    for rel, allowed in baseline.items():
        if rel not in found and allowed:
            problems.append(f"{rel}: no small taps left, the baseline still says {allowed}; drop it (--write-baseline)")
    return problems


def render_baseline(found: dict[str, list[tuple[int, str]]]) -> str:
    total = sum(len(s) for s in found.values())
    head = [
        "# Taps on elements sized under 44dp without a touch-target widening, predating",
        "# scripts/ci/check_touch_targets.py (#proj-mobile:#547). `<count> <path>`.",
        "# TODO(#proj-mobile:#546 Batch 3): widen them (raftClickable / a DS control / raftTouchTarget) or",
        "# mark `// touch-target: <reason>`, then regenerate: python3 scripts/ci/check_touch_targets.py --write-baseline",
        f"# Total: {total} site(s) in {len(found)} file(s).",
    ]
    body = [f"{len(sites)} {rel}" for rel, sites in sorted(found.items())]
    return "\n".join(head + body) + "\n"


def self_test() -> None:
    assert small_tap_sites("    Box(Modifier.size(28.dp).clickable { go() })") == [(1, "clickable on 28dp")]
    chain = "    Box(\n        Modifier\n            .height(22.dp)\n            .clickable(onClick = go),\n    )"
    assert small_tap_sites(chain) == [(4, "clickable on 22dp")], small_tap_sites(chain)
    assert small_tap_sites("    Modifier.size(width = 60.dp, height = 30.dp).selectable(true) {}") == [(1, "selectable on 30dp")]
    assert small_tap_sites("    Modifier.size(28.dp).raftTouchTarget(true, s, go).clickable(s, null) { go() }") == [], "widened"
    widened = "        Modifier\n            .size(20.dp)\n            .raftTouchTarget(true, s, go)\n            .clickable(s, null, onClick = go)"
    assert small_tap_sites(widened) == [], "widened over lines"
    assert small_tap_sites("    Modifier.size(28.dp).raftClickable(onClick = go)") == [], "raftClickable widens itself"
    conditional = (
        "    Row(\n        modifier\n            .height(22.dp)\n            .then(\n                if (onClick != null) {\n"
        "                    Modifier.raftPointerHover(s).clickable(s, null, onClick = onClick)\n"
        "                } else {\n                    Modifier\n                },\n            )\n            .padding(4.dp),\n    )"
    )
    assert small_tap_sites(conditional) == [(6, "clickable on 22dp")], small_tap_sites(conditional)
    widened_conditional = conditional.replace(".height(22.dp)", ".height(22.dp)\n            .raftTouchTarget(true, s, go)")
    assert small_tap_sites(widened_conditional) == [], "widened before the condition"
    assert small_tap_sites("    Modifier.size(48.dp).clickable { go() }") == [], "big enough"
    assert small_tap_sites("    Modifier.fillMaxWidth().clickable { go() }") == [], "no literal size"
    assert small_tap_sites("    Modifier.size(28.dp).clickable { go() } // touch-target: grid cells must not reach each other") == []
    marked = "    // touch-target: a dense grid\n    Modifier.size(28.dp).clickable { go() }"
    assert small_tap_sites(marked) == [], "marked above"
    assert small_tap_sites("    // Modifier.size(28.dp).clickable { go() }") == [], "a comment"
    assert small_tap_sites('    val s = "Modifier.size(28.dp).clickable { }"') == [], "a string"
    assert small_tap_sites("import androidx.compose.foundation.clickable") == [], "an import"
    found = {"a.kt": [(3, "clickable on 28dp"), (9, "clickable on 22dp")]}
    assert compare(found, {"a.kt": 2}) == []
    assert compare(found, {"a.kt": 1}), "a new site"
    assert compare(found, {"a.kt": 3}), "a stale count"
    assert compare(found, {}), "a file not on the list"
    assert compare({}, {"a.kt": 1}), "a fixed file still listed"
    assert parse_baseline(render_baseline(found)) == {"a.kt": 2}
    print("check_touch_targets self-test: ok")


def main(argv: list[str]) -> int:
    if argv[1:] == ["--self-test"]:
        self_test()
        return 0
    found = scan(REPO_ROOT)
    if argv[1:] == ["--write-baseline"]:
        (REPO_ROOT / BASELINE).write_text(render_baseline(found))
        print(f"wrote {BASELINE}: {sum(len(s) for s in found.values())} site(s) in {len(found)} file(s)")
        return 0
    if argv[1:] == ["--list"]:
        for rel, sites in sorted(found.items()):
            for line, what in sites:
                print(f"{rel}:{line} {what}")
        return 0
    if argv[1:]:
        print("usage: check_touch_targets.py [--self-test | --write-baseline | --list]", file=sys.stderr)
        return 2
    baseline_path = REPO_ROOT / BASELINE
    baseline = parse_baseline(baseline_path.read_text()) if baseline_path.exists() else {}
    problems = compare(found, baseline)
    if problems:
        print("Taps on elements under 44dp (scripts/ci/check_touch_targets.py):")
        for p in problems:
            print(f"  {p}")
        return 1
    total = sum(len(s) for s in found.values())
    print(f"touch targets: no new small taps; {total} listed in {BASELINE} across {len(found)} file(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
