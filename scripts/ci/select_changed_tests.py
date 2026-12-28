#!/usr/bin/env python3
"""Select impacted Android unit test classes and Gradle modules for ordinary PRs.

Part of dm:@artin:#159 (PR CI round 3 + PR-scoped non-screenshot UI test selection):
on ordinary PRs (`android_unit_scope=jvm`), run the plain JVM unit test classes
impacted by the PR's changed files plus a curated always-run smoke set
(`scripts/ci/always_run_smoke_tests.txt`), AND up to MAX_SELECTED_ROBOLECTRIC_CLASSES
impacted non-screenshot behavioral Robolectric UI test classes (`:shared` and
`:androidApp`), while ALWAYS excluding Roborazzi / screenshot golden classes and
skipping untouched leaf/upstream module test tasks (`:core`, `:realtime-socket`,
`:ui-cmp`, `:web-container`).

Safety model:
- Screenshot golden tests (`*ScreenshotTest`, `RaftRobolectricScreenshot`,
  `captureRoboImage`, `VCaseDesktopTest`, `VCaseRunner`, plus subclasses) are NEVER
  included on ordinary PRs (enforced both here and by Gradle's `skipScreenshots` +
  `skipRobolectric` defense-in-depth).
- Prioritized Top-25 Cap (never-zero when Kotlin changes match Robolectric UI tests):
  1. Tier 1 (highest priority): directly added/modified non-screenshot Robolectric UI
     test classes in the PR diff.
  2. Tier 2 (remaining budget up to MAX_SELECTED_ROBOLECTRIC_CLASSES): affected
     non-screenshot Robolectric UI test classes from Kotlin source changes, ranked by
     proximity/affinity (direct symbol ref / direct filename stem / 1-hop test helper
     first, then hop-1 / hop-2 callers, preferring same-package, same-module, and
     higher hit counts, with deterministic alphabetical tie-break).
  If impacted non-screenshot Robolectric UI classes exceed MAX_SELECTED_ROBOLECTRIC_CLASSES,
  keep the prioritized top MAX_SELECTED_ROBOLECTRIC_CLASSES (`run_selected_robolectric=true`,
  reason `truncated-to-cap:...`) rather than dropping to 0.
- Plain JVM test selection fails closed to `mode=full` (all plain JVM unit tests across
  all modules) whenever diff metadata is unavailable, a production file is deleted,
  build/config/non-strings resource/schema/workflow files change, a hub file with broad
  fan-out changes, or selected `:shared` plain JVM tests exceed MAX_SHARED_RATIO of all
  `:shared` plain JVM test classes. Even in `mode=full`, whenever readable Kotlin changes
  exist in the PR diff, the same Tier 1 + Tier 2 prioritized top-25 non-screenshot
  Robolectric UI selection still runs alongside the full plain-JVM suite via
  `allowed-robolectric-classes.txt`; Robolectric is skipped completely only when 0
  non-screenshot Robolectric classes match (or diff metadata is unavailable).
- Post-merge `main`, `release-*`, nightly, merge-queue, `full-ci`, and `all`-tier PRs
  never consult this selector and always run the full suite.
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
from collections import defaultdict
from dataclasses import dataclass, field

# Maximum number of changed paths handled before failing closed to full suite.
MAX_CHANGED_PATHS = 200
# If selected :shared plain JVM test classes exceed this fraction of all :shared plain
# JVM test classes, running the full jvm suite avoids large filter lists for negligible savings.
MAX_SHARED_RATIO = 0.40
# Maximum total selected non-screenshot Robolectric UI classes (:shared + :androidApp)
# executed on an ordinary PR (`android_unit_scope=jvm`). Above this cap, keep the
# prioritized top N classes (Tier 1 direct test edits first, then closest Tier 2 hits)
# so PR latency stays bounded without ever dropping matched UI tests to 0.
MAX_SELECTED_ROBOLECTRIC_CLASSES = 25
# A directly changed production file referenced by more than this many prod files
# is a broad shared hub -> fail closed to full suite.
DIRECT_HUB_FANOUT = 120
# During hop-1/hop-2 expansion, avoid fanning out through every symbol of huge UI
# aggregator files (e.g. RaftHomeComponents.kt with 100+ composables).
HOP1_MAX_DECLS = 20
HOP2_MAX_DECLS = 10
HOP2_HUB_CAP = 15
# Maximum test-file fan-out when propagating 1 hop from a production-matched pure
# test-helper file (0 @Test classes, e.g. ActivityRowContractCaseDrivers.kt) to
# the test classes that call it. Avoids blowing up selection via broad shared fixtures.
PROD_HELPER_MAX_REFS = 30

KNOWN_MODULES = (
    "core",
    "realtime-socket",
    "dictation-core",
    "message-sync-core",
    "designsystem",
    "ui-cmp",
    "web-container",
    "shared-data",
    "shared",
    "androidApp",
    "desktopApp",
)

INDEXED_PROD_MODULES = (
    "core",
    "realtime-socket",
    "dictation-core",
    "message-sync-core",
    "designsystem",
    "ui-cmp",
    "shared-data",
    "shared",
    "androidApp",
)

TEST_ROOTS_BY_MODULE: dict[str, tuple[str, ...]] = {
    "shared": ("src/commonTest", "src/androidUnitTest"),
    "androidApp": ("src/test",),
}

PROD_SOURCE_SETS = (
    "commonMain",
    "androidMain",
    "jvmCommonMain",
    "visualFixturesOn",
    "visualFixturesOff",
    "main",
    "debug",
    "release",
    "alpha",
    "play",
    "direct",
    "preview",
)

# Platform-specific production source sets that are never compiled by Android JVM unit tests.
# Kept separate from PROD_SOURCE_SETS so index_repository() only indexes Android-visible code.
NON_ANDROID_PROD_SOURCE_SETS = (
    "iosMain",
    "nativeMain",
    "desktopMain",
    "jsMain",
)

TEST_SOURCE_SETS = (
    "commonTest",
    "androidUnitTest",
    "androidHostTest",
    "desktopTest",
    "test",
    "iosTest",
    "androidTest",
    "androidInstrumentedTest",
    "connectedTest",
    "desktopVcase",
)

BENIGN_PATH_PREFIXES = (
    "change-logs/",
    "docs/",
    ".github/ISSUE_TEMPLATE/",
    "compose/iosApp/",
)

# Resource-catalog & copy verification tests executed whenever strings.xml changes.
STRINGS_XML_TESTS = (
    "build.raft.app.ComposeResourcesCatalogParityTest",
    "build.raft.app.WorkspaceTerminologyResourceTest",
    "build.raft.app.ExternalChannelCopyCatalogTest",
    "build.raft.app.AgentTypingCatalogTest",
    "build.raft.app.AgentActivityLocalizedCopyTest",
    "build.raft.app.RaftPluralsTest",
)

# Short or overly generic Kotlin identifiers excluded from symbol propagation.
GENERIC_SYMBOLS = frozenset({
    "Action", "Adapter", "Args", "Badge", "Base", "Body", "Bridge", "Builder",
    "Button", "Cache", "Callback", "Card", "Cell", "Check", "Chip", "Client",
    "Codec", "Color", "Colors", "Column", "Companion", "Config", "Container",
    "Content", "Context", "Contract", "Controller", "Converter", "Count", "Data",
    "Default", "Defaults", "Delegate", "Detail", "Details", "Dialog", "Draft",
    "Effect", "Empty", "Entry", "Error", "Event", "Events", "Factory", "Failure",
    "Field", "File", "Filter", "Flags", "Footer", "Format", "Frame", "Gate",
    "Group", "Guard", "Handler", "Header", "Helper", "Helpers", "Host", "Icon",
    "Icons", "Index", "Info", "Input", "Intent", "Item", "Items", "Kind", "Label",
    "Layout", "Level", "Limit", "Limits", "Line", "Link", "Links", "List",
    "Loader", "Loading", "Logger", "Main", "Mapper", "Menu", "Message", "Meta",
    "Metrics", "Mock", "Mode", "Model", "Models", "Modifier", "Name", "Node",
    "None", "Notice", "Option", "Options", "Order", "Other", "Output", "Owner",
    "Page", "Panel", "Params", "Parser", "Patch", "Path", "Payload", "Phase",
    "Picker", "Plan", "Policy", "Popup", "Preview", "Props", "Provider", "Query",
    "Queue", "Range", "Reader", "Record", "Reducer", "Registry", "Relay", "Reply",
    "Report", "Request", "Reset", "Resolver", "Resource", "Response", "Result",
    "Retry", "Role", "Root", "Route", "Router", "Rule", "Rules", "Runner", "Fake",
    "Sample", "Scale", "Schema", "Scope", "Screen", "Section", "Seed", "Selector",
    "Sender", "Server", "Service", "Session", "Settings", "Shape", "Sheet", "Shell",
    "Signal", "Size", "Slot", "Snapshot", "Sort", "Source", "Spec", "Stage",
    "State", "States", "Stats", "Status", "Step", "Steps", "Store", "Stream",
    "String", "Strings", "Stub", "Style", "Styles", "Summary", "Surface", "Sync",
    "Table", "Tabs", "Target", "Task", "Tasks", "Test", "Tests", "Text", "Theme",
    "Thread", "Tier", "Time", "Timer", "Title", "Toast",
    "Toolbar", "Tooltip", "Trace", "Track", "Trigger", "Type", "Types", "UiState",
    "Unknown", "Update", "Upload", "Utils", "Validator", "Value", "Values",
    "Version", "View", "ViewModel", "Window", "Worker", "Wrapper", "Writer",
    "build", "check", "clear", "close", "copy", "create", "decode", "default",
    "delete", "empty", "encode", "equals", "fetch", "filter", "find", "format",
    "from", "hashCode", "init", "invoke", "isEmpty", "load", "main", "make",
    "merge", "next", "open", "parse", "read", "render", "reset", "resolve",
    "save", "send", "show", "size", "start", "stop", "test", "toString", "update",
    "validate", "write",
})

SOCKETIO_INTEROP_TEST = "build.raft.app.SocketIoRealtimeClientInteropTest"

PACKAGE_RE = re.compile(r"^\s*package\s+([\w.]+)", re.M)
IMPORT_RE = re.compile(r"^\s*import\s+([\w.]+(?:\.\*)?)", re.M)
TOP_TYPE_RE = re.compile(
    r"^(?!private\b)(?:(?:public|internal|protected|open|abstract|sealed|data|enum|"
    r"annotation|value|expect|actual|inline|fun)\s+)*"
    r"(?:class|interface|object|typealias)\s+([A-Za-z_]\w*)",
    re.M,
)
TOP_FN_VAL_RE = re.compile(
    r"^(?!private\b)(?:(?:public|internal|protected|open|abstract|expect|actual|"
    r"inline|suspend|const|tailrec|operator|infix)\s+)*"
    r"(?:fun|val|var)\s+(?:<[^>]+>\s+)?(?:[A-Z]\w*(?:<[^>]+>)?\??\.)?([A-Za-z_]\w*)",
    re.M,
)
TEST_CLASS_DECL_RE = re.compile(
    r"^(?:(?:@[\w.]+(?:\([^)\n]*\))?\s+)*)"
    r"(?:(?:public|internal|open|abstract|final)\s+)*"
    r"class\s+([A-Za-z_]\w*)\b",
    re.M,
)
WORD_RE = re.compile(r"\b[A-Za-z_][A-Za-z0-9_]{3,}\b")
LINE_COMMENT_RE = re.compile(r"//[^\n]*")
BLOCK_COMMENT_RE = re.compile(r"/\*.*?\*/", re.S)
PROJECT_DEP_RE = re.compile(r'project\(\s*":([A-Za-z0-9_-]+)"\s*\)')
ROBOLECTRIC_MARKER_RE = re.compile(r"\b(?:RobolectricTestRunner|ParameterizedRobolectricTestRunner|AndroidJUnit4)\b")
SCREENSHOT_MARKER_RE = re.compile(r"\b(?:RaftRobolectricScreenshot|captureRoboImage|VCaseDesktopTest|VCaseRunner)\b")

# Gradle-parity classification regexes (mirror compose/build.gradle.kts `raftCodeOnly`,
# `raftRobolectricTestClasses`, and `raftScreenshotTestClasses` 1-to-1).
GRADLE_ANNOTATIONS = r"(?:@[\w.]+(?:\([^)\n]*\))?[ \t]+)*"
GRADLE_MODIFIERS = (
    r"(?:(?:public|internal|private|protected|open|abstract|final|sealed|data|"
    r"enum|annotation|value|inner|expect|actual)[ \t]+)*"
)
GRADLE_RUN_WITH_RE = re.compile(
    rf"^{GRADLE_ANNOTATIONS}@(?:org\.junit\.runner\.)?RunWith\s*\(([^)]*)\)",
    re.M,
)
GRADLE_DECL_RE = re.compile(
    rf"^{GRADLE_ANNOTATIONS}{GRADLE_MODIFIERS}(?:class|interface|object)[ \t]+(\w+)",
    re.M,
)
GRADLE_PARENS_RE = re.compile(r"\((?:[^()]|\([^()]*\))*\)")
GRADLE_WORD_RE = re.compile(r"\w+")
CODE_STRIP_NO_BLOCK_RE = re.compile(
    r'//[^\n]*|"""[\s\S]*?(?:"""|$)|"(?:\\.|[^"\\\n])*"?|\'(?:\\.|[^\'\\\n])*\'?|`(?:\\.|[^`\\\n])*`?'
)


def strip_comments(text: str) -> str:
    text = BLOCK_COMMENT_RE.sub(" ", text)
    text = LINE_COMMENT_RE.sub("", text)
    return text


def _strip_literal_match(match: re.Match[str]) -> str:
    tok = match.group(0)
    if tok.startswith("//"):
        return ""
    if tok.startswith('"""'):
        return '""'
    first = tok[0]
    return first + first


def strip_comments_and_literals(source: str) -> str:
    """Mirror compose/build.gradle.kts `raftCodeOnly`: strip comments (including nested Kotlin
    block comments, preserving newlines) and empty string, char, and backtick literals.
    """
    if "/*" not in source:
        return CODE_STRIP_NO_BLOCK_RE.sub(_strip_literal_match, source)
    out: list[str] = []
    i = 0
    n = len(source)
    while i < n:
        c = source[i]
        if source.startswith("//", i):
            nl = source.find("\n", i + 2)
            i = n if nl < 0 else nl
        elif source.startswith("/*", i):
            depth = 0
            while i < n:
                if source.startswith("/*", i):
                    depth += 1
                    i += 2
                elif source.startswith("*/", i):
                    depth -= 1
                    i += 2
                    if depth == 0:
                        break
                else:
                    if source[i] == "\n":
                        out.append("\n")
                    i += 1
        elif source.startswith('"""', i):
            end = source.find('"""', i + 3)
            i = n if end < 0 else end + 3
            out.append('""')
        elif c in ('"', "'", "`"):
            j = i + 1
            while j < n and source[j] != c and source[j] != "\n":
                j += 2 if source[j] == "\\" else 1
            i = j + 1 if j < n and source[j] == c else j
            out.append(c)
            out.append(c)
        else:
            out.append(c)
            i += 1
    return "".join(out)


def classify_module_test_classes(
    code_only_sources: list[str],
) -> tuple[set[str], set[str]]:
    """Return `(robolectric_fqcns, screenshot_fqcns)` matching compose/build.gradle.kts
    `raftRobolectricTestClasses` and `raftScreenshotTestClasses`.
    """
    declared: list[tuple[str, str, str | None, set[str], str]] = []
    for code in code_only_sources:
        pkg_m = PACKAGE_RE.search(code)
        pkg = pkg_m.group(1) if pkg_m else None
        run_withs = list(GRADLE_RUN_WITH_RE.finditer(code))
        classes = list(GRADLE_DECL_RE.finditer(code))
        region_start = 0
        for idx, match in enumerate(classes):
            name = match.group(1)
            header_start = match.end()
            nxt = classes[idx + 1].start() if idx + 1 < len(classes) else len(code)
            brace = code.find("{", header_start)
            header_end = nxt if brace < 0 or brace > nxt else brace
            header = GRADLE_PARENS_RE.sub(" ", code[header_start:header_end])
            run_with: str | None = None
            for rw_match in run_withs:
                if region_start <= rw_match.start() <= match.start():
                    run_with = rw_match.group(1)
            fqcn = f"{pkg}.{name}" if pkg else name
            declared.append(
                (
                    fqcn,
                    name,
                    run_with,
                    set(GRADLE_WORD_RE.findall(header)),
                    code[match.start():nxt],
                )
            )
            region_start = header_start

    robo_bases = {"RobolectricTestRunner", "ParameterizedRobolectricTestRunner", "AndroidJUnit4"}
    robolectric: set[str] = set()
    while True:
        before = len(robolectric)
        for fqcn, name, run_with, supertypes, _ in declared:
            if fqcn in robolectric:
                continue
            runner = run_with is not None and any(
                w in robo_bases for w in GRADLE_WORD_RE.findall(run_with)
            )
            if runner or (supertypes & robo_bases):
                robolectric.add(fqcn)
                robo_bases.add(name)
        if len(robolectric) == before:
            break

    screenshot_bases = {"VCaseDesktopTest", "VCaseRunner"}
    screenshot_helpers = {"RaftRobolectricScreenshot", "captureRoboImage"}
    screenshots: set[str] = set()
    while True:
        before = len(screenshots)
        for fqcn, name, run_with, supertypes, body in declared:
            if fqcn in screenshots or name in screenshot_helpers:
                continue
            runner = run_with is not None and any(
                w in screenshot_bases for w in GRADLE_WORD_RE.findall(run_with)
            )
            supertype = bool(supertypes & screenshot_bases)
            calls_helper = bool(set(GRADLE_WORD_RE.findall(body)) & screenshot_helpers)
            if runner or supertype or calls_helper or name.endswith("ScreenshotTest"):
                screenshots.add(fqcn)
                screenshot_bases.add(name)
        if len(screenshots) == before:
            break

    return robolectric, screenshots


def parse_module_deps(repo_root: pathlib.Path) -> tuple[dict[str, set[str]], dict[str, set[str]]]:
    """Parse compose/*/build.gradle.kts to build direct deps and reverse transitive dependents."""
    deps: dict[str, set[str]] = {m: set() for m in KNOWN_MODULES}
    compose_dir = repo_root / "compose"
    for mod in KNOWN_MODULES:
        gradle_file = compose_dir / mod / "build.gradle.kts"
        if not gradle_file.is_file():
            continue
        code = strip_comments(gradle_file.read_text(encoding="utf-8", errors="ignore"))
        for match in PROJECT_DEP_RE.finditer(code):
            dep = match.group(1)
            if dep in deps and dep != mod:
                deps[mod].add(dep)

    # Reverse adjacency
    rev_direct: dict[str, set[str]] = {m: set() for m in KNOWN_MODULES}
    for mod, mod_deps in deps.items():
        for dep in mod_deps:
            rev_direct[dep].add(mod)

    # Transitive reverse dependents
    rev_trans: dict[str, set[str]] = {}
    for mod in KNOWN_MODULES:
        seen: set[str] = set()
        stack = list(rev_direct[mod])
        while stack:
            cur = stack.pop()
            if cur in seen:
                continue
            seen.add(cur)
            stack.extend(rev_direct[cur])
        rev_trans[mod] = seen
    return deps, rev_trans


@dataclass
class IndexedFile:
    file_id: int
    rel_path: str
    module: str
    is_test: bool
    package: str
    exact_imports: dict[str, str]  # symbol -> package
    wildcard_imports: set[str]
    declared_symbols: set[str]
    stem_symbol: str | None
    words: set[str]
    test_classes: list[str] = field(default_factory=list)
    raw_has_pkg_ref_cache: str = ""
    code_only: str = ""


def is_benign_path(path: str) -> bool:
    if path.startswith(BENIGN_PATH_PREFIXES):
        return True
    if path.endswith(".md") and "/" not in path:
        return True
    if path in (".gitignore", "LICENSE", "compose/shared/objc-entry-points.txt"):
        return True
    # Screenshot goldens do not affect plain JVM unit tests (Roborazzi is off on jvm tier).
    if path.endswith(".png") and "/screenshots/" in path:
        return True
    return False


def is_strings_xml_resource(path: str) -> bool:
    return (
        path.startswith("compose/shared-data/src/commonMain/composeResources/values")
        and path.endswith("/strings.xml")
    )


def classify_source_path(path: str) -> tuple[str, str, bool] | None:
    """Return (module, source_set, is_test) if path is a Kotlin/Java file in a module src dir."""
    parts = path.split("/")
    if len(parts) < 5 or parts[0] != "compose" or parts[2] != "src":
        return None
    mod = parts[1]
    src_set = parts[3]
    if mod not in KNOWN_MODULES:
        return None
    if not (path.endswith(".kt") or path.endswith(".java")):
        return None
    # Non-code resources / sqldelight under src/ are handled as global fail-closed.
    if len(parts) >= 5 and parts[4] not in ("kotlin", "java"):
        return None
    if src_set in PROD_SOURCE_SETS or src_set in NON_ANDROID_PROD_SOURCE_SETS:
        return (mod, src_set, False)
    if src_set in TEST_SOURCE_SETS:
        return (mod, src_set, True)
    return None


def parse_smoke_tests(repo_root: pathlib.Path, smoke_file: pathlib.Path | None = None) -> dict[str, list[str]]:
    path = smoke_file or (repo_root / "scripts/ci/always_run_smoke_tests.txt")
    result: dict[str, list[str]] = defaultdict(list)
    if not path.is_file():
        return result
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        if not line.startswith(":") or line.count(":") < 2:
            raise ValueError(f"Invalid smoke test line (expected :module:fqcn): {line!r}")
        _, mod, fqcn = line.split(":", 2)
        result[mod].append(fqcn)
    return result


def index_repository(repo_root: pathlib.Path) -> tuple[list[IndexedFile], dict[str, int], dict[str, list[int]], dict[str, int]]:
    files: list[IndexedFile] = []
    by_rel: dict[str, int] = {}
    word_to_files: dict[str, list[int]] = defaultdict(list)
    decl_counts: dict[str, int] = defaultdict(int)

    def add_file(path: pathlib.Path, mod: str, is_test: bool) -> None:
        rel = path.relative_to(repo_root).as_posix()
        if rel in by_rel:
            return
        raw = path.read_text(encoding="utf-8", errors="ignore")
        code = strip_comments(raw)
        pkg_m = PACKAGE_RE.search(code)
        pkg = pkg_m.group(1) if pkg_m else ""

        exact_imports: dict[str, str] = {}
        wildcard_imports: set[str] = set()
        for imp_m in IMPORT_RE.finditer(code):
            imp = imp_m.group(1)
            if imp.endswith(".*"):
                wildcard_imports.add(imp[:-2])
            elif "." in imp:
                imp_pkg, imp_sym = imp.rsplit(".", 1)
                exact_imports[imp_sym] = imp_pkg

        declared: set[str] = set()
        for m in TOP_TYPE_RE.finditer(code):
            sym = m.group(1)
            if len(sym) >= 4 and sym not in GENERIC_SYMBOLS:
                declared.add(sym)
        for m in TOP_FN_VAL_RE.finditer(code):
            sym = m.group(1)
            if len(sym) >= 4 and sym not in GENERIC_SYMBOLS:
                declared.add(sym)

        stem = path.stem
        # Strip common platform suffixes like Foo.android / Foo.ios
        if "." in stem:
            stem = stem.split(".", 1)[0]
        stem_sym = stem if len(stem) >= 6 and stem not in GENERIC_SYMBOLS else None

        words = set(WORD_RE.findall(code))

        test_classes: list[str] = []
        code_only = ""
        if is_test:
            code_only = strip_comments_and_literals(raw)
            has_test_annot = "@Test" in code or "@org.junit.Test" in code or "@kotlin.test.Test" in code
            for m in TEST_CLASS_DECL_RE.finditer(code):
                cls_name = m.group(1)
                if has_test_annot or cls_name.endswith("Test") or cls_name.endswith("Tests"):
                    fqcn = f"{pkg}.{cls_name}" if pkg else cls_name
                    test_classes.append(fqcn)

        fid = len(files)
        entry = IndexedFile(
            file_id=fid,
            rel_path=rel,
            module=mod,
            is_test=is_test,
            package=pkg,
            exact_imports=exact_imports,
            wildcard_imports=wildcard_imports,
            declared_symbols=declared,
            stem_symbol=stem_sym,
            words=words,
            test_classes=test_classes,
            raw_has_pkg_ref_cache=code,
            code_only=code_only,
        )
        files.append(entry)
        by_rel[rel] = fid
        for sym in declared:
            decl_counts[sym] += 1

    compose_dir = repo_root / "compose"
    for mod in INDEXED_PROD_MODULES:
        src_dir = compose_dir / mod / "src"
        if not src_dir.is_dir():
            continue
        for src_set in PROD_SOURCE_SETS:
            for lang in ("kotlin", "java"):
                root = src_dir / src_set / lang
                if not root.is_dir():
                    continue
                for p in sorted(root.rglob("*")):
                    if p.is_file() and p.suffix in (".kt", ".java"):
                        add_file(p, mod, is_test=False)

    for mod, test_roots in TEST_ROOTS_BY_MODULE.items():
        mod_dir = compose_dir / mod
        for rel_root in test_roots:
            root = mod_dir / rel_root
            if not root.is_dir():
                continue
            for p in sorted(root.rglob("*")):
                if p.is_file() and p.suffix in (".kt", ".java"):
                    add_file(p, mod, is_test=True)

    # Index only words that appear as declared symbols anywhere (keeps index small & fast).
    all_declared = set(decl_counts.keys())
    for entry in files:
        for w in entry.words & all_declared:
            word_to_files[w].append(entry.file_id)

    return files, by_rel, word_to_files, decl_counts


def can_reference(
    consumer: IndexedFile,
    producer: IndexedFile,
    sym: str,
    decl_counts: dict[str, int],
) -> bool:
    if consumer.file_id == producer.file_id:
        return False
    if consumer.package == producer.package:
        return True
    if producer.package in consumer.wildcard_imports:
        return True
    if consumer.exact_imports.get(sym) == producer.package:
        return True
    # Fully qualified reference in code (e.g. build.raft.app.foo.Bar)
    if producer.package and f"{producer.package}.{sym}" in consumer.raw_has_pkg_ref_cache:
        return True
    # Unique CamelCase symbol declared in only 1 file across the indexed repo
    # (handles Kotlin companion/nested or import-alias patterns cleanly).
    if sym[0].isupper() and decl_counts.get(sym, 0) == 1:
        return True
    return False


def parse_changed_status_lines(lines: list[str]) -> list[tuple[str, str]]:
    """Parse `git diff --name-status --no-renames` lines into (status, path) tuples."""
    parsed: list[tuple[str, str]] = []
    for raw in lines:
        line = raw.strip()
        if not line:
            continue
        if line == "__CI_CHANGED_PATHS_UNKNOWN__":
            parsed.append(("?", line))
            continue
        parts = line.split("\t")
        if len(parts) >= 2:
            status = parts[0].strip()
            path = parts[-1].strip()
            parsed.append((status, path))
        else:
            # Plain path fallback (treat as M)
            parsed.append(("M", line))
    return parsed


def select_tests(
    repo_root: pathlib.Path,
    changed_entries: list[tuple[str, str]],
    smoke_file: pathlib.Path | None = None,
    max_robolectric_classes: int = MAX_SELECTED_ROBOLECTRIC_CLASSES,
) -> dict:
    if max_robolectric_classes < 0:
        raise ValueError(f"max_robolectric_classes must be >= 0, got {max_robolectric_classes}")

    def full_result(
        reason: str,
        *,
        run_selected_robolectric: bool = False,
        robolectric_reason: str = "none-selected",
        included_robolectric: dict[str, set[str]] | None = None,
        skipped_robolectric: dict[str, set[str]] | None = None,
        skipped_screenshots: dict[str, set[str]] | None = None,
        stats: dict | None = None,
    ) -> dict:
        inc_robo = included_robolectric or {"shared": set(), "androidApp": set()}
        skip_robo = skipped_robolectric or {"shared": set(), "androidApp": set()}
        skip_scr = skipped_screenshots or {"shared": set(), "androidApp": set()}
        return {
            "mode": "full",
            "reason": reason,
            "run_core_tests": True,
            "run_realtime_socket_tests": True,
            "run_dictation_core_tests": True,
            "run_message_sync_core_tests": True,
            "run_ui_cmp_tests": True,
            "run_web_container_tests": True,
            "run_shared_tests": True,
            "run_android_app_tests": True,
            "need_socketio_server": True,
            "run_selected_robolectric": run_selected_robolectric,
            "robolectric_reason": robolectric_reason,
            "selected_classes": {"shared": [], "androidApp": []},
            "selected_jvm_classes": {"shared": [], "androidApp": []},
            "selected_robolectric_classes": {
                "shared": sorted(inc_robo["shared"]),
                "androidApp": sorted(inc_robo["androidApp"]),
            },
            "skipped_robolectric_classes": {
                "shared": sorted(skip_robo["shared"]),
                "androidApp": sorted(skip_robo["androidApp"]),
            },
            "skipped_screenshot_classes": {
                "shared": sorted(skip_scr["shared"]),
                "androidApp": sorted(skip_scr["androidApp"]),
            },
            "stats": stats if stats is not None else {},
        }

    if not changed_entries:
        return full_result("empty-changed-list", robolectric_reason="no-diff-available")

    full_mode_reason: str | None = None
    if len(changed_entries) > MAX_CHANGED_PATHS:
        full_mode_reason = f"too-many-changed-files:{len(changed_entries)}"

    prod_touched_modules: set[str] = set()
    test_touched_modules: set[str] = set()
    changed_prod_paths: list[str] = []
    changed_test_paths: list[str] = []
    touched_strings_xml = False

    for status, path in changed_entries:
        if path == "__CI_CHANGED_PATHS_UNKNOWN__":
            return full_result("changed-paths-unknown", robolectric_reason="no-diff-available")
        if is_benign_path(path):
            continue
        if is_strings_xml_resource(path):
            if status.startswith("D"):
                full_mode_reason = full_mode_reason or f"deleted-strings-resource:{path}"
                continue
            touched_strings_xml = True
            prod_touched_modules.add("shared-data")
            continue
        classified = classify_source_path(path)
        if classified is None:
            full_mode_reason = full_mode_reason or f"non-source-or-global-path:{path}"
            continue
        mod, src_set, is_test = classified
        # Non-Android / instrumented-only source sets do not affect Android JVM tests.
        # Exceptions: `:web-container:desktopTest` runs inside the Android CI job gated on
        # `run_web_container_tests`, so desktop changes inside `:web-container` trigger only
        # `:web-container` tests without fanning out into Android dependents.
        if mod == "desktopApp":
            continue
        if src_set in ("iosMain", "nativeMain", "jsMain", "iosTest", "androidTest", "androidInstrumentedTest", "connectedTest"):
            continue
        if src_set in ("desktopMain", "desktopTest", "desktopVcase"):
            if mod == "web-container":
                test_touched_modules.add("web-container")
            continue
        if not is_test:
            if status.startswith("D"):
                full_mode_reason = full_mode_reason or f"deleted-production-source:{path}"
                continue
            prod_touched_modules.add(mod)
            changed_prod_paths.append(path)
        else:
            test_touched_modules.add(mod)
            if not status.startswith("D"):
                changed_test_paths.append(path)

    # All changed files were benign or non-Android (e.g., docs/iOS/desktopMain) -> fail closed
    # to full JVM suite if the Android job somehow ran with zero recognized Android changes.
    if not prod_touched_modules and not test_touched_modules:
        return full_result(full_mode_reason or "no-android-source-changes", robolectric_reason="none-selected")

    # Fast path: full JVM mode triggered and no surviving Android Kotlin/Java files changed ->
    # 0 Robolectric candidates without needing a full repository index.
    if full_mode_reason is not None and not changed_prod_paths and not changed_test_paths:
        return full_result(full_mode_reason, robolectric_reason="none-selected")

    _, rev_trans = parse_module_deps(repo_root)

    impacted_modules = set(prod_touched_modules) | set(test_touched_modules)
    for mod in prod_touched_modules:
        impacted_modules.update(rev_trans.get(mod, set()))

    # If the PR only touched standalone modules (e.g., web-container, core, realtime-socket, ui-cmp)
    # and neither :shared nor :androidApp is impacted, skip :shared & :androidApp test filtering
    # and run only the impacted standalone modules + smoke? Even simpler: :shared & :androidApp
    # will run just their fast smoke sets (~2s) unless untouched, or run smoke always!
    smoke_map = parse_smoke_tests(repo_root, smoke_file)

    files, by_rel, word_to_files, decl_counts = index_repository(repo_root)

    robo_by_mod: dict[str, set[str]] = {}
    screenshot_by_mod: dict[str, set[str]] = {}
    for mod in ("shared", "androidApp"):
        mod_sources = [f.code_only for f in files if f.is_test and f.module == mod]
        robo_set, scr_set = classify_module_test_classes(mod_sources)
        robo_by_mod[mod] = robo_set
        screenshot_by_mod[mod] = scr_set

    total_shared_test_classes = sum(
        len(f.test_classes) for f in files if f.is_test and f.module == "shared"
    )
    total_shared_jvm_classes = sum(
        1
        for f in files
        if f.is_test and f.module == "shared"
        for cls in f.test_classes
        if cls not in robo_by_mod["shared"] and cls not in screenshot_by_mod["shared"]
    )

    # Map changed paths to IndexedFiles
    seed_prod_ids: set[int] = set()
    for p in changed_prod_paths:
        if p in by_rel:
            seed_prod_ids.add(by_rel[p])
        else:
            # Module like :web-container or :desktopApp not indexed for :shared/:androidApp symbols
            mod = p.split("/")[1]
            if mod in INDEXED_PROD_MODULES:
                full_mode_reason = full_mode_reason or f"missing-changed-prod-file:{p}"

    seed_test_ids: set[int] = set()
    for p in changed_test_paths:
        if p in by_rel:
            seed_test_ids.add(by_rel[p])

    def find_referencing_files(
        producer_id: int,
        want_test: bool,
    ) -> set[int]:
        prod = files[producer_id]
        hits: set[int] = set()
        for sym in prod.declared_symbols:
            for cid in word_to_files.get(sym, ()):
                cand = files[cid]
                if cand.is_test != want_test:
                    continue
                if can_reference(cand, prod, sym, decl_counts):
                    hits.add(cid)
        return hits

    # Check if any directly changed prod file has zero non-generic declared symbols or is a broad hub.
    # Never abort early: even when JVM selection falls back to mode=full, we still compute Tier 1 +
    # Tier 2 prioritized non-screenshot Robolectric UI tests from the changed Kotlin files.
    hop1_prod_ids: set[int] = set()
    for pid in seed_prod_ids:
        prod = files[pid]
        if not prod.declared_symbols and not prod.stem_symbol:
            full_mode_reason = full_mode_reason or f"no-specific-symbols:{prod.rel_path}"
            continue
        refs = find_referencing_files(pid, want_test=False)
        if len(refs) > DIRECT_HUB_FANOUT:
            full_mode_reason = full_mode_reason or f"broad-hub-changed:{prod.rel_path}({len(refs)})"
        hop1_prod_ids.update(refs)

    hop1_only_prod_ids = hop1_prod_ids - seed_prod_ids

    # Hop 2 across production files (only through focused non-aggregator hop-1 files).
    hop2_prod_ids: set[int] = set()
    for pid in hop1_only_prod_ids:
        if len(files[pid].declared_symbols) > HOP2_MAX_DECLS:
            continue
        refs = find_referencing_files(pid, want_test=False)
        if len(refs) <= HOP2_HUB_CAP:
            hop2_prod_ids.update(refs)

    hop2_only_prod_ids = hop2_prod_ids - hop1_prod_ids - seed_prod_ids
    impacted_prod_ids = seed_prod_ids | hop1_prod_ids | hop2_prod_ids

    # Select test files and record proximity/affinity signals for prioritized Robolectric ranking:
    #   tier 0 (Tier 1): directly added/modified test file (seed_test_ids)
    #   tier 1 (Tier 2a): direct prod symbol ref, direct prod filename-stem match, or 1-hop test helper
    #   tier 2 (Tier 2b): hop-1 prod caller ref/stem, or 2-hop test helper
    #   tier 3 (Tier 2c): hop-2 prod caller ref/stem
    test_best_tier: dict[int, int] = {}
    direct_prod_hits: dict[int, int] = defaultdict(int)
    helper_hop1_hits: dict[int, int] = defaultdict(int)
    hop1_prod_hits: dict[int, int] = defaultdict(int)
    hop2_prod_hits: dict[int, int] = defaultdict(int)
    direct_stem_hit: set[int] = set()

    def record_test_hit(tid: int, tier: int) -> None:
        prev = test_best_tier.get(tid)
        if prev is None or tier < prev:
            test_best_tier[tid] = tier

    # 0. Tier 1: directly added/modified test files
    for tid in seed_test_ids:
        record_test_hit(tid, 0)

    # 1. Propagate through modified test-helper files (hop-1 -> Tier 2a, hop-2 -> Tier 2b)
    helper_hop1_ids: set[int] = set()
    for tid in seed_test_ids:
        for cid in find_referencing_files(tid, want_test=True):
            if cid not in seed_test_ids:
                helper_hop1_hits[cid] += 1
                helper_hop1_ids.add(cid)
                record_test_hit(cid, 1)
    for tid in helper_hop1_ids:
        for cid in find_referencing_files(tid, want_test=True):
            if cid not in seed_test_ids and cid not in helper_hop1_ids:
                record_test_hit(cid, 2)

    # 2. Test files referencing directly changed production files (full symbol match -> Tier 2a)
    for pid in seed_prod_ids:
        for cid in find_referencing_files(pid, want_test=True):
            direct_prod_hits[cid] += 1
            record_test_hit(cid, 1)

    # 3. Test files referencing hop-1 / hop-2 production callers (skip giant multi-feature
    #    aggregators' unrelated symbols; match focused callers directly and aggregators by stem)
    hop1_aggregator_stems: set[str] = set()
    for pid in hop1_only_prod_ids:
        f = files[pid]
        if len(f.declared_symbols) <= HOP1_MAX_DECLS:
            for cid in find_referencing_files(pid, want_test=True):
                hop1_prod_hits[cid] += 1
                record_test_hit(cid, 2)
        elif f.stem_symbol:
            hop1_aggregator_stems.add(f.stem_symbol)

    hop2_aggregator_stems: set[str] = set()
    for pid in hop2_only_prod_ids:
        f = files[pid]
        if len(f.declared_symbols) <= HOP1_MAX_DECLS:
            for cid in find_referencing_files(pid, want_test=True):
                hop2_prod_hits[cid] += 1
                record_test_hit(cid, 3)
        elif f.stem_symbol:
            hop2_aggregator_stems.add(f.stem_symbol)

    # 4. Filename-stem affinity for directly changed production files (Tier 2a) + indirect aggregators
    direct_prod_stems = {
        files[pid].stem_symbol
        for pid in seed_prod_ids
        if files[pid].stem_symbol is not None
    }
    if direct_prod_stems or hop1_aggregator_stems or hop2_aggregator_stems:
        for entry in files:
            if not entry.is_test:
                continue
            fname = entry.rel_path.rsplit("/", 1)[-1]
            if direct_prod_stems and any(stem in fname for stem in direct_prod_stems):
                direct_stem_hit.add(entry.file_id)
                record_test_hit(entry.file_id, 1)
            if hop1_aggregator_stems and any(stem in fname for stem in hop1_aggregator_stems):
                record_test_hit(entry.file_id, 2)
            if hop2_aggregator_stems and any(stem in fname for stem in hop2_aggregator_stems):
                record_test_hit(entry.file_id, 3)

    # 5. Propagate 1 hop from production-matched pure test-helper files (0 @Test classes,
    #    e.g. *Drivers.kt / *Fixture.kt) to the test classes that call them, bounded by
    #    PROD_HELPER_MAX_REFS so broad shared fixtures don't fan out to the whole suite.
    prod_matched_helper_ids = [
        tid
        for tid, tier in list(test_best_tier.items())
        if tier in (1, 2) and tid not in seed_test_ids and not files[tid].test_classes
    ]
    for hid in prod_matched_helper_ids:
        refs = find_referencing_files(hid, want_test=True)
        if len(refs) <= PROD_HELPER_MAX_REFS:
            next_tier = min(test_best_tier[hid] + 1, 3)
            for cid in refs:
                helper_hop1_hits[cid] += 1
                record_test_hit(cid, next_tier)

    selected_test_ids = set(test_best_tier.keys())

    selected_by_mod: dict[str, set[str]] = {"shared": set(), "androidApp": set()}
    for tid in selected_test_ids:
        entry = files[tid]
        if entry.module in selected_by_mod:
            selected_by_mod[entry.module].update(entry.test_classes)

    if touched_strings_xml:
        existing_shared_fqcns = {
            cls for entry in files if entry.is_test and entry.module == "shared" for cls in entry.test_classes
        }
        for cls in STRINGS_XML_TESTS:
            if cls in existing_shared_fqcns:
                selected_by_mod["shared"].add(cls)

    # Union always-run smoke tests
    for mod in ("shared", "androidApp"):
        if mod in impacted_modules or selected_by_mod[mod]:
            selected_by_mod[mod].update(smoke_map.get(mod, ()))
        else:
            # Even when only a leaf module like :web-container changed, run tiny smoke set?
            # Keeping :shared/:androidApp smoke empty when completely unimpacted lets us skip them,
            # OR running smoke only when impacted. Running when impacted keeps standalone PRs super fast!
            pass

    # Partition selected classes into plain JVM, prioritized non-screenshot behavioral Robolectric
    # UI, and screenshot goldens (which are ALWAYS excluded on ordinary PRs).
    selected_jvm: dict[str, set[str]] = {"shared": set(), "androidApp": set()}
    skipped_screenshots: dict[str, set[str]] = {"shared": set(), "androidApp": set()}
    for mod in ("shared", "androidApp"):
        mod_selected = selected_by_mod[mod]
        mod_robo = robo_by_mod[mod]
        mod_scr = screenshot_by_mod[mod]
        skipped_screenshots[mod] = mod_selected & mod_scr
        selected_jvm[mod] = mod_selected - mod_robo - mod_scr

    changed_packages = {
        files[fid].package
        for fid in (seed_prod_ids | seed_test_ids)
        if files[fid].package
    }
    direct_touched_modules = {
        files[fid].module
        for fid in (seed_prod_ids | seed_test_ids)
    }

    def robolectric_rank_key(tid: int, mod: str, fqcn: str) -> tuple:
        tier = test_best_tier[tid]
        if tier == 0:
            # Tier 1: directly added/modified non-screenshot Robolectric UI test classes ALWAYS
            # outrank Tier 2 hits, with deterministic alphabetical tie-break.
            return (0, 0, 0, 0, 0, 0, 0, 0, mod, fqcn)
        entry = files[tid]
        is_direct_stem = tid in direct_stem_hit
        same_package = bool(entry.package and entry.package in changed_packages)
        same_module = entry.module in direct_touched_modules
        return (
            tier,
            0 if is_direct_stem else 1,
            0 if same_package else 1,
            0 if same_module else 1,
            -direct_prod_hits.get(tid, 0),
            -helper_hop1_hits.get(tid, 0),
            -hop1_prod_hits.get(tid, 0),
            -hop2_prod_hits.get(tid, 0),
            mod,
            fqcn,
        )

    candidate_robo_ranks: dict[tuple[str, str], tuple] = {}
    for tid in selected_test_ids:
        entry = files[tid]
        mod = entry.module
        if mod not in ("shared", "androidApp"):
            continue
        mod_robo = robo_by_mod[mod]
        mod_scr = screenshot_by_mod[mod]
        for cls in entry.test_classes:
            if cls in mod_robo and cls not in mod_scr:
                key = (mod, cls)
                rank = robolectric_rank_key(tid, mod, cls)
                prev = candidate_robo_ranks.get(key)
                if prev is None or rank < prev:
                    candidate_robo_ranks[key] = rank

    ranked_robolectric = sorted(candidate_robo_ranks.items(), key=lambda kv: kv[1])
    total_candidate_robo = len(ranked_robolectric)
    total_direct_robo = sum(1 for _, rank in ranked_robolectric if rank[0] == 0)

    included_robolectric: dict[str, set[str]] = {"shared": set(), "androidApp": set()}
    skipped_robolectric: dict[str, set[str]] = {"shared": set(), "androidApp": set()}
    selected_direct_robo = 0
    selected_transitive_robo = 0

    if total_candidate_robo == 0:
        run_selected_robolectric = False
        robolectric_reason = "none-selected"
    elif max_robolectric_classes == 0:
        run_selected_robolectric = False
        robolectric_reason = f"cap-zero:{total_candidate_robo}/0"
        for (mod, cls), _ in ranked_robolectric:
            skipped_robolectric[mod].add(cls)
    elif total_candidate_robo <= max_robolectric_classes:
        run_selected_robolectric = True
        robolectric_reason = "selected-within-cap"
        for (mod, cls), rank in ranked_robolectric:
            included_robolectric[mod].add(cls)
            if rank[0] == 0:
                selected_direct_robo += 1
            else:
                selected_transitive_robo += 1
    else:
        run_selected_robolectric = True
        kept = ranked_robolectric[:max_robolectric_classes]
        dropped = ranked_robolectric[max_robolectric_classes:]
        for (mod, cls), rank in kept:
            included_robolectric[mod].add(cls)
            if rank[0] == 0:
                selected_direct_robo += 1
            else:
                selected_transitive_robo += 1
        for (mod, cls), _ in dropped:
            skipped_robolectric[mod].add(cls)
        robolectric_reason = (
            f"truncated-to-cap:{len(kept)}/{total_candidate_robo}"
            f"(direct={selected_direct_robo},transitive={selected_transitive_robo})"
        )

    if total_shared_jvm_classes > 0 and len(selected_jvm["shared"]) > int(total_shared_jvm_classes * MAX_SHARED_RATIO):
        full_mode_reason = full_mode_reason or (
            f"shared-fanout-exceeded:{len(selected_jvm['shared'])}/{total_shared_jvm_classes}"
        )

    if full_mode_reason is not None:
        return full_result(
            full_mode_reason,
            run_selected_robolectric=run_selected_robolectric,
            robolectric_reason=robolectric_reason,
            included_robolectric=included_robolectric,
            skipped_robolectric=skipped_robolectric,
            skipped_screenshots=skipped_screenshots,
            stats={
                "changed_prod_files": len(seed_prod_ids),
                "changed_test_files": len(seed_test_ids),
                "impacted_prod_files": len(impacted_prod_ids),
                "selected_shared_classes": 0,
                "selected_shared_jvm_classes": 0,
                "selected_shared_robolectric_classes": len(included_robolectric["shared"]),
                "total_shared_classes": total_shared_test_classes,
                "total_shared_jvm_classes": total_shared_jvm_classes,
                "selected_android_app_classes": 0,
                "selected_android_app_jvm_classes": 0,
                "selected_android_app_robolectric_classes": len(included_robolectric["androidApp"]),
                "candidate_robolectric_classes": total_candidate_robo,
                "direct_robolectric_candidates": total_direct_robo,
                "selected_direct_robolectric_classes": selected_direct_robo,
                "selected_transitive_robolectric_classes": selected_transitive_robo,
                "max_robolectric_classes": max_robolectric_classes,
                "skipped_screenshot_classes": len(skipped_screenshots["shared"]) + len(skipped_screenshots["androidApp"]),
                "impacted_modules": sorted(impacted_modules),
            },
        )

    final_selected: dict[str, list[str]] = {
        mod: sorted(selected_jvm[mod] | included_robolectric[mod])
        for mod in ("shared", "androidApp")
    }

    run_core = "core" in impacted_modules
    run_realtime = "realtime-socket" in impacted_modules
    run_dictation_core = "dictation-core" in impacted_modules
    run_message_sync_core = "message-sync-core" in impacted_modules
    run_ui_cmp = "ui-cmp" in impacted_modules
    run_web_container = "web-container" in impacted_modules
    run_shared_tests = bool(final_selected["shared"])
    run_android_app_tests = bool(final_selected["androidApp"])
    need_socketio = run_realtime or (SOCKETIO_INTEROP_TEST in final_selected["androidApp"])

    return {
        "mode": "selected",
        "reason": "changed-files-selected",
        "run_core_tests": run_core,
        "run_realtime_socket_tests": run_realtime,
        "run_dictation_core_tests": run_dictation_core,
        "run_message_sync_core_tests": run_message_sync_core,
        "run_ui_cmp_tests": run_ui_cmp,
        "run_web_container_tests": run_web_container,
        "run_shared_tests": run_shared_tests,
        "run_android_app_tests": run_android_app_tests,
        "need_socketio_server": need_socketio,
        "run_selected_robolectric": run_selected_robolectric,
        "robolectric_reason": robolectric_reason,
        "selected_classes": final_selected,
        "selected_jvm_classes": {
            "shared": sorted(selected_jvm["shared"]),
            "androidApp": sorted(selected_jvm["androidApp"]),
        },
        "selected_robolectric_classes": {
            "shared": sorted(included_robolectric["shared"]),
            "androidApp": sorted(included_robolectric["androidApp"]),
        },
        "skipped_robolectric_classes": {
            "shared": sorted(skipped_robolectric["shared"]),
            "androidApp": sorted(skipped_robolectric["androidApp"]),
        },
        "skipped_screenshot_classes": {
            "shared": sorted(skipped_screenshots["shared"]),
            "androidApp": sorted(skipped_screenshots["androidApp"]),
        },
        "stats": {
            "changed_prod_files": len(seed_prod_ids),
            "changed_test_files": len(seed_test_ids),
            "impacted_prod_files": len(impacted_prod_ids),
            "selected_shared_classes": len(final_selected["shared"]),
            "selected_shared_jvm_classes": len(selected_jvm["shared"]),
            "selected_shared_robolectric_classes": len(included_robolectric["shared"]),
            "total_shared_classes": total_shared_test_classes,
            "total_shared_jvm_classes": total_shared_jvm_classes,
            "selected_android_app_classes": len(final_selected["androidApp"]),
            "selected_android_app_jvm_classes": len(selected_jvm["androidApp"]),
            "selected_android_app_robolectric_classes": len(included_robolectric["androidApp"]),
            "candidate_robolectric_classes": total_candidate_robo,
            "direct_robolectric_candidates": total_direct_robo,
            "selected_direct_robolectric_classes": selected_direct_robo,
            "selected_transitive_robolectric_classes": selected_transitive_robo,
            "max_robolectric_classes": max_robolectric_classes,
            "skipped_screenshot_classes": len(skipped_screenshots["shared"]) + len(skipped_screenshots["androidApp"]),
            "impacted_modules": sorted(impacted_modules),
        },
    }


def write_outputs(result: dict, output_dir: pathlib.Path, github_output: pathlib.Path | None) -> None:
    output_dir.mkdir(parents=True, exist_ok=True)
    decision_path = output_dir / "decision.json"
    decision_path.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")

    include_path = output_dir / "include-classes.txt"
    if result["mode"] == "selected":
        lines: list[str] = []
        for mod in ("shared", "androidApp"):
            for fqcn in result["selected_classes"].get(mod, ()):
                lines.append(f":{mod}:{fqcn}")
        include_path.write_text("\n".join(lines) + ("\n" if lines else ""), encoding="utf-8")
    else:
        include_path.write_text("", encoding="utf-8")

    allowed_robo_path = output_dir / "allowed-robolectric-classes.txt"
    if result.get("run_selected_robolectric"):
        robo_lines: list[str] = []
        for mod in ("shared", "androidApp"):
            for fqcn in result.get("selected_robolectric_classes", {}).get(mod, ()):
                robo_lines.append(f":{mod}:{fqcn}")
        allowed_robo_path.write_text("\n".join(robo_lines) + ("\n" if robo_lines else ""), encoding="utf-8")
    else:
        allowed_robo_path.write_text("", encoding="utf-8")

    selected_jvm_count = sum(
        len(result.get("selected_jvm_classes", {}).get(mod, ())) for mod in ("shared", "androidApp")
    )
    selected_robo_count = sum(
        len(result.get("selected_robolectric_classes", {}).get(mod, ())) for mod in ("shared", "androidApp")
    )
    candidate_robo_count = int(result.get("stats", {}).get("candidate_robolectric_classes", 0))
    skipped_screenshot_count = sum(
        len(result.get("skipped_screenshot_classes", {}).get(mod, ())) for mod in ("shared", "androidApp")
    )

    kv = {
        "selection_mode": result["mode"],
        "selection_reason": result["reason"],
        "include_classes_file": str(include_path) if result["mode"] == "selected" else "",
        "allowed_robolectric_classes_file": str(allowed_robo_path) if result.get("run_selected_robolectric") else "",
        "run_core_tests": str(result.get("run_core_tests", True)).lower(),
        "run_realtime_socket_tests": str(result.get("run_realtime_socket_tests", True)).lower(),
        "run_dictation_core_tests": str(result.get("run_dictation_core_tests", True)).lower(),
        "run_message_sync_core_tests": str(result.get("run_message_sync_core_tests", True)).lower(),
        "run_ui_cmp_tests": str(result.get("run_ui_cmp_tests", True)).lower(),
        "run_web_container_tests": str(result.get("run_web_container_tests", True)).lower(),
        "run_shared_tests": str(result.get("run_shared_tests", True)).lower(),
        "run_android_app_tests": str(result.get("run_android_app_tests", True)).lower(),
        "need_socketio_server": str(result.get("need_socketio_server", True)).lower(),
        "selected_shared_count": str(len(result["selected_classes"].get("shared", ()))),
        "selected_android_app_count": str(len(result["selected_classes"].get("androidApp", ()))),
        "run_selected_robolectric": str(result.get("run_selected_robolectric", False)).lower(),
        "robolectric_reason": result.get("robolectric_reason", "none-selected"),
        "selected_jvm_count": str(selected_jvm_count),
        "selected_robolectric_count": str(selected_robo_count),
        "candidate_robolectric_count": str(candidate_robo_count),
        "skipped_screenshot_count": str(skipped_screenshot_count),
    }
    if github_output is not None:
        with github_output.open("a", encoding="utf-8") as fh:
            for k, v in kv.items():
                fh.write(f"{k}={v}\n")


def run_self_test(repo_root: pathlib.Path) -> None:
    # 1. Verify every entry in always_run_smoke_tests.txt exists and is plain JVM (no Robolectric/screenshot).
    smoke_map = parse_smoke_tests(repo_root)
    assert smoke_map.get("shared"), "always_run_smoke_tests.txt must list :shared smoke classes"
    assert smoke_map.get("androidApp"), "always_run_smoke_tests.txt must list :androidApp smoke classes"

    files, _, _, _ = index_repository(repo_root)
    fqcn_to_file: dict[tuple[str, str], IndexedFile] = {}
    for entry in files:
        if entry.is_test:
            for cls in entry.test_classes:
                fqcn_to_file[(entry.module, cls)] = entry

    repo_robo_by_mod: dict[str, set[str]] = {}
    repo_scr_by_mod: dict[str, set[str]] = {}
    for mod in ("shared", "androidApp"):
        mod_sources = [f.code_only for f in files if f.is_test and f.module == mod]
        repo_robo_by_mod[mod], repo_scr_by_mod[mod] = classify_module_test_classes(mod_sources)

    for mod, fqcns in smoke_map.items():
        for fqcn in fqcns:
            found = fqcn_to_file.get((mod, fqcn))
            assert found is not None, f"Smoke test missing from repo: :{mod}:{fqcn}"
            code = found.raw_has_pkg_ref_cache
            assert not ROBOLECTRIC_MARKER_RE.search(code), f"Smoke test uses Robolectric: :{mod}:{fqcn}"
            assert not SCREENSHOT_MARKER_RE.search(code), f"Smoke test uses screenshots: :{mod}:{fqcn}"
            assert fqcn not in repo_robo_by_mod[mod], f"Smoke test classified as Robolectric: :{mod}:{fqcn}"
            assert fqcn not in repo_scr_by_mod[mod], f"Smoke test classified as screenshot: :{mod}:{fqcn}"

    # 1b. Verify comment/literal stripping (including nested Kotlin block comments) and real-repo classification.
    sample_nested = (
        '/* outer /* inner RaftRobolectricScreenshot */ still comment */\n'
        'val s = "captureRoboImage"\n'
        'val raw = """RaftRobolectricScreenshot"""\n'
        '// @RunWith(RobolectricTestRunner::class)\n'
        'class PlainClass\n'
    )
    stripped = strip_comments_and_literals(sample_nested)
    assert "RaftRobolectricScreenshot" not in stripped and "captureRoboImage" not in stripped, stripped
    assert "RobolectricTestRunner" not in stripped and "class PlainClass" in stripped, stripped
    # Real-repo sanity checks: KDoc-only mentions of RaftRobolectricScreenshot stay non-screenshot UI tests,
    # whereas actual screenshot tests (name or helper call) are classified as screenshot tests — including
    # when a behavioral UI test class and a screenshot test class share the same file.
    assert "build.raft.app.ThreadShareCaptureModeTest" in repo_robo_by_mod["shared"]
    assert "build.raft.app.ThreadShareCaptureModeTest" not in repo_scr_by_mod["shared"]
    assert "build.raft.app.WideInlineSearchPanelTest" in repo_robo_by_mod["shared"]
    assert "build.raft.app.WideInlineSearchPanelTest" not in repo_scr_by_mod["shared"]
    assert "build.raft.app.AppShellSessionRestoreSplashTest" in repo_robo_by_mod["shared"]
    assert "build.raft.app.AppShellSessionRestoreSplashTest" not in repo_scr_by_mod["shared"]
    assert "build.raft.app.AppShellSessionRestoreSplashScreenshotTest" in repo_scr_by_mod["shared"]
    assert "build.raft.app.ActionCardFormSheetScreenshotTest" in repo_scr_by_mod["shared"]
    assert "build.raft.app.AppShellNewWindowRestoreFrameScreenshotTest" in repo_scr_by_mod["shared"]
    assert "build.raft.app.ArtifactsHomeUiTest" in repo_scr_by_mod["shared"]
    assert len(repo_robo_by_mod["shared"] - repo_scr_by_mod["shared"]) > 0
    assert len(repo_scr_by_mod["shared"]) > 0

    # 2. Synthetic isolated repo tests
    with tempfile.TemporaryDirectory() as tmp:
        root = pathlib.Path(tmp)
        (root / "compose/core/build.gradle.kts").parent.mkdir(parents=True)
        (root / "compose/core/build.gradle.kts").write_text("// leaf\n", encoding="utf-8")
        (root / "compose/shared-data/build.gradle.kts").parent.mkdir(parents=True)
        (root / "compose/shared-data/build.gradle.kts").write_text('api(project(":core"))\n', encoding="utf-8")
        (root / "compose/shared/build.gradle.kts").parent.mkdir(parents=True)
        (root / "compose/shared/build.gradle.kts").write_text('api(project(":shared-data"))\n', encoding="utf-8")
        (root / "compose/androidApp/build.gradle.kts").parent.mkdir(parents=True)
        (root / "compose/androidApp/build.gradle.kts").write_text('implementation(project(":shared"))\n', encoding="utf-8")
        (root / "compose/web-container/build.gradle.kts").parent.mkdir(parents=True)
        (root / "compose/web-container/build.gradle.kts").write_text("// standalone\n", encoding="utf-8")

        def write(rel: str, content: str) -> None:
            p = root / rel
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(content, encoding="utf-8")

        write(
            "scripts/ci/always_run_smoke_tests.txt",
            ":shared:build.raft.app.AlwaysSmokeTest\n:androidApp:build.raft.app.HostSmokeTest\n",
        )
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeTabModel.kt",
            "package build.raft.app.lounge\nclass LoungeTabModel(val tab: Int)\n",
        )
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeScreen.kt",
            "package build.raft.app.lounge\nfun renderLounge(m: LoungeTabModel) = m.tab\n",
        )
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/other/OtherFeature.kt",
            "package build.raft.app.other\nclass OtherFeature\n",
        )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/AlwaysSmokeTest.kt",
            "package build.raft.app\nclass AlwaysSmokeTest { @Test fun ok() {} }\n",
        )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/lounge/LoungeTabModelTest.kt",
            "package build.raft.app.lounge\nclass LoungeTabModelTest { @Test fun t() { LoungeTabModel(1) } }\n",
        )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/lounge/LoungeScreenTest.kt",
            "package build.raft.app.lounge\nclass LoungeScreenTest { @Test fun t() { renderLounge(LoungeTabModel(1)) } }\n",
        )
        # Add 10 unrelated tests so ratio stays under MAX_SHARED_RATIO
        for i in range(10):
            write(
                f"compose/shared/src/commonTest/kotlin/build/raft/app/other/Unrelated{i}Test.kt",
                f"package build.raft.app.other\nclass Unrelated{i}Test {{ @Test fun t() {{ OtherFeature() }} }}\n",
            )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/other/OtherHelper.kt",
            "package build.raft.app.other\nfun makeOtherFixture() = OtherFeature()\n",
        )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/other/UsesHelperTest.kt",
            "package build.raft.app.other\nclass UsesHelperTest { @Test fun t() { makeOtherFixture() } }\n",
        )
        write(
            "compose/androidApp/src/test/kotlin/build/raft/app/HostSmokeTest.kt",
            "package build.raft.app\nclass HostSmokeTest { @Test fun ok() {} }\n",
        )
        write(
            "compose/web-container/src/commonMain/kotlin/build/raft/web/WebGuard.kt",
            "package build.raft.web\nclass WebGuard\n",
        )

        # Case A: editing LoungeTabModel + a changeset selects Lounge tests + smoke, skips unrelated & leaf modules
        res = select_tests(
            root,
            [
                ("M", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeTabModel.kt"),
                ("A", "change-logs/1.30.0/changesets/lounge.md"),
            ],
        )
        assert res["mode"] == "selected", res
        assert "build.raft.app.lounge.LoungeTabModelTest" in res["selected_classes"]["shared"], res
        assert "build.raft.app.lounge.LoungeScreenTest" in res["selected_classes"]["shared"], res
        assert "build.raft.app.AlwaysSmokeTest" in res["selected_classes"]["shared"], res
        assert "build.raft.app.other.Unrelated0Test" not in res["selected_classes"]["shared"], res
        assert res["run_web_container_tests"] is False, res
        assert res["run_core_tests"] is False, res
        assert res["need_socketio_server"] is False, res

        # Case B: editing a test helper propagates to tests using that helper
        res_helper = select_tests(
            root,
            [("M", "compose/shared/src/commonTest/kotlin/build/raft/app/other/OtherHelper.kt")],
        )
        assert res_helper["mode"] == "selected", res_helper
        assert "build.raft.app.other.UsesHelperTest" in res_helper["selected_classes"]["shared"], res_helper
        assert "build.raft.app.lounge.LoungeTabModelTest" not in res_helper["selected_classes"]["shared"], res_helper

        # Case C: editing standalone web-container only runs web-container (skips shared/androidApp)
        res_web = select_tests(
            root,
            [("M", "compose/web-container/src/commonMain/kotlin/build/raft/web/WebGuard.kt")],
        )
        assert res_web["mode"] == "selected", res_web
        assert res_web["run_web_container_tests"] is True, res_web
        assert res_web["run_shared_tests"] is False, res_web
        assert res_web["run_android_app_tests"] is False, res_web

        # Case D: deleting a production file fails closed to full
        res_del = select_tests(
            root,
            [("D", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeTabModel.kt")],
        )
        assert res_del["mode"] == "full" and "deleted-production-source" in res_del["reason"], res_del

        # Case E: touching strings.xml keeps selected mode + adds resource tests; touching non-strings resource fails closed
        res_str = select_tests(
            root,
            [
                ("M", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeTabModel.kt"),
                ("M", "compose/shared-data/src/commonMain/composeResources/values/strings.xml"),
                ("M", "compose/shared/src/androidUnitTest/screenshots/lounge.png"),
            ],
        )
        assert res_str["mode"] == "selected", res_str

        res_res = select_tests(
            root,
            [("M", "compose/shared-data/src/commonMain/composeResources/drawable/icon.webp")],
        )
        assert res_res["mode"] == "full", res_res

        # Case F: unknown diff sentinel fails closed to full
        res_unk = select_tests(root, [("?", "__CI_CHANGED_PATHS_UNKNOWN__")])
        assert res_unk["mode"] == "full", res_unk

        # Case G: non-Android platform source sets (iosMain/nativeMain/desktopMain/jsMain/iosTest/desktopApp)
        # and compose/shared/objc-entry-points.txt do not force full mode when paired with an Android change
        res_cross = select_tests(
            root,
            [
                ("M", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeTabModel.kt"),
                ("M", "compose/shared/src/iosMain/kotlin/build/raft/app/IosBridge.kt"),
                ("M", "compose/shared-data/src/nativeMain/kotlin/build/raft/app/NativeHelper.kt"),
                ("M", "compose/shared/src/desktopMain/kotlin/build/raft/app/DesktopBridge.kt"),
                ("M", "compose/shared/src/jsMain/kotlin/build/raft/app/JsStub.kt"),
                ("A", "compose/shared/src/iosTest/kotlin/build/raft/app/IosBridgeTest.kt"),
                ("M", "compose/desktopApp/src/main/kotlin/build/raft/app/desktop/App.kt"),
                ("M", "compose/shared/objc-entry-points.txt"),
            ],
        )
        assert res_cross["mode"] == "selected", res_cross
        assert "build.raft.app.lounge.LoungeTabModelTest" in res_cross["selected_classes"]["shared"], res_cross
        assert res_cross["run_web_container_tests"] is False, res_cross

        # Case H: web-container desktopMain/desktopTest runs :web-container tests (since Android CI runs
        # :web-container:desktopTest) without fanning out into :shared or :androidApp
        res_wc_desktop = select_tests(
            root,
            [("M", "compose/web-container/src/desktopMain/kotlin/build/raft/web/DesktopHost.kt")],
        )
        assert res_wc_desktop["mode"] == "selected", res_wc_desktop
        assert res_wc_desktop["run_web_container_tests"] is True, res_wc_desktop
        assert res_wc_desktop["run_shared_tests"] is False, res_wc_desktop
        assert res_wc_desktop["run_android_app_tests"] is False, res_wc_desktop

        # Case I: non-Android-only PR still fails closed safely if Android job runs
        res_ios_only = select_tests(
            root,
            [
                ("M", "compose/shared/src/iosMain/kotlin/build/raft/app/IosBridge.kt"),
                ("M", "compose/shared/objc-entry-points.txt"),
            ],
        )
        assert res_ios_only["mode"] == "full" and res_ios_only["reason"] == "no-android-source-changes", res_ios_only
        assert res_ios_only["run_selected_robolectric"] is False, res_ios_only
        assert res_ios_only["robolectric_reason"] == "none-selected", res_ios_only

        # --- Robolectric behavioral UI vs screenshot golden selection cases ---
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/BaseLoungeUiTest.kt",
            "package build.raft.app.lounge\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "open class BaseLoungeUiTest\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeScreenUiTest.kt",
            "package build.raft.app.lounge\n"
            "/* KDoc mention of [RaftRobolectricScreenshot] must not mark this as a screenshot test. */\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class LoungeScreenUiTest { @Test fun renders() { renderLounge(LoungeTabModel(1)) } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeInheritedUiTest.kt",
            "package build.raft.app.lounge\n"
            "class LoungeInheritedUiTest : BaseLoungeUiTest() { @Test fun renders() { renderLounge(LoungeTabModel(2)) } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeScreenScreenshotTest.kt",
            "package build.raft.app.lounge\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class LoungeScreenScreenshotTest { @Test fun golden() { renderLounge(LoungeTabModel(1)) } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeCaptureGoldenTest.kt",
            "package build.raft.app.lounge\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class LoungeCaptureGoldenTest { @Test fun golden() { renderLounge(LoungeTabModel(1)); captureRoboImage() } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeRaftScreenshotHelperTest.kt",
            "package build.raft.app.lounge\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class LoungeRaftScreenshotHelperTest { @Test fun golden() { renderLounge(LoungeTabModel(1)); RaftRobolectricScreenshot.capture() } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/other/OtherFeatureUiTest.kt",
            "package build.raft.app.other\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class OtherFeatureUiTest { @Test fun renders() { OtherFeature() } }\n",
        )
        write(
            "compose/androidApp/src/test/kotlin/build/raft/app/HostNotificationRoboTest.kt",
            "package build.raft.app\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class HostNotificationRoboTest { @Test fun renders() {} }\n",
        )

        # Case J: PR modifying a UI screen selects non-screenshot *UiTest (direct + inherited @RunWith)
        # and excludes *ScreenshotTest / captureRoboImage / RaftRobolectricScreenshot classes.
        res_ui = select_tests(
            root,
            [("M", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeScreen.kt")],
        )
        assert res_ui["mode"] == "selected", res_ui
        assert res_ui["run_selected_robolectric"] is True, res_ui
        assert res_ui["robolectric_reason"] == "selected-within-cap", res_ui
        assert "build.raft.app.lounge.LoungeScreenUiTest" in res_ui["selected_classes"]["shared"], res_ui
        assert "build.raft.app.lounge.LoungeInheritedUiTest" in res_ui["selected_classes"]["shared"], res_ui
        assert "build.raft.app.lounge.LoungeScreenUiTest" in res_ui["selected_robolectric_classes"]["shared"], res_ui
        assert "build.raft.app.lounge.LoungeInheritedUiTest" in res_ui["selected_robolectric_classes"]["shared"], res_ui
        assert "build.raft.app.lounge.LoungeScreenTest" in res_ui["selected_jvm_classes"]["shared"], res_ui
        assert "build.raft.app.AlwaysSmokeTest" in res_ui["selected_jvm_classes"]["shared"], res_ui
        for excluded_scr in (
            "build.raft.app.lounge.LoungeScreenScreenshotTest",
            "build.raft.app.lounge.LoungeCaptureGoldenTest",
            "build.raft.app.lounge.LoungeRaftScreenshotHelperTest",
        ):
            assert excluded_scr not in res_ui["selected_classes"]["shared"], res_ui
            assert excluded_scr not in res_ui["selected_robolectric_classes"]["shared"], res_ui
            assert excluded_scr in res_ui["skipped_screenshot_classes"]["shared"], res_ui
        assert "build.raft.app.other.OtherFeatureUiTest" not in res_ui["selected_classes"]["shared"], res_ui

        # Case K: PR modifying a *UiTest directly runs that *UiTest (and skips unrelated & screenshot tests)
        res_direct_ui = select_tests(
            root,
            [("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeScreenUiTest.kt")],
        )
        assert res_direct_ui["mode"] == "selected", res_direct_ui
        assert res_direct_ui["run_selected_robolectric"] is True, res_direct_ui
        assert res_direct_ui["selected_robolectric_classes"]["shared"] == [
            "build.raft.app.lounge.LoungeScreenUiTest"
        ], res_direct_ui
        assert "build.raft.app.lounge.LoungeScreenUiTest" in res_direct_ui["selected_classes"]["shared"], res_direct_ui
        assert "build.raft.app.lounge.LoungeScreenScreenshotTest" not in res_direct_ui["selected_classes"]["shared"], res_direct_ui
        assert res_direct_ui["run_android_app_tests"] is False, res_direct_ui

        # Case L: PR modifying ONLY a *ScreenshotTest skips the screenshot class, does not enable Robolectric
        res_scr_only = select_tests(
            root,
            [("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeScreenScreenshotTest.kt")],
        )
        assert res_scr_only["mode"] == "selected", res_scr_only
        assert res_scr_only["run_selected_robolectric"] is False, res_scr_only
        assert res_scr_only["robolectric_reason"] == "none-selected", res_scr_only
        assert "build.raft.app.lounge.LoungeScreenScreenshotTest" not in res_scr_only["selected_classes"]["shared"], res_scr_only
        assert res_scr_only["skipped_screenshot_classes"]["shared"] == [
            "build.raft.app.lounge.LoungeScreenScreenshotTest"
        ], res_scr_only
        assert "build.raft.app.AlwaysSmokeTest" in res_scr_only["selected_classes"]["shared"], res_scr_only

        # Case M: Prioritized top-N cap (never-zero when > cap non-screenshot Robolectric UI classes match).
        # M1: Cap=1 on LoungeScreen.kt keeps the closest-ranked class (direct stem match LoungeScreenUiTest)
        # instead of dropping to 0, while skipping the lower-ranked LoungeInheritedUiTest.
        res_cap = select_tests(
            root,
            [("M", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeScreen.kt")],
            max_robolectric_classes=1,
        )
        assert res_cap["mode"] == "selected", res_cap
        assert res_cap["run_selected_robolectric"] is True, res_cap
        assert res_cap["robolectric_reason"] == "truncated-to-cap:1/2(direct=0,transitive=1)", res_cap
        assert res_cap["selected_robolectric_classes"]["shared"] == [
            "build.raft.app.lounge.LoungeScreenUiTest"
        ], res_cap
        assert res_cap["skipped_robolectric_classes"]["shared"] == [
            "build.raft.app.lounge.LoungeInheritedUiTest"
        ], res_cap
        assert "build.raft.app.lounge.LoungeScreenUiTest" in res_cap["selected_classes"]["shared"], res_cap
        assert "build.raft.app.lounge.LoungeInheritedUiTest" not in res_cap["selected_classes"]["shared"], res_cap
        assert "build.raft.app.lounge.LoungeScreenTest" in res_cap["selected_classes"]["shared"], res_cap
        assert "build.raft.app.AlwaysSmokeTest" in res_cap["selected_classes"]["shared"], res_cap

        # M2: Default cap (25) with a production-only PR (NO test files modified) hitting >25 UI classes
        # selects the top 25 closest-ranked classes instead of dropping to 0.
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/bulk/BulkUiSurface.kt",
            "package build.raft.app.bulk\nfun renderBulkUiSurface() = 1\n",
        )
        for i in range(MAX_SELECTED_ROBOLECTRIC_CLASSES + 5):
            write(
                f"compose/shared/src/androidUnitTest/kotlin/build/raft/app/bulk/BulkSurface{i:02d}UiTest.kt",
                f"package build.raft.app.bulk\n"
                f"import org.junit.runner.RunWith\n"
                f"import org.robolectric.RobolectricTestRunner\n"
                f"@RunWith(RobolectricTestRunner::class)\n"
                f"class BulkSurface{i:02d}UiTest {{ @Test fun t() {{ renderBulkUiSurface() }} }}\n",
            )
        res_default_cap = select_tests(
            root,
            [("M", "compose/shared/src/commonMain/kotlin/build/raft/app/bulk/BulkUiSurface.kt")],
        )
        assert res_default_cap["mode"] == "selected", res_default_cap
        assert res_default_cap["run_selected_robolectric"] is True, res_default_cap
        assert res_default_cap["robolectric_reason"] == (
            f"truncated-to-cap:{MAX_SELECTED_ROBOLECTRIC_CLASSES}/{MAX_SELECTED_ROBOLECTRIC_CLASSES + 5}"
            f"(direct=0,transitive={MAX_SELECTED_ROBOLECTRIC_CLASSES})"
        ), res_default_cap
        assert len(res_default_cap["selected_robolectric_classes"]["shared"]) == MAX_SELECTED_ROBOLECTRIC_CLASSES, res_default_cap
        assert len(res_default_cap["skipped_robolectric_classes"]["shared"]) == 5, res_default_cap

        # M3: Gap 2 (#6078) — PR hitting >25 transitive Robolectric UI classes while directly modifying
        # MobilePlacesServerPopoverUiTest.kt (whose name sorts AFTER BulkSurface*): Tier 1 ALWAYS keeps
        # MobilePlacesServerPopoverUiTest first + top 24 closest Tier 2 classes (total 25, never 0).
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/MobilePlacesServerPopoverUiTest.kt",
            "package build.raft.app\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class MobilePlacesServerPopoverUiTest { @Test fun popover() {} }\n",
        )
        res_cap_with_direct = select_tests(
            root,
            [
                ("M", "compose/shared/src/commonMain/kotlin/build/raft/app/bulk/BulkUiSurface.kt"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/MobilePlacesServerPopoverUiTest.kt"),
            ],
        )
        assert res_cap_with_direct["mode"] == "selected", res_cap_with_direct
        assert res_cap_with_direct["run_selected_robolectric"] is True, res_cap_with_direct
        assert res_cap_with_direct["robolectric_reason"] == (
            f"truncated-to-cap:{MAX_SELECTED_ROBOLECTRIC_CLASSES}/{MAX_SELECTED_ROBOLECTRIC_CLASSES + 6}"
            f"(direct=1,transitive={MAX_SELECTED_ROBOLECTRIC_CLASSES - 1})"
        ), res_cap_with_direct
        assert "build.raft.app.MobilePlacesServerPopoverUiTest" in res_cap_with_direct["selected_robolectric_classes"]["shared"], res_cap_with_direct
        assert "build.raft.app.MobilePlacesServerPopoverUiTest" in res_cap_with_direct["selected_classes"]["shared"], res_cap_with_direct
        assert len(res_cap_with_direct["selected_robolectric_classes"]["shared"]) == MAX_SELECTED_ROBOLECTRIC_CLASSES, res_cap_with_direct
        assert len(res_cap_with_direct["skipped_robolectric_classes"]["shared"]) == 6, res_cap_with_direct

        # M4: Proximity/affinity ranking order for Tier 2 (no test files modified):
        # direct stem > same-package direct ref > other-package direct ref > hop-1 caller > hop-2 caller.
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/prox/ProxTarget.kt",
            "package build.raft.app.prox\nfun renderProxTarget() = 1\n",
        )
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/prox/ProxHop1Caller.kt",
            "package build.raft.app.prox\nfun renderProxHop1() = renderProxTarget()\n",
        )
        write(
            "compose/shared/src/commonMain/kotlin/build/raft/app/prox/ProxHop2Caller.kt",
            "package build.raft.app.prox\nfun renderProxHop2() = renderProxHop1()\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/other/ZProxTargetUiTest.kt",
            "package build.raft.app.other\n"
            "import build.raft.app.prox.renderProxTarget\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class ZProxTargetUiTest { @Test fun t() { renderProxTarget() } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/prox/ZSamePkgDirectUiTest.kt",
            "package build.raft.app.prox\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class ZSamePkgDirectUiTest { @Test fun t() { renderProxTarget() } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/other/AOtherPkgDirectUiTest.kt",
            "package build.raft.app.other\n"
            "import build.raft.app.prox.renderProxTarget\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class AOtherPkgDirectUiTest { @Test fun t() { renderProxTarget() } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/prox/AHop1CallerUiTest.kt",
            "package build.raft.app.prox\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class AHop1CallerUiTest { @Test fun t() { renderProxHop1() } }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/prox/AHop2CallerUiTest.kt",
            "package build.raft.app.prox\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class AHop2CallerUiTest { @Test fun t() { renderProxHop2() } }\n",
        )
        prox_changes = [("M", "compose/shared/src/commonMain/kotlin/build/raft/app/prox/ProxTarget.kt")]
        r1 = select_tests(root, prox_changes, max_robolectric_classes=1)
        assert r1["selected_robolectric_classes"]["shared"] == ["build.raft.app.other.ZProxTargetUiTest"], r1
        r2 = select_tests(root, prox_changes, max_robolectric_classes=2)
        assert set(r2["selected_robolectric_classes"]["shared"]) == {
            "build.raft.app.other.ZProxTargetUiTest",
            "build.raft.app.prox.ZSamePkgDirectUiTest",
        }, r2
        r3 = select_tests(root, prox_changes, max_robolectric_classes=3)
        assert set(r3["selected_robolectric_classes"]["shared"]) == {
            "build.raft.app.other.ZProxTargetUiTest",
            "build.raft.app.prox.ZSamePkgDirectUiTest",
            "build.raft.app.other.AOtherPkgDirectUiTest",
        }, r3
        r4 = select_tests(root, prox_changes, max_robolectric_classes=4)
        assert "build.raft.app.prox.AHop1CallerUiTest" in r4["selected_robolectric_classes"]["shared"], r4
        assert "build.raft.app.prox.AHop2CallerUiTest" in r4["skipped_robolectric_classes"]["shared"], r4

        # M5: Tier 1 exceeding cap truncates deterministically within Tier 1; cap=0 cleanly disables Robolectric.
        res_tier1_cap = select_tests(
            root,
            [
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeScreenUiTest.kt"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeInheritedUiTest.kt"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/MobilePlacesServerPopoverUiTest.kt"),
            ],
            max_robolectric_classes=2,
        )
        assert res_tier1_cap["run_selected_robolectric"] is True, res_tier1_cap
        assert res_tier1_cap["robolectric_reason"] == "truncated-to-cap:2/3(direct=2,transitive=0)", res_tier1_cap
        assert len(res_tier1_cap["selected_robolectric_classes"]["shared"]) == 2, res_tier1_cap
        res_cap_zero = select_tests(root, prox_changes, max_robolectric_classes=0)
        assert res_cap_zero["run_selected_robolectric"] is False, res_cap_zero
        assert res_cap_zero["robolectric_reason"] == "cap-zero:5/0", res_cap_zero
        assert res_cap_zero["selected_robolectric_classes"]["shared"] == [], res_cap_zero

        # Case N: SELECTION_MODE=full behavior (Gap 1 — #6066).
        # N1: Global config / non-strings resource ONLY (0 .kt files) skips Robolectric cleanly.
        res_global = select_tests(root, [("M", "compose/gradle.properties")])
        assert res_global["mode"] == "full", res_global
        assert res_global["run_selected_robolectric"] is False, res_global
        assert res_global["robolectric_reason"] == "none-selected", res_global

        res_plurals_only = select_tests(
            root,
            [("M", "compose/shared-data/src/commonMain/composeResources/files/plurals/ru.json")],
        )
        assert res_plurals_only["mode"] == "full", res_plurals_only
        assert res_plurals_only["run_selected_robolectric"] is False, res_plurals_only
        assert res_plurals_only["robolectric_reason"] == "none-selected", res_plurals_only

        # N2: PR touching plurals/ru.json + modifying ThreadActionCardParityUiTest.kt (#6066) ->
        # mode=full for JVM AND ThreadActionCardParityUiTest is preserved in selected_robolectric_classes!
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/ThreadActionCardParityUiTest.kt",
            "package build.raft.app\n"
            "import org.junit.runner.RunWith\n"
            "import org.robolectric.RobolectricTestRunner\n"
            "@RunWith(RobolectricTestRunner::class)\n"
            "class ThreadActionCardParityUiTest { @Test fun parity() {} }\n",
        )
        res_plurals_and_ui = select_tests(
            root,
            [
                ("M", "compose/shared-data/src/commonMain/composeResources/files/plurals/ru.json"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/ThreadActionCardParityUiTest.kt"),
            ],
        )
        assert res_plurals_and_ui["mode"] == "full", res_plurals_and_ui
        assert "plurals/ru.json" in res_plurals_and_ui["reason"], res_plurals_and_ui
        assert res_plurals_and_ui["run_selected_robolectric"] is True, res_plurals_and_ui
        assert res_plurals_and_ui["robolectric_reason"] == "selected-within-cap", res_plurals_and_ui
        assert res_plurals_and_ui["selected_robolectric_classes"]["shared"] == [
            "build.raft.app.ThreadActionCardParityUiTest"
        ], res_plurals_and_ui
        assert res_plurals_and_ui["selected_classes"]["shared"] == [], res_plurals_and_ui

        # N3: PR touching plurals/ru.json + ONLY production Kotlin code (no test files edited) ->
        # mode=full for JVM AND Tier 2 Robolectric UI classes up to cap 25 still run!
        res_plurals_and_prod = select_tests(
            root,
            [
                ("M", "compose/shared-data/src/commonMain/composeResources/files/plurals/ru.json"),
                ("M", "compose/shared/src/commonMain/kotlin/build/raft/app/bulk/BulkUiSurface.kt"),
            ],
        )
        assert res_plurals_and_prod["mode"] == "full", res_plurals_and_prod
        assert res_plurals_and_prod["run_selected_robolectric"] is True, res_plurals_and_prod
        assert res_plurals_and_prod["robolectric_reason"] == (
            f"truncated-to-cap:{MAX_SELECTED_ROBOLECTRIC_CLASSES}/{MAX_SELECTED_ROBOLECTRIC_CLASSES + 5}"
            f"(direct=0,transitive={MAX_SELECTED_ROBOLECTRIC_CLASSES})"
        ), res_plurals_and_prod
        assert len(res_plurals_and_prod["selected_robolectric_classes"]["shared"]) == MAX_SELECTED_ROBOLECTRIC_CLASSES, res_plurals_and_prod

        # N4: PR touching strings.xml + modifying a non-screenshot Robolectric UI test -> preserved!
        res_strings_and_ui = select_tests(
            root,
            [
                ("M", "compose/shared-data/src/commonMain/composeResources/values/strings.xml"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/ThreadActionCardParityUiTest.kt"),
            ],
        )
        assert res_strings_and_ui["mode"] == "selected", res_strings_and_ui
        assert res_strings_and_ui["run_selected_robolectric"] is True, res_strings_and_ui
        assert "build.raft.app.ThreadActionCardParityUiTest" in res_strings_and_ui["selected_robolectric_classes"]["shared"], res_strings_and_ui
        assert "build.raft.app.ThreadActionCardParityUiTest" in res_strings_and_ui["selected_classes"]["shared"], res_strings_and_ui

        # N5: PR touching plurals/ru.json + modifying ONLY a *ScreenshotTest -> screenshot still excluded!
        res_plurals_and_scr = select_tests(
            root,
            [
                ("M", "compose/shared-data/src/commonMain/composeResources/files/plurals/ru.json"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/lounge/LoungeScreenScreenshotTest.kt"),
            ],
        )
        assert res_plurals_and_scr["mode"] == "full", res_plurals_and_scr
        assert res_plurals_and_scr["run_selected_robolectric"] is False, res_plurals_and_scr
        assert res_plurals_and_scr["robolectric_reason"] == "none-selected", res_plurals_and_scr
        assert res_plurals_and_scr["skipped_screenshot_classes"]["shared"] == [
            "build.raft.app.lounge.LoungeScreenScreenshotTest"
        ], res_plurals_and_scr

        # N6: PR deleting a production source + modifying a UI test -> mode=full for JVM AND UI test runs!
        res_del_and_ui = select_tests(
            root,
            [
                ("D", "compose/shared/src/commonMain/kotlin/build/raft/app/lounge/LoungeTabModel.kt"),
                ("M", "compose/shared/src/androidUnitTest/kotlin/build/raft/app/ThreadActionCardParityUiTest.kt"),
            ],
        )
        assert res_del_and_ui["mode"] == "full" and "deleted-production-source" in res_del_and_ui["reason"], res_del_and_ui
        assert res_del_and_ui["run_selected_robolectric"] is True, res_del_and_ui
        assert res_del_and_ui["selected_robolectric_classes"]["shared"] == [
            "build.raft.app.ThreadActionCardParityUiTest"
        ], res_del_and_ui

        # Case O: :androidApp Robolectric test edited directly runs that test + :androidApp smoke only
        res_app_robo = select_tests(
            root,
            [("M", "compose/androidApp/src/test/kotlin/build/raft/app/HostNotificationRoboTest.kt")],
        )
        assert res_app_robo["mode"] == "selected", res_app_robo
        assert res_app_robo["run_selected_robolectric"] is True, res_app_robo
        assert res_app_robo["run_shared_tests"] is False, res_app_robo
        assert res_app_robo["run_android_app_tests"] is True, res_app_robo
        assert res_app_robo["selected_robolectric_classes"]["androidApp"] == [
            "build.raft.app.HostNotificationRoboTest"
        ], res_app_robo
        assert "build.raft.app.HostNotificationRoboTest" in res_app_robo["selected_classes"]["androidApp"], res_app_robo
        assert "build.raft.app.HostSmokeTest" in res_app_robo["selected_classes"]["androidApp"], res_app_robo

        # Case P: write_outputs emits expected GITHUB_OUTPUT keys and files in BOTH mode=selected and mode=full
        out_dir = root / "out-ui"
        gh_out = root / "gh-output.txt"
        write_outputs(res_ui, out_dir, gh_out)
        include_lines = (out_dir / "include-classes.txt").read_text(encoding="utf-8").splitlines()
        allowed_robo_lines = (out_dir / "allowed-robolectric-classes.txt").read_text(encoding="utf-8").splitlines()
        assert ":shared:build.raft.app.lounge.LoungeScreenUiTest" in include_lines, include_lines
        assert ":shared:build.raft.app.lounge.LoungeInheritedUiTest" in include_lines, include_lines
        assert ":shared:build.raft.app.lounge.LoungeScreenUiTest" in allowed_robo_lines, allowed_robo_lines
        assert ":shared:build.raft.app.lounge.LoungeInheritedUiTest" in allowed_robo_lines, allowed_robo_lines
        assert ":shared:build.raft.app.lounge.LoungeScreenTest" not in allowed_robo_lines, allowed_robo_lines
        for excluded_scr in (
            ":shared:build.raft.app.lounge.LoungeScreenScreenshotTest",
            ":shared:build.raft.app.lounge.LoungeCaptureGoldenTest",
            ":shared:build.raft.app.lounge.LoungeRaftScreenshotHelperTest",
        ):
            assert excluded_scr not in include_lines, include_lines
            assert excluded_scr not in allowed_robo_lines, allowed_robo_lines
        gh_kv = dict(line.split("=", 1) for line in gh_out.read_text(encoding="utf-8").splitlines() if "=" in line)
        assert gh_kv["selection_mode"] == "selected", gh_kv
        assert gh_kv["include_classes_file"] == str(out_dir / "include-classes.txt"), gh_kv
        assert gh_kv["allowed_robolectric_classes_file"] == str(out_dir / "allowed-robolectric-classes.txt"), gh_kv
        assert gh_kv["run_selected_robolectric"] == "true", gh_kv
        assert gh_kv["robolectric_reason"] == "selected-within-cap", gh_kv
        assert int(gh_kv["selected_robolectric_count"]) >= 2, gh_kv
        assert int(gh_kv["skipped_screenshot_count"]) == 3, gh_kv
        assert int(gh_kv["selected_jvm_count"]) >= 2, gh_kv

        # P2: write_outputs in mode=full with selected Robolectric leaves include_classes_file empty (so ALL
        # plain JVM tests run) while writing allowed-robolectric-classes.txt for the selected UI tests.
        out_full_dir = root / "out-full-ui"
        gh_full_out = root / "gh-full-output.txt"
        write_outputs(res_plurals_and_ui, out_full_dir, gh_full_out)
        assert (out_full_dir / "include-classes.txt").read_text(encoding="utf-8") == ""
        full_robo_lines = (out_full_dir / "allowed-robolectric-classes.txt").read_text(encoding="utf-8").splitlines()
        assert full_robo_lines == [":shared:build.raft.app.ThreadActionCardParityUiTest"], full_robo_lines
        gh_full_kv = dict(line.split("=", 1) for line in gh_full_out.read_text(encoding="utf-8").splitlines() if "=" in line)
        assert gh_full_kv["selection_mode"] == "full", gh_full_kv
        assert gh_full_kv["include_classes_file"] == "", gh_full_kv
        assert gh_full_kv["allowed_robolectric_classes_file"] == str(out_full_dir / "allowed-robolectric-classes.txt"), gh_full_kv
        assert gh_full_kv["run_selected_robolectric"] == "true", gh_full_kv
        assert gh_full_kv["selected_robolectric_count"] == "1", gh_full_kv

        # P3: write_outputs in mode=full without Robolectric leaves both file outputs empty.
        out_full_none = root / "out-full-none"
        gh_full_none = root / "gh-full-none.txt"
        write_outputs(res_global, out_full_none, gh_full_none)
        gh_none_kv = dict(line.split("=", 1) for line in gh_full_none.read_text(encoding="utf-8").splitlines() if "=" in line)
        assert gh_none_kv["include_classes_file"] == "", gh_none_kv
        assert gh_none_kv["allowed_robolectric_classes_file"] == "", gh_none_kv
        assert gh_none_kv["run_selected_robolectric"] == "false", gh_none_kv

        # Case R: Production change referencing a 0-@Test-class driver helper propagates 1 hop to
        # the @Test class calling that driver, while a broad fixture helper (> PROD_HELPER_MAX_REFS)
        # does not fan out to unrelated tests.
        write(
            "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/ContractStoreStub.kt",
            "package build.raft.app.data\nclass ContractStoreStub { fun tick() {} }\n",
        )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/contract/ContractStoreDrivers.kt",
            "package build.raft.app.contract\n"
            "import build.raft.app.data.ContractStoreStub\n"
            "internal fun driveContractStore(s: ContractStoreStub) { s.tick() }\n",
        )
        write(
            "compose/shared/src/androidUnitTest/kotlin/build/raft/app/contract/ContractStoreCasesTest.kt",
            "package build.raft.app.contract\n"
            "class ContractStoreCasesTest { fun runCase() { driveContractStore(TODO()) } }\n",
        )
        write(
            "compose/shared/src/commonTest/kotlin/build/raft/app/data/BroadContractFixture.kt",
            "package build.raft.app.data\n"
            "internal fun broadContractSupport(s: ContractStoreStub) { s.tick() }\n",
        )
        for idx in range(PROD_HELPER_MAX_REFS + 2):
            write(
                f"compose/shared/src/commonTest/kotlin/build/raft/app/data/BroadFixtureConsumer{idx:02d}Test.kt",
                "package build.raft.app.data\n"
                f"class BroadFixtureConsumer{idx:02d}Test {{ fun t() {{ broadContractSupport(TODO()) }} }}\n",
            )
        res_helper_prop = select_tests(
            root,
            [("M", "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/ContractStoreStub.kt")],
        )
        assert res_helper_prop["mode"] == "selected", res_helper_prop
        assert "build.raft.app.contract.ContractStoreCasesTest" in res_helper_prop["selected_classes"]["shared"], res_helper_prop
        assert "build.raft.app.data.BroadFixtureConsumer00Test" not in res_helper_prop["selected_classes"]["shared"], res_helper_prop

    # Case Q: Workflow & Gradle wiring contract check (against the actual repository files).
    gradle_build = (repo_root / "compose/build.gradle.kts").read_text(encoding="utf-8")
    assert 'raft.unitTest.allowSelectedRobolectric' in gradle_build
    assert 'raft.unitTest.allowedRobolectricClassesFile' in gradle_build
    assert 'raft.unitTest.allowSelectedRobolectric=true requires raft.unitTest.includeClassesFile or raft.unitTest.allowedRobolectricClassesFile' in gradle_build
    assert '(allRobolectric intersect candidateAllowedRobolectric) - screenshotClasses' in gradle_build
    test_yml = (repo_root / ".github/workflows/test.yml").read_text(encoding="utf-8")
    assert '-Praft.unitTest.allowSelectedRobolectric=true' in test_yml
    assert '-Praft.unitTest.allowedRobolectricClassesFile=${ALLOWED_ROBOLECTRIC_CLASSES_FILE}' in test_yml
    assert '-Praft.unitTest.skipScreenshots=true' in test_yml
    assert '-Praft.unitTest.skipRobolectric=true' in test_yml
    assert 'pr_unit_forks=1' in test_yml

    print(
        f"select_changed_tests self-test: PASS "
        f"(verified {len(smoke_map['shared'])} :shared + {len(smoke_map['androidApp'])} :androidApp smoke classes; "
        f"{len(repo_robo_by_mod['shared'] - repo_scr_by_mod['shared'])} :shared + "
        f"{len(repo_robo_by_mod['androidApp'] - repo_scr_by_mod['androidApp'])} :androidApp behavioral Robolectric UI classes; "
        f"{len(repo_scr_by_mod['shared'])} :shared screenshot classes)"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-root", default=".", help="Repository root path")
    parser.add_argument("--changed-status-file", help="File containing `git diff --name-status --no-renames` lines")
    parser.add_argument("--changed-status-b64", help="Base64-encoded `git diff --name-status --no-renames` lines")
    parser.add_argument("--base-ref", help="Git base ref to diff against HEAD (merge-base `base...HEAD`)")
    parser.add_argument("--audit-commit", help="Audit selection and recall against historical commit SHA^..SHA")
    parser.add_argument("--output-dir", help="Directory to write decision.json and include-classes.txt")
    parser.add_argument("--github-output", help="Optional path to append key=value step outputs")
    parser.add_argument(
        "--max-robolectric-classes",
        type=int,
        default=MAX_SELECTED_ROBOLECTRIC_CLASSES,
        help="Maximum selected non-screenshot Robolectric classes to run on ordinary PRs (default: %(default)s)",
    )
    parser.add_argument("--self-test", action="store_true", help="Run built-in self-test")
    args = parser.parse_args()

    repo_root = pathlib.Path(args.repo_root).resolve()
    if args.self_test:
        run_self_test(repo_root)
        return 0

    lines: list[str] = []
    if args.audit_commit:
        out = subprocess.check_output(
            ["git", "-C", str(repo_root), "diff", "--name-status", "--no-renames", f"{args.audit_commit}^..{args.audit_commit}"],
            text=True,
        )
        lines = out.splitlines()
        raw_entries = parse_changed_status_lines(lines)
        # For historical pre-#5683 commits, remap moved compose/shared -> compose/shared-data paths if present on HEAD.
        entries: list[tuple[str, str]] = []
        for s, p in raw_entries:
            if not (repo_root / p).exists() and p.startswith("compose/shared/src/"):
                cand = "compose/shared-data/src/" + p[len("compose/shared/src/"):]
                if (repo_root / cand).exists():
                    p = cand
            entries.append((s, p))
        res = select_tests(repo_root, entries, max_robolectric_classes=args.max_robolectric_classes)
        # Leave-one-out recall check: hide changed test files to see if prod->test graph still catches them.
        prod_only = [(s, p) for s, p in entries if not (classify_source_path(p) and classify_source_path(p)[2])]
        changed_test_paths = [p for s, p in entries if (classify_source_path(p) and classify_source_path(p)[2]) and not s.startswith("D")]
        res_loo = select_tests(repo_root, prod_only, max_robolectric_classes=args.max_robolectric_classes) if prod_only else None
        # Compute how many changed test files' classes are covered by LOO
        loo_covered = 0
        loo_total_tests = 0
        if res_loo and changed_test_paths:
            all_loo_jvm = set(res_loo["selected_classes"]["shared"]) | set(res_loo["selected_classes"]["androidApp"])
            all_loo_robo = (
                set(res_loo["selected_robolectric_classes"]["shared"])
                | set(res_loo["selected_robolectric_classes"]["androidApp"])
            )
            files_idx, by_rel_idx, _, _ = index_repository(repo_root)
            robo_idx: dict[str, set[str]] = {}
            scr_idx: dict[str, set[str]] = {}
            for mod in ("shared", "androidApp"):
                robo_idx[mod], scr_idx[mod] = classify_module_test_classes(
                    [f.code_only for f in files_idx if f.is_test and f.module == mod]
                )
            for tp in changed_test_paths:
                if tp in by_rel_idx:
                    entry_idx = files_idx[by_rel_idx[tp]]
                    mod = entry_idx.module
                    for tc in entry_idx.test_classes:
                        if mod in scr_idx and tc in scr_idx[mod]:
                            continue
                        loo_total_tests += 1
                        if mod in robo_idx and tc in robo_idx[mod]:
                            if tc in all_loo_robo:
                                loo_covered += 1
                        elif res_loo["mode"] == "full" or tc in all_loo_jvm:
                            loo_covered += 1
        print(json.dumps({
            "commit": args.audit_commit,
            "mode": res["mode"],
            "reason": res["reason"],
            "run_selected_robolectric": res.get("run_selected_robolectric", False),
            "robolectric_reason": res.get("robolectric_reason"),
            "selected_robolectric_classes": res.get("selected_robolectric_classes"),
            "stats": res["stats"],
            "run_modules": {
                k: res.get(k) for k in (
                    "run_core_tests", "run_realtime_socket_tests", "run_dictation_core_tests", "run_message_sync_core_tests", "run_ui_cmp_tests",
                    "run_web_container_tests", "run_shared_tests", "run_android_app_tests",
                    "need_socketio_server",
                )
            },
            "loo_mode": res_loo["mode"] if res_loo else None,
            "loo_shared_selected": len(res_loo["selected_classes"]["shared"]) if res_loo else None,
            "loo_recall": f"{loo_covered}/{loo_total_tests}" if loo_total_tests else "n/a",
        }, indent=2))
        return 0

    if args.changed_status_b64 is not None:
        if args.changed_status_b64.strip():
            try:
                decoded = base64.b64decode(args.changed_status_b64.strip()).decode("utf-8")
                lines = decoded.splitlines()
            except Exception:
                lines = ["__CI_CHANGED_PATHS_UNKNOWN__"]
    elif args.changed_status_file:
        p = pathlib.Path(args.changed_status_file)
        if p.is_file():
            lines = p.read_text(encoding="utf-8", errors="ignore").splitlines()
        else:
            lines = ["__CI_CHANGED_PATHS_UNKNOWN__"]
    elif args.base_ref:
        try:
            out = subprocess.check_output(
                ["git", "-C", str(repo_root), "diff", "--name-status", "--no-renames", f"{args.base_ref}...HEAD"],
                text=True,
            )
            lines = out.splitlines()
        except subprocess.CalledProcessError:
            lines = ["__CI_CHANGED_PATHS_UNKNOWN__"]

    entries = parse_changed_status_lines(lines)
    result = select_tests(repo_root, entries, max_robolectric_classes=args.max_robolectric_classes)

    if args.output_dir:
        gh_out = pathlib.Path(args.github_output) if args.github_output else None
        write_outputs(result, pathlib.Path(args.output_dir), gh_out)

    selected_jvm_total = sum(
        len(result.get("selected_jvm_classes", {}).get(mod, ())) for mod in ("shared", "androidApp")
    )
    selected_robo_total = sum(
        len(result.get("selected_robolectric_classes", {}).get(mod, ())) for mod in ("shared", "androidApp")
    )
    candidate_robo_total = int(result.get("stats", {}).get("candidate_robolectric_classes", 0))
    skipped_scr_total = sum(
        len(result.get("skipped_screenshot_classes", {}).get(mod, ())) for mod in ("shared", "androidApp")
    )
    shared_desc = "all" if result["mode"] == "full" else str(len(result["selected_classes"].get("shared", ())))
    android_app_desc = "all" if result["mode"] == "full" else str(len(result["selected_classes"].get("androidApp", ())))
    jvm_desc = "all" if result["mode"] == "full" else str(selected_jvm_total)
    print(
        f"select_changed_tests: mode={result['mode']} reason={result['reason']} "
        f"shared={shared_desc} "
        f"androidApp={android_app_desc} "
        f"jvm={jvm_desc} "
        f"robolectric_ui={selected_robo_total}/{candidate_robo_total}({result.get('robolectric_reason', 'unknown')}) "
        f"skipped_screenshots={skipped_scr_total} "
        f"modules=[core={result.get('run_core_tests', True)},realtime={result.get('run_realtime_socket_tests', True)},"
        f"dictation_core={result.get('run_dictation_core_tests', True)},"
        f"message_sync_core={result.get('run_message_sync_core_tests', True)},"
        f"ui_cmp={result.get('run_ui_cmp_tests', True)},web_container={result.get('run_web_container_tests', True)}] "
        f"socketio={result.get('need_socketio_server', True)}"
    )
    if result.get("run_selected_robolectric"):
        selected_robo_list = [
            f":{mod}:{fqcn}"
            for mod in ("shared", "androidApp")
            for fqcn in result.get("selected_robolectric_classes", {}).get(mod, ())
        ]
        print(f"select_changed_tests: selected non-screenshot Robolectric UI classes ({len(selected_robo_list)}):")
        for item in selected_robo_list:
            print(f"  - {item}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
