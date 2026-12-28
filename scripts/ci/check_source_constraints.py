#!/usr/bin/env python3
"""Incident-born static source constraint (explicit CI gate, NOT a unit test).

Per the test-discipline announcement (#all 2026-07-25, artin-directed): static
constraints live here as an explicit gate with a self-test, instead of being
dressed up as source-grep "contract tests" inside test directories.

Seven constraints remain: check_no_conditional_interaction_state, born from the
1.15.0 release crash on launch, check_native_apple_authentication_services
(task #82: Swift-side Sign in with Apple, which no Android or JVM test covers),
check_no_production_run_blocking (#3823: a main-thread runBlocking on the
auth-session lock deadlocked the app; a hang no unit test can catch reliably),
check_native_safe_test_names (#3845: a comma in a backtick test name broke
the iOS test compile on main, which PR CI does not build),
check_no_strong_invocation_object_return (1.17.1: an NSInvocation object return
read into a strong variable crashed iOS 27.2 at launch; simulators don't crash),
check_no_top_level_or_object_snapshot_state (Hands 25b91174 / #264: a
Compose snapshot state initialized in `<clinit>` off the main thread crashed
Android cold start with `SnapshotKt.readError`), and check_date_time_di_invariants
(dm:@artin:#2 Phase 2A: prevents UI files from bypassing RaftTimeContext DI via
TimeZone.currentSystemDefault/toLocalDateTime, reading LocalRaftPageBaseTimeContextProvider
directly, slicing raw UTC ISO dates, or introducing new `.staticContext()` call sites).
The other "forbid a future pattern" guards were deleted as redundant; behavior
is proven by behavior tests.

Exit codes: 0 = the constraints hold; 1 = violation (fail-closed, including
missing source roots); 2 = usage error.
"""

from __future__ import annotations

import functools
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]


class Violation(Exception):
    pass


IOS_MOBILE_OAUTH_HOST = "compose/iosApp/iosApp/RaftIosMobileOAuthHost.swift"
IOS_MOBILE_OAUTH_SHARED = (
    "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/IosMobileOAuth.kt"
)
AUTH_DATA_SOURCE = "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/AuthDataSource.kt"
IOS_ENTITLEMENTS = "compose/iosApp/iosApp/iosApp.entitlements"
IOS_XCODE_PROJECT = "compose/iosApp/iosApp.xcodeproj/project.pbxproj"


CONDITIONAL_STATE_ROOTS = (
    "compose/designsystem/src/commonMain/kotlin",
    "compose/shared/src/commonMain/kotlin",
)
CONDITIONAL_INTERACTION_STATE = re.compile(
    r"(&&|\|\||\?:)\s*\(?\s*!?\s*"
    r"(raftIs(Pressed|Hovered|Focused)\s*\(|[\w.\[\]()]*\bcollectIs\w+AsState\s*\()"
)


def check_no_conditional_interaction_state(sources: dict[str, str]) -> None:
    """Incident: 1.15.0 (11500007) release crash on launch (CMP 1.12.2 / Kotlin 2.4 / R8).

    `ClassCastException: RaftButtonKt$$ExternalSyntheticLambda9 cannot be cast to
    MutableState` in `collectIsPressedAsState` <- `raftIsPressed` <- `RaftButtonBox`.
    `raftIsPressed/Hovered/Focused` and `collectIs*AsState` `remember` state; placed on the
    right of `&&` / `||` / `?:` they run conditionally, so the remembered slots change when
    `enabled` flips and a slot reads back the wrong object. Hoist the call to a local first.
    """
    for name, text in sources.items():
        match = CONDITIONAL_INTERACTION_STATE.search(text)
        if match:
            line = text.count("\n", 0, match.start()) + 1
            raise Violation(
                f"conditional composable state: {name}:{line} calls "
                f"{match.group(2).strip()}...) behind a short-circuit operator; hoist it "
                "to an unconditional `val isPressed = raftIsPressed(source)` first"
            )


def _conditional_state_sources(root: Path) -> dict[str, str]:
    sources: dict[str, str] = {}
    for rel in CONDITIONAL_STATE_ROOTS:
        base = root / rel
        if not base.is_dir():
            raise Violation(f"conditional composable state: missing source root {rel}")
        for path in sorted(base.rglob("*.kt")):
            sources[str(path.relative_to(root))] = path.read_text(encoding="utf-8")
    if not any("raftIsPressed(" in text for text in sources.values()):
        raise Violation("conditional composable state: scan never reached raftIsPressed")
    return sources


IOS_OBJC_ROOT = "compose/iosApp"
INVOCATION_RETURN = re.compile(r"getReturnValue:\s*&\s*(\w+)")
# Pointers to plain C data are not reference counted.
C_DATA_POINTER = re.compile(r"\b(void|char|u?int\w*|float|double|CGFloat|NSInteger|NSUInteger|BOOL)\s*\*")


def check_no_strong_invocation_object_return(sources: dict[str, str]) -> None:
    """Incident: 1.17.1 (11701001) crash on launch on iOS 27.2 real devices.

    `RaftIosReservedRegionsForKind` read `-[NSInvocation getReturnValue:]` into a `__strong
    NSArray *`. getReturnValue: copies the pointer without retaining it, so ARC released an
    object it never retained and the autorelease pool crashed releasing it again
    (`objc_release` in `objc_autoreleasePoolPop`, none of our frames on the stack). Read an
    object return into an `__unsafe_unretained` variable first, then assign it.
    """
    for name, text in sources.items():
        for match in INVOCATION_RETURN.finditer(text):
            var = match.group(1)
            declarations = list(
                re.finditer(rf"^[ \t]*([^;\n]*?)\b{re.escape(var)}\b\s*(=|;)", text[: match.start()], re.M)
            )
            if not declarations:
                continue
            declared = declarations[-1].group(1)
            is_object = "*" in declared or re.search(r"\bid\b", declared)
            if not is_object or "__unsafe_unretained" in declared or C_DATA_POINTER.search(declared):
                continue
            line = text.count("\n", 0, match.start()) + 1
            raise Violation(
                f"strong NSInvocation object return: {name}:{line} reads getReturnValue: into "
                f"`{declared.strip()} {var}`; read it into an `__unsafe_unretained` variable first"
            )


def _ios_objc_sources(root: Path) -> dict[str, str]:
    base = root / IOS_OBJC_ROOT
    if not base.is_dir():
        raise Violation(f"strong NSInvocation object return: missing source root {IOS_OBJC_ROOT}")
    sources = {
        str(path.relative_to(root)): path.read_text(encoding="utf-8")
        for pattern in ("*.m", "*.mm")
        for path in sorted(base.rglob(pattern))
    }
    if not any("getReturnValue:" in text for text in sources.values()):
        raise Violation("strong NSInvocation object return: scan never reached getReturnValue:")
    return sources


def check_native_apple_authentication_services(
    host: str,
    shared: str,
    auth_data_source: str,
    entitlements: str,
    xcode_project: str,
) -> None:
    """Incident: task #82 (Apple was incorrectly presented as browser OAuth).

    Apple must enter AuthenticationServices' native credential sheet, with the
    PKCE S256 challenge bound as the Apple nonce. Google/GitHub intentionally
    remain on ASWebAuthenticationSession. The entitlement and Xcode capability
    are part of the same structural contract; source alone cannot provision the
    Apple Developer App ID, but dropping either local declaration is always a
    regression.
    """
    native_host_tokens = {
        "ASAuthorizationAppleIDProvider().createRequest()": (
            "create a native Apple ID authorization request"
        ),
        "request.requestedScopes = [.email]": "request the verified email scope",
        "request.nonce = pkce.challenge": "bind Apple identity tokens to the PKCE challenge",
        "ASAuthorizationController(authorizationRequests: [request])": (
            "present through ASAuthorizationController"
        ),
        'result.presentation == "native_apple"': "require the shared native presentation contract",
        "result.authorizationUrl == nil": "reject browser URLs from the native Apple start contract",
        "authorization.credential as? ASAuthorizationAppleIDCredential": (
            "admit only Apple ID credentials"
        ),
        "RaftIosMobileOAuthBridge.shared.completeNativeApple(": (
            "complete native Apple credentials through the typed shared bridge"
        ),
    }
    for token, reason in native_host_tokens.items():
        if token not in host:
            raise Violation(f"task #82 regression: iOS host must {reason}")

    dispatch = re.search(
        r'if normalizedProvider == "apple" \{\s*'
        r'(?P<apple>RaftIosMobileOAuthBridge\.shared\.startNativeApple\(.*?)'
        r'\n\s*\} else \{\s*'
        r'(?P<browser>RaftIosMobileOAuthBridge\.shared\.startBrowser\(.*?)'
        r'\n\s*\}',
        host,
        flags=re.DOTALL,
    )
    if dispatch is None:
        raise Violation(
            "task #82 routing fence missing: Apple must call startNativeApple and "
            "the explicit non-Apple branch must call startBrowser"
        )
    if "startBrowser" in dispatch.group("apple") or "ASWebAuthenticationSession" in dispatch.group("apple"):
        raise Violation(
            "task #82 regression: the Apple dispatch branch must not enter the browser broker"
        )

    browser_allowlists = (
        ("iOS coordinator", shared, "IosBrowserOAuthProviders"),
        ("auth data source", auth_data_source, "BrowserMobileOAuthProviders"),
    )
    for label, source, variable in browser_allowlists:
        provider_match = re.search(
            rf"private val {variable}\s*=\s*setOf\((?P<providers>[^)]*)\)",
            source,
        )
        if provider_match is None:
            raise Violation(f"task #82 anchor missing: {label} browser-provider allowlist is absent")
        providers = set(re.findall(r'"([a-z]+)"', provider_match.group("providers")))
        if providers != {"google", "github"}:
            raise Violation(
                f"task #82 regression: the {label} browser broker must admit exactly "
                f"Google/GitHub, got {sorted(providers)}"
            )

    shared_tokens = {
        'presentation = "native_apple"': "return the native Apple presentation discriminator",
        "suspend fun startNativeApple(": "expose a native Apple start coordinator",
        "suspend fun completeNativeApple(": "expose native Apple credential completion",
        "normalizedProvider !in IosBrowserOAuthProviders": (
            "validate browser starts against the Google/GitHub-only allowlist"
        ),
        "pending.provider !in IosBrowserOAuthProviders || pending.requestToken != null": (
            "prevent custom-URL callbacks from consuming native Apple pending state"
        ),
    }
    for token, reason in shared_tokens.items():
        if token not in shared:
            raise Violation(f"task #82 regression: shared iOS coordinator must {reason}")

    try:
        plist = ET.fromstring(entitlements)
    except ET.ParseError as error:
        raise Violation(f"task #82 iOS entitlements plist is invalid: {error}") from error
    entitlement_dict = plist.find("dict")
    if entitlement_dict is None:
        raise Violation("task #82 iOS entitlements plist has no top-level dict")
    entitlement_children = list(entitlement_dict)
    apple_entitlement = None
    for index, element in enumerate(entitlement_children[:-1]):
        if element.tag == "key" and element.text == "com.apple.developer.applesignin":
            apple_entitlement = entitlement_children[index + 1]
            break
    if (
        apple_entitlement is None
        or apple_entitlement.tag != "array"
        or [value.text for value in apple_entitlement.findall("string")] != ["Default"]
    ):
        raise Violation(
            "task #82 regression: iOS entitlements must declare "
            "com.apple.developer.applesignin = [Default]"
        )

    if not re.search(
        r"com\.apple\.SignInWithApple\s*=\s*\{\s*enabled\s*=\s*1;\s*\};",
        xcode_project,
        flags=re.DOTALL,
    ):
        raise Violation(
            "task #82 regression: the iOS target must keep the Sign in with Apple "
            "SystemCapabilities entry enabled"
        )


# #3823: `runBlocking { authStore.readSession() }` on the main thread parked it forever.
# kotlinx Mutex hands the lock to the next queued waiter and resumes it on that waiter's
# dispatcher; when the waiter is a Main coroutine, the blocked main thread can never run it,
# so the lock is never released. Any runBlocking on a thread that also runs coroutines is the
# same trap, so production source sets may not call it except at the reviewed sites below.
RUN_BLOCKING_SCAN_ROOT = "compose"
# Gradle build logic (buildSrc) runs at build time, not in the app.
RUN_BLOCKING_EXCLUDED_PREFIXES = ("compose/buildSrc/",)
RUN_BLOCKING_CALL = re.compile(r"\brunBlocking\b\s*(?:<[^>]*>\s*)?[({]")

# (file, text of the calling line, reason). Each entry must match exactly one call site, so a
# second runBlocking in an allowlisted file is still a violation, and a stale entry fails too.
RUN_BLOCKING_ALLOWLIST = (
    (
        "compose/androidApp/src/main/java/build/raft/app/RaftApplication.kt",
        "runBlocking {",
        "Application.onCreate before the main looper runs any message: no Main coroutine can be "
        "queued on the auth-session lock yet (see the comment at the call site)",
    ),
    (
        "compose/shared-data/src/jvmCommonMain/kotlin/build/raft/app/data/realtime/SessionRealtimeRepository.kt",
        "runBlocking {",
        "Socket.IO auth-refresh provider; runs only on the dedicated slock-realtime-auth-refresh thread",
    ),
    (
        "compose/androidApp/src/main/java/build/raft/app/shared/RaftReleaseNotesDocumentCache.kt",
        "runBlocking {",
        "release-notes download; runs on WebView's shouldInterceptRequest thread or Dispatchers.IO, "
        "never main, and takes no app lock",
    ),
    (
        "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/RaftSqlDatabase.kt",
        "runBlocking {",
        "inside SQLDelight's thread-confined transaction callback, entered via runOffStoreDispatcher; "
        "the block is synchronous SQL",
    ),
    (
        "compose/shared-data/src/commonMain/kotlin/build/raft/app/resources/RaftStringDesc.kt",
        "runBlocking { getString(environment, stringRes) }",
        "Compose resources string lookup, as CMP's own stringResource does; cached catalog read, "
        "no app lock",
    ),
    (
        "compose/shared-data/src/commonMain/kotlin/build/raft/app/resources/RaftStringDesc.kt",
        "runBlocking { getString(environment, stringRes, *resolvedArgs.toTypedArray()) }",
        "Compose resources formatted string lookup, as CMP's own stringResource does; cached "
        "catalog read, no app lock",
    ),
    (
        "compose/shared-data/src/commonMain/kotlin/build/raft/app/resources/RaftStringDesc.kt",
        "runBlocking { Res.readBytes(",
        "bundled plural-forms file read once per language, the same synchronous resource read as the "
        "string lookups above; no app lock",
    ),
)


def _is_production_kotlin(rel: str) -> bool:
    # Only */src trees are scanned, so Gradle build/ outputs never reach here (and the package
    # path build/raft/... must not be mistaken for one).
    if not rel.endswith(".kt"):
        return False
    if any(rel.startswith(prefix) for prefix in RUN_BLOCKING_EXCLUDED_PREFIXES):
        return False
    parts = rel.split("/")
    if "src" not in parts:
        return False
    source_set = parts[parts.index("src") + 1] if parts.index("src") + 1 < len(parts) else ""
    return "test" not in source_set.lower()


_KOTLIN_NON_NEWLINE_RE = re.compile(r"[^\n]")
_KOTLIN_CODE_TOKEN_RE = re.compile(r'//|/\*|"""|"|\'|\{|\}')
_KOTLIN_STR_TOKEN_RE = re.compile(r'\\|"|\$\{|\n')
_KOTLIN_RAW_TOKEN_RE = re.compile(r'"""|\$\{')
_KOTLIN_BLOCK_COMMENT_TOKEN_RE = re.compile(r"/\*|\*/")
_KOTLIN_STRIP_ALL_CODE_TOKEN_RE = re.compile(r'//|/\*|"""|"')
_KOTLIN_STRIP_ALL_STR_TOKEN_RE = re.compile(r'\\|"')


def _blank_preserving_newlines(segment: str) -> str:
    if "\n" not in segment:
        return " " * len(segment)
    return _KOTLIN_NON_NEWLINE_RE.sub(" ", segment)


@functools.lru_cache(maxsize=4096)
def _kotlin_code_only(text: str) -> str:
    """[text] with comments and string/char literal contents blanked (newlines kept).

    A small Kotlin lexer, so `"*/*"`, `"https://x"` or a raw string holding `/*` is not
    mistaken for a comment. Handles "..." strings with escapes, raw triple-quoted strings,
    `${...}` templates (their code is kept and scanned), char literals, line comments and
    nested block comments (Kotlin allows nesting).
    """
    n = len(text)
    if not _KOTLIN_CODE_TOKEN_RE.search(text):
        return text

    chunks: list[str] = []
    # Each frame: [mode, open-brace depth]; mode is "code", "str" or "raw".
    stack: list[list] = [["code", 0]]
    i = 0
    while i < n:
        frame = stack[-1]
        mode = frame[0]
        if mode == "code":
            match = _KOTLIN_CODE_TOKEN_RE.search(text, i)
            if match is None:
                chunks.append(text[i:])
                break
            start = match.start()
            if start > i:
                chunks.append(text[i:start])
            tok = match.group(0)
            if tok == "//":
                stop = text.find("\n", start)
                stop = n if stop < 0 else stop
                chunks.append(" " * (stop - start))
                i = stop
            elif tok == "/*":
                depth = 1
                j = start + 2
                while j < n and depth > 0:
                    bm = _KOTLIN_BLOCK_COMMENT_TOKEN_RE.search(text, j)
                    if bm is None:
                        j = n
                        break
                    if bm.group(0) == "/*":
                        depth += 1
                    else:
                        depth -= 1
                    j = bm.end()
                chunks.append(_blank_preserving_newlines(text[start:j]))
                i = j
            elif tok == '"""':
                chunks.append('"""')
                stack.append(["raw", 0])
                i = start + 3
            elif tok == '"':
                chunks.append('"')
                stack.append(["str", 0])
                i = start + 1
            elif tok == "'":
                j = start + 1
                if j < n and text[j] == "\\":
                    j += 2
                    while j < n and text[j] not in "'\n":
                        j += 1
                else:
                    j += 1
                if j < n and text[j] == "'":
                    chunks.append("'")
                    chunks.append(_blank_preserving_newlines(text[start + 1 : j]))
                    chunks.append("'")
                    i = j + 1
                else:
                    chunks.append("'")
                    i = start + 1  # not a char literal (stray quote); move on
            elif tok == "{":
                chunks.append("{")
                frame[1] += 1
                i = start + 1
            else:  # "}"
                chunks.append("}")
                if frame[1] == 0 and len(stack) > 1:
                    stack.pop()  # end of a ${...} template
                else:
                    frame[1] -= 1
                i = start + 1
        elif mode == "str":
            match = _KOTLIN_STR_TOKEN_RE.search(text, i)
            if match is None:
                chunks.append(_blank_preserving_newlines(text[i:]))
                break
            start = match.start()
            if start > i:
                chunks.append(" " * (start - i))
            tok = match.group(0)
            if tok == "\\":
                end = min(start + 2, n)
                chunks.append(_blank_preserving_newlines(text[start:end]))
                i = end
            elif tok == '"':
                chunks.append('"')
                stack.pop()
                i = start + 1
            elif tok == "${":
                chunks.append("${")
                stack.append(["code", 0])
                i = start + 2
            else:  # "\n"
                chunks.append("\n")
                stack.pop()  # unterminated; recover at the line end
                i = start + 1
        else:  # raw string
            match = _KOTLIN_RAW_TOKEN_RE.search(text, i)
            if match is None:
                chunks.append(_blank_preserving_newlines(text[i:]))
                break
            start = match.start()
            if start > i:
                chunks.append(_blank_preserving_newlines(text[i:start]))
            tok = match.group(0)
            if tok == '"""':
                j = start + 3
                while j < n and text[j] == '"':
                    j += 1
                chunks.append(text[start:j])
                stack.pop()
                i = j
            else:  # "${"
                chunks.append("${")
                stack.append(["code", 0])
                i = start + 2
    return "".join(chunks)


def _run_blocking_call_sites(text: str) -> list[tuple[int, str]]:
    # Matched over the whole code-only text, not per line: `runBlocking` with its `{` / `(` on
    # the next line is still a call. Reported at the line holding `runBlocking`.
    sites: list[tuple[int, str]] = []
    raw_lines = text.split("\n")
    code = _kotlin_code_only(text)
    code_lines = code.split("\n")
    for match in RUN_BLOCKING_CALL.finditer(code):
        number = code.count("\n", 0, match.start()) + 1
        if code_lines[number - 1].lstrip().startswith("import "):
            continue
        sites.append((number, raw_lines[number - 1].strip()))
    return sites


def check_no_production_run_blocking(
    sources: dict[str, str],
    allowlist: tuple[tuple[str, str, str], ...] = RUN_BLOCKING_ALLOWLIST,
) -> None:
    """Incident #3823 (ANR, 1.15.4): runBlocking on the main thread waiting on the auth lock."""
    for path, _pattern, reason in allowlist:
        if not reason.strip():
            raise Violation(f"runBlocking allowlist entry for {path} has no reason")
    matched = [0] * len(allowlist)
    for name in sorted(sources):
        for line, code in _run_blocking_call_sites(sources[name]):
            hits = [
                index
                for index, (path, pattern, _reason) in enumerate(allowlist)
                if path == name and pattern in code
            ]
            if not hits:
                raise Violation(
                    f"runBlocking in production code: {name}:{line} `{code}`. Use a coroutine "
                    "scope (lifecycleScope / viewModelScope / a provided scope) or suspend through "
                    "to the caller; runBlocking on the main thread can deadlock on the "
                    "auth-session lock, see #3823. A read of the session from synchronous host "
                    "code can use KeyValueAuthSessionStore.readCommittedSessionSnapshot(). Only if "
                    "this provably never runs on a thread that runs coroutines, add it to "
                    "RUN_BLOCKING_ALLOWLIST in scripts/ci/check_source_constraints.py with the reason."
                )
            for index in hits:
                matched[index] += 1
    for (path, pattern, _reason), count in zip(allowlist, matched):
        if count != 1:
            raise Violation(
                f"runBlocking allowlist entry {path} `{pattern}` matches {count} call sites; "
                "each entry must match exactly one (remove a stale entry, or make it specific)"
            )


def _production_kotlin_sources(root: Path) -> dict[str, str]:
    base = root / RUN_BLOCKING_SCAN_ROOT
    if not base.is_dir():
        raise Violation(f"runBlocking scan: missing source root {RUN_BLOCKING_SCAN_ROOT}")
    sources: dict[str, str] = {}
    for module_src in sorted(base.glob("*/src")) + sorted(base.glob("*/*/src")):
        for path in sorted(module_src.rglob("*.kt")):
            rel = str(path.relative_to(root))
            if _is_production_kotlin(rel):
                sources[rel] = path.read_text(encoding="utf-8").replace("\r\n", "\n")
    if not any("/src/commonMain/" in name for name in sources) or not any(
        "/androidApp/src/main/" in name for name in sources
    ):
        raise Violation("runBlocking scan never reached commonMain and androidApp/src/main")
    return sources


NATIVE_TEST_SOURCE_SETS = ("commonTest", "iosTest", "nativeTest", "appleTest")
BACKTICK_FUNCTION_NAME = re.compile(r"\bfun\s+`([^`\n]+)`")
# Kotlin/Native rejects these in identifiers ("Name contains illegal characters"); the JVM
# accepts some of them (a comma), so a JVM-only PR CI run passes and main's iOS compile fails.
NATIVE_ILLEGAL_NAME_CHARACTERS = frozenset(".,;:/\\[]<>()\"")


def check_native_safe_test_names(sources: dict[str, str]) -> None:
    """#3845: a backtick test name the iOS compiler rejects breaks main, not the PR."""
    for name in sorted(sources):
        for match in BACKTICK_FUNCTION_NAME.finditer(sources[name]):
            bad = sorted(set(match.group(1)) & NATIVE_ILLEGAL_NAME_CHARACTERS)
            if bad:
                line = sources[name].count("\n", 0, match.start()) + 1
                raise Violation(
                    f"test name with characters Kotlin/Native rejects ({' '.join(bad)}): "
                    f"{name}:{line} `{match.group(1)}`. Shared tests also compile for iOS, "
                    "which PR CI does not build; reword the name without them."
                )


def _native_test_sources(root: Path) -> dict[str, str]:
    sources: dict[str, str] = {}
    for source_set in NATIVE_TEST_SOURCE_SETS:
        for base in sorted((root / "compose").glob(f"*/src/{source_set}")):
            for path in sorted(base.rglob("*.kt")):
                sources[str(path.relative_to(root))] = path.read_text(encoding="utf-8")
    if not any("/src/commonTest/" in name for name in sources):
        raise Violation("test-name scan never reached a commonTest source set")
    return sources


# task #256: a null agent-status resolution means Unknown, but the label-facing
# resolver substitutes a placeholder built with Presence.Offline, whose colour maps
# to PresenceOffline. Feeding that to a dot makes an unknown agent look offline.
# The defect reappeared three times in one file with three different spellings
# (elvis to the offline colour, constructing a grey-equivalent state, and reading
# .color straight off the non-null resolver), so the contract in the resolver's
# KDoc is not enough on its own: a comment is guarded by the same thing it failed
# to guard, i.e. someone reading it.
#
# LIMITATION, stated on purpose: this is a NAME-based check. It catches the
# label-facing bindings as currently named. A new binding name for the same
# non-null resolution would slip past it; the durable fix is a return type that
# has no .color to read.
LABEL_FACING_STATUS_BINDINGS = (
    "statusDisplayState",
    "statusIndicatorState",
    "agentStatusIndicatorState",
    "agentStatusDisplayState",
)


TOP_LEVEL_SNAPSHOT_STATE_ROOTS = (
    "compose/core/src/commonMain/kotlin",
    "compose/designsystem/src/commonMain/kotlin",
    "compose/shared-data/src/commonMain/kotlin",
    "compose/shared/src/commonMain/kotlin",
    "compose/ui-cmp/src/commonMain/kotlin",
)
SNAPSHOT_STATE_CALL = re.compile(
    r"\b(?:mutable(?:State|StateMap|StateList|StateSet|IntState|LongState|FloatState|DoubleState)Of|"
    r"derivedStateOf|SnapshotState(?:List|Map|Set))\b"
)
# Only strictly verified Main-thread-only UI token / theme objects may keep process-wide snapshot
# state (for non-@Composable style getters like RaftType.*). Every entry must pin one exact line
# and state why off-main-thread first initialization cannot occur.
ALLOWED_TOP_LEVEL_OR_OBJECT_SNAPSHOT_STATES: tuple[tuple[str, str, str], ...] = (
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/RaftDesignTokens.kt",
        "var scale by mutableStateOf(DesignSystemScale.Compact)",
        "Main-only UI typography scale read by non-@Composable RaftType getters; RaftAppTypeScale is a dedicated object touched only from composition",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/RaftTextRendering.kt",
        "var localeList: LocaleList by mutableStateOf(raftUiTextLocaleList(lastAppLocale) { lastSystemTags })",
        "Main-only UI text-rendering locale read by non-@Composable TextStyle.withRaftTextRendering; RaftUiTextLocaleState is a dedicated object touched only from composition/lifecycle",
    ),
    (
        "compose/designsystem/src/commonMain/kotlin/build/raft/designsystem/components/RaftTextFieldState.kt",
        "var trace: RaftTextInputTrace? by mutableStateOf(null)",
        "Main-only design-system text input diagnostics hook touched only from BasicTextField composition and Settings diagnostics toggle",
    ),
    (
        "compose/designsystem/src/commonMain/kotlin/build/raft/designsystem/theme/RaftScale.kt",
        "var current: RaftPointerInput by mutableStateOf(raftPlatformInitialPointerInput())",
        "Main-only design-system pointer input tracker touched only from RaftTheme composition, pointer input, and iOS main-thread launch hook",
    ),
)
_DECL_START_RE = re.compile(
    r"^(?:@[A-Za-z0-9_.]+(?:\([^)]*\))?\s+)*"
    r"(?:(?:public|internal|private|protected|actual|expect|data|open|abstract|final|sealed|value|inline|noinline|crossinline|reified|annotation|enum|const|override|suspend|operator|infix|tailrec|external)\s+)*"
    r"(companion\s+object|(?!object\s*:)object|class|interface|fun)\b(?:\s+([A-Za-z0-9_]+))?"
)
_NEW_MEMBER_START_RE = re.compile(
    r"^(?:@[A-Za-z0-9_.]+(?:\([^)]*\))?\s+)*"
    r"(?:(?:public|internal|private|protected|actual|expect|data|open|abstract|final|sealed|value|inline|annotation|enum|const|override|suspend|operator|infix|tailrec|external|lateinit)\s+)*"
    r"(?:val|var|fun|class|interface|companion\s+object|(?!object\s*:)object|init|constructor)\b"
)
_REMEMBER_CALL_RE = re.compile(r"\bremember(?:Saveable)?\s*(?:\(|\{)")
_GETTER_RE = re.compile(r"\bget\s*\(\s*\)\s*(?:=|\{)")
_LAZY_PROP_RE = re.compile(r"\bby\s+lazy\b.*\{")
_INIT_BLOCK_RE = re.compile(r"^init\b.*\{")
_ANON_OBJECT_RE = re.compile(r"^object\s*:")


def _top_level_or_object_snapshot_state_matches(text: str) -> list[tuple[int, str, str]]:
    """Return `(line_no, scope_label, raw_line)` for snapshot-state factories initialized at top
    level or directly inside an `object` / `companion object` body (including `by lazy { ... }`
    and `object` `init { ... }`, but not inside a `class`, `fun`, custom `get()`, or `remember`).
    """
    code_lines = _kotlin_code_only(text).splitlines()
    raw_lines = text.splitlines()
    stack: list[tuple[str, str, int]] = []
    depth = 0
    pending_decl: tuple[str, str] | None = None
    expr_fun_depth: int | None = None
    getter_depth: int | None = None
    hits: list[tuple[int, str, str]] = []

    for idx, (code_line, raw_line) in enumerate(zip(code_lines, raw_lines), 1):
        stripped = code_line.strip()
        is_fun_decl_line = False
        is_getter_line = False
        same_line_object_scope: str | None = None

        if stripped and not stripped.startswith("import ") and not stripped.startswith("package "):
            if expr_fun_depth is not None and (
                depth < expr_fun_depth
                or (
                    depth == expr_fun_depth
                    and _NEW_MEMBER_START_RE.match(stripped)
                    and not _ANON_OBJECT_RE.match(stripped)
                )
            ):
                expr_fun_depth = None
            if getter_depth is not None and (
                depth < getter_depth
                or (
                    depth == getter_depth
                    and _NEW_MEMBER_START_RE.match(stripped)
                    and not _GETTER_RE.match(stripped)
                )
            ):
                getter_depth = None

            pre_in_top_level = depth == 0
            pre_in_object_body = (
                bool(stack)
                and stack[-1][0] in ("object", "companion object", "lazy", "init")
                and stack[-1][2] == depth
            )
            if pre_in_top_level:
                pre_scope_label = "top-level"
            elif pre_in_object_body:
                pre_scope_label = (
                    stack[-1][1]
                    if stack[-1][0] in ("lazy", "init")
                    else f"{stack[-1][0]} {stack[-1][1]}".strip()
                )
            else:
                pre_scope_label = ""

            decl = _DECL_START_RE.match(stripped)
            if decl:
                kind = re.sub(r"\s+", " ", decl.group(1))
                name = decl.group(2) or ""
                is_fun_decl_line = kind == "fun"
                if "{" in stripped:
                    if kind in ("object", "companion object"):
                        same_line_object_scope = f"{kind} {name}".strip()
                    stack.append((kind, name, depth + 1))
                    pending_decl = None
                elif kind == "fun" and "=" in stripped:
                    pending_decl = None
                    expr_fun_depth = depth
                elif kind in ("object", "companion object", "class", "interface", "fun"):
                    pending_decl = (kind, name)
            else:
                if pending_decl is not None:
                    if pending_decl[0] == "fun" and "=" in stripped:
                        is_fun_decl_line = True
                        if "{" in stripped:
                            stack.append(("fun", pending_decl[1], depth + 1))
                        else:
                            expr_fun_depth = depth
                        pending_decl = None
                    elif re.match(
                        r"^(?:(?:public|internal|private|protected|override|const|lateinit)\s+)*(?:val|var|init|constructor)\b",
                        stripped,
                    ):
                        pending_decl = None
                    elif "{" in stripped:
                        if pending_decl[0] in ("object", "companion object"):
                            same_line_object_scope = f"{pending_decl[0]} {pending_decl[1]}".strip()
                        stack.append((pending_decl[0], pending_decl[1], depth + 1))
                        pending_decl = None

                if _GETTER_RE.search(stripped):
                    is_getter_line = True
                    if "{" in stripped:
                        stack.append(("getter", "", depth + 1))
                    elif "=" in stripped:
                        getter_depth = depth
                elif (pre_in_top_level or pre_in_object_body) and _LAZY_PROP_RE.search(stripped):
                    owner = "top-level lazy" if pre_in_top_level else f"{pre_scope_label} lazy".strip()
                    same_line_object_scope = owner
                    stack.append(("lazy", owner, depth + 1))
                elif pre_in_object_body and _INIT_BLOCK_RE.match(stripped):
                    owner = f"{pre_scope_label} init".strip()
                    same_line_object_scope = owner
                    stack.append(("init", owner, depth + 1))

            if (
                not is_fun_decl_line
                and not is_getter_line
                and expr_fun_depth is None
                and getter_depth is None
                and SNAPSHOT_STATE_CALL.search(stripped)
                and not _REMEMBER_CALL_RE.search(stripped)
                and not _GETTER_RE.search(stripped)
            ):
                if same_line_object_scope is not None and not re.search(r"\bfun\b", stripped):
                    hits.append((idx, same_line_object_scope, raw_line.strip()))
                elif pre_in_top_level or pre_in_object_body:
                    hits.append((idx, pre_scope_label, raw_line.strip()))

        depth += code_line.count("{") - code_line.count("}")
        if depth < 0:
            depth = 0
        while stack and stack[-1][2] > depth:
            stack.pop()
        if expr_fun_depth is not None and depth < expr_fun_depth:
            expr_fun_depth = None
        if getter_depth is not None and depth < getter_depth:
            getter_depth = None

    return hits


def check_no_top_level_or_object_snapshot_state(
    sources: dict[str, str],
    allowlist: tuple[tuple[str, str, str], ...] = ALLOWED_TOP_LEVEL_OR_OBJECT_SNAPSHOT_STATES,
) -> None:
    """Incident: Hands 25b91174 / PR #5293 / #proj-mobile:#264 cold-start `SnapshotKt.readError`.

    A Compose snapshot state (`mutableStateOf` / `mutableStateMapOf` / `mutable*StateOf`) created at
    top level or inside an `object` / `companion object` is initialized lazily in `<clinit>`. If a
    background thread triggers `<clinit>` while the main thread Recomposer holds an open
    `MutableSnapshot`, reading that state on the main thread crashes with `SnapshotKt.readError`.
    Use `MutableStateFlow` + `@Composable collectAsState()` (or a non-snapshot `State` for
    constants) instead.
    """
    allowed_by_file: dict[str, list[tuple[str, str]]] = {}
    matched_entries: set[tuple[str, str]] = set()
    for path, snippet, reason in allowlist:
        if not reason.strip():
            raise Violation(f"top-level snapshot-state allowlist entry for {path} is missing a reason")
        allowed_by_file.setdefault(path, []).append((snippet, reason))

    for name in sorted(sources):
        hits = _top_level_or_object_snapshot_state_matches(sources[name])
        entries = allowed_by_file.get(name, [])
        for line_no, scope, raw_line in hits:
            matching = [snippet for snippet, _ in entries if snippet in raw_line]
            if len(matching) == 1:
                key = (name, matching[0])
                if key in matched_entries:
                    raise Violation(
                        f"top-level/object snapshot state allowlist matched more than once in "
                        f"{name}:{line_no} ({scope}): {raw_line}"
                    )
                matched_entries.add(key)
            else:
                raise Violation(
                    f"top-level/object Compose snapshot state: {name}:{line_no} ({scope}) "
                    f"initializes `{raw_line}`. Back process-wide state with MutableStateFlow + "
                    "`@Composable collectAsState()` (or a non-snapshot State for constants) to "
                    "prevent cold-start SnapshotKt.readError crashes (Hands 25b91174 / #264)."
                )

    for path, snippet, _ in allowlist:
        if (path, snippet) not in matched_entries:
            raise Violation(
                f"stale top-level/object snapshot-state allowlist entry: {path} ({snippet!r}) "
                "no longer matches any violation; remove it from ALLOWED_TOP_LEVEL_OR_OBJECT_SNAPSHOT_STATES"
            )


def _top_level_snapshot_state_sources(root: Path) -> dict[str, str]:
    sources: dict[str, str] = {}
    for rel in TOP_LEVEL_SNAPSHOT_STATE_ROOTS:
        base = root / rel
        if not base.is_dir():
            raise Violation(f"top-level/object snapshot state: missing source root {rel}")
        for path in sorted(base.rglob("*.kt")):
            sources[str(path.relative_to(root))] = path.read_text(encoding="utf-8")
    if not any("RaftDisplayPreferenceRuntime" in text for text in sources.values()):
        raise Violation("top-level/object snapshot state: scan never reached RaftDisplayPreferenceRuntime")
    return sources


DATE_TIME_DI_SCAN_ROOT = "compose/shared/src/commonMain/kotlin"
DATE_TIME_DI_UI_PREFIX = "compose/shared/src/commonMain/kotlin/build/raft/app/"
DATE_TIME_DI_NON_UI_PREFIXES = (
    "compose/shared/src/commonMain/kotlin/build/raft/app/data/",
)
DATE_TIME_DI_LIVE_CONTEXT_FILE = (
    "compose/shared/src/commonMain/kotlin/build/raft/app/RaftLiveTimeContext.kt"
)
SYSTEM_ZONE_OR_LOCAL_DATETIME_RE = re.compile(
    r"\bTimeZone\.currentSystemDefault\s*\(|\.\s*toLocalDateTime\s*\("
)
DIRECT_PAGE_BASE_PROVIDER_READ_RE = re.compile(
    r"\bLocalRaftPageBaseTimeContextProvider\s*\.\s*current\b"
)
RAW_ISO_DATE_SLICE_RE = re.compile(
    r"\.\s*(?:substringBefore\s*\(\s*(?:'T'|\"T\")\s*\)|"
    r"take\s*\(\s*10\s*\)\s*\??\.\s*split\s*\(\s*(?:'-'|\"-\")\s*\))"
)
STATIC_TIME_CONTEXT_CALL_RE = re.compile(r"\.\s*staticContext\s*\(")

# Exact remaining `.staticContext()` call counts pending Phase 2C retirement (dm:@artin:#2).
# Adding a new caller fails CI; removing callers in Phase 2C must shrink/remove entries here.
ALLOWED_STATIC_TIME_CONTEXT_SITES: tuple[tuple[str, int, str], ...] = (
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/assistant/AssistantPage.kt",
        1,
        "Phase 2C: AssistantPage fallback timeContext pending live provider migration",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/settings/SettingsHomePage.kt",
        1,
        "Phase 2C: SettingsHomePage threadTimeContext fallback pending staticContext retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadPage.kt",
        5,
        "Phase 2C: ThreadPage staticContext fallbacks pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadRouteBannerSubtrees.kt",
        1,
        "Phase 2C: ThreadRouteBannerSubtrees staticContext pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadRouteDialogs.kt",
        1,
        "Phase 2C: ThreadRouteDialogs staticContext fallback pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadRouteEventHandler.kt",
        1,
        "Phase 2C: ThreadRouteEventHandler staticContext pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadRouteEventHandlerActions.kt",
        1,
        "Phase 2C: ThreadRouteEventHandlerActions staticContext pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadSettingsLinks.kt",
        2,
        "Phase 2C: ThreadSettingsLinks staticContext fallbacks (moved from ThreadPage) pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadTabContent.kt",
        1,
        "Phase 2C: ThreadTabContent staticContext pending Phase 2C retirement",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadTaskConversationHead.kt",
        2,
        "Phase 2C: ThreadTaskConversationHead staticContext fallbacks (moved from ThreadPage) pending Phase 2C retirement",
    ),
)


def _is_date_time_di_ui_file(rel: str) -> bool:
    return rel.startswith(DATE_TIME_DI_UI_PREFIX) and not any(
        rel.startswith(prefix) for prefix in DATE_TIME_DI_NON_UI_PREFIXES
    )


def check_date_time_di_invariants(
    sources: dict[str, str],
    static_context_allowlist: tuple[tuple[str, int, str], ...] = ALLOWED_STATIC_TIME_CONTEXT_SITES,
) -> None:
    """Incident: dm:@artin:#2 Date/Time DI & formatting regressions (raw ISO leaks, UTC date
    slicing, ignored 12h/24h preference, and bypassed RaftTimeContext DI).

    Enforces four invariants across `compose/shared/src/commonMain`:
    1. UI files must not call `TimeZone.currentSystemDefault()` or `.toLocalDateTime(` directly
       (format through `RaftTimeContext` / `currentRaftEffectiveDateTimeContext()` instead).
    2. Only `RaftLiveTimeContext.kt` (`currentRaftTimeContextProvider`) may read
       `LocalRaftPageBaseTimeContextProvider.current`.
    3. UI files must not slice raw UTC ISO dates via `.substringBefore('T')` or `.take(10).split('-')`.
    4. `.staticContext()` calls are pinned to the exact remaining Phase 2C allowlist so no new
       dayless contexts can be introduced.
    """
    expected_static_counts: dict[str, int] = {}
    for path, count, reason in static_context_allowlist:
        if count <= 0:
            raise Violation(f"date/time DI staticContext allowlist entry for {path} must have count > 0")
        if not reason.strip():
            raise Violation(f"date/time DI staticContext allowlist entry for {path} is missing a reason")
        if path in expected_static_counts:
            raise Violation(f"duplicate date/time DI staticContext allowlist entry for {path}")
        expected_static_counts[path] = count

    observed_static_counts: dict[str, int] = {}
    live_base_reads_in_owner = 0

    for name in sorted(sources):
        text = sources[name]
        code = _kotlin_code_only(text)
        is_ui = _is_date_time_di_ui_file(name)

        if is_ui:
            for match in SYSTEM_ZONE_OR_LOCAL_DATETIME_RE.finditer(code):
                line = code.count("\n", 0, match.start()) + 1
                raise Violation(
                    f"date/time DI violation: {name}:{line} calls `{match.group(0).strip()}` in UI code; "
                    "format dates/times through RaftTimeContext (currentRaftDateTimeContext / "
                    "currentRaftEffectiveDateTimeContext) so local timezone and 12h/24h preferences apply."
                )

            for match in RAW_ISO_DATE_SLICE_RE.finditer(text):
                # _kotlin_code_only preserves 1:1 indices and blanks comments and string/char interiors.
                # Require the leading '.' and method name to remain live code (not inside a comment/string).
                if code[match.start()] != ".":
                    continue
                line = text.count("\n", 0, match.start()) + 1
                raise Violation(
                    f"date/time DI violation: {name}:{line} slices raw UTC ISO date with "
                    f"`{match.group(0).strip()}`; format local dates through RaftTimeContext instead."
                )

        for match in DIRECT_PAGE_BASE_PROVIDER_READ_RE.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            if name == DATE_TIME_DI_LIVE_CONTEXT_FILE:
                live_base_reads_in_owner += 1
            else:
                raise Violation(
                    f"date/time DI violation: {name}:{line} reads LocalRaftPageBaseTimeContextProvider.current "
                    "directly; use currentRaftTimeContextProvider / currentRaftDateTimeContext / "
                    "currentRaftTimeContext instead."
                )

        static_matches = list(STATIC_TIME_CONTEXT_CALL_RE.finditer(code))
        if static_matches:
            observed_static_counts[name] = len(static_matches)
            if name not in expected_static_counts:
                first_line = code.count("\n", 0, static_matches[0].start()) + 1
                raise Violation(
                    f"date/time DI violation: {name}:{first_line} introduces a new `.staticContext()` call; "
                    "use `timeContextProvider.dateContext` or `currentRaftDateTimeContext` instead."
                )
            if len(static_matches) > expected_static_counts[name]:
                last_line = code.count("\n", 0, static_matches[-1].start()) + 1
                raise Violation(
                    f"date/time DI violation: {name}:{last_line} has {len(static_matches)} `.staticContext()` "
                    f"calls (allowlist pins {expected_static_counts[name]} pending Phase 2C)."
                )

    if DATE_TIME_DI_LIVE_CONTEXT_FILE in sources and live_base_reads_in_owner != 1:
        raise Violation(
            f"date/time DI violation: expected exactly 1 LocalRaftPageBaseTimeContextProvider.current "
            f"read in {DATE_TIME_DI_LIVE_CONTEXT_FILE}, found {live_base_reads_in_owner}"
        )

    for path, expected in expected_static_counts.items():
        actual = observed_static_counts.get(path, 0)
        if actual != expected:
            raise Violation(
                f"stale date/time DI staticContext allowlist entry: {path} expected {expected} "
                f"call site(s), found {actual}; update ALLOWED_STATIC_TIME_CONTEXT_SITES"
            )


def _date_time_di_sources(root: Path) -> dict[str, str]:
    base = root / DATE_TIME_DI_SCAN_ROOT
    if not base.is_dir():
        raise Violation(f"date/time DI scan: missing source root {DATE_TIME_DI_SCAN_ROOT}")
    sources = {
        str(path.relative_to(root)): path.read_text(encoding="utf-8").replace("\r\n", "\n")
        for path in sorted(base.rglob("*.kt"))
    }
    if DATE_TIME_DI_LIVE_CONTEXT_FILE not in sources:
        raise Violation(f"date/time DI scan never reached {DATE_TIME_DI_LIVE_CONTEXT_FILE}")
    return sources


PREFIX_GATED_REFUSAL_RE = re.compile(r"\bchannelConversionServerWords\b")


def check_server_refusal_surface_invariants(sources: dict[str, str]) -> None:
    """Enforce #proj-mobile:#319 PR1 refusal-surface invariant on production Kotlin sources:
    Never reintroduce the prefix-gated `channelConversionServerWords` helper; route refusals
    through `resolveServerRefusal`.
    """
    for name, text in sorted(sources.items()):
        code = _kotlin_code_only(text)
        for match in PREFIX_GATED_REFUSAL_RE.finditer(code):
            line = code.count("\n", 0, match.start()) + 1
            raise Violation(
                f"server-refusal invariant violation (#proj-mobile:#319): {name}:{line} uses removed "
                f"prefix-gated helper `{match.group(0)}`; route through `resolveServerRefusal` instead."
            )


DESKTOP_WRY_GATEWAY_FILE = (
    "compose/shared/src/desktopMain/kotlin/build/raft/app/RaftDesktopWryGateway.kt"
)
DESKTOP_WRY_DIRECT_REF_RE = re.compile(
    r"\b(?:WryWebViewPanel|io\.github\.kdroidfilter\.webview\.wry)\b"
)
# WryWebViewPanel's command methods bounce back onto the AWT EDT via SwingUtilities.invokeLater
# before calling `_dispatch_sync_f` onto macOS Thread 0, and its query/eval methods block the
# caller directly. Even inside RaftDesktopWryGateway.kt, call only top-level UniFFI functions
# on the off-EDT worker thread, never these methods on `panel`.
DESKTOP_WRY_PANEL_BLOCKING_CALL_RE = re.compile(
    r"\bpanel\s*\??\.\s*(?:loadUrl|loadHtml|goBack|goForward|reload|stopLoading|"
    r"requestWebViewFocus|openDevTools|closeDevTools|clearCookiesForUrl|clearAllCookies|"
    r"setCookie|evaluateJavaScript|isLoading|getTitle|canGoBack|canGoForward|"
    r"drainIpcMessages|getCurrentUrl)\s*\("
)


def check_desktop_wry_off_edt_gateway(sources: dict[str, str]) -> None:
    """Incident: #wg-mobile-sync:bf308ade macOS Compose Desktop Chinese IME & live-resize freeze.

    macOS Thread 0 synchronously waits on the AWT EDT during IME (`firstRectForCharacterRange`)
    and window live-resize. Calling `WryWebViewPanel` or `io.github.kdroidfilter.webview.wry.*`
    from the AWT EDT triggers `_dispatch_sync_f` onto macOS Thread 0 -> instant AB-BA deadlock.
    All production Wry references must stay confined to `RaftDesktopWryGateway.kt`, which routes
    blocking native calls onto a dedicated off-EDT worker and strips `WryWebViewPanel`'s built-in
    EDT-blocking mouse focus listener.
    """
    if DESKTOP_WRY_GATEWAY_FILE not in sources:
        raise Violation(
            f"desktop Wry off-EDT gateway missing (fail-closed): {DESKTOP_WRY_GATEWAY_FILE}"
        )
    for name, text in sorted(sources.items()):
        code = _kotlin_code_only(text)
        if name == DESKTOP_WRY_GATEWAY_FILE:
            for match in DESKTOP_WRY_PANEL_BLOCKING_CALL_RE.finditer(code):
                line = code.count("\n", 0, match.start()) + 1
                raise Violation(
                    f"desktop Wry EDT-deadlock violation: {name}:{line} calls `{match.group(0).strip()}` "
                    "on WryWebViewPanel (which runs or bounces `_dispatch_sync_f` onto AWT EDT); "
                    "invoke the top-level UniFFI function on RaftDesktopWryWorker instead."
                )
            if "replaceBlockingFocusMouseListener" not in code:
                raise Violation(
                    f"desktop Wry EDT-deadlock violation: {name} must strip WryWebViewPanel's "
                    "EDT-blocking mouse focus listener via replaceBlockingFocusMouseListener"
                )
            continue
        match = DESKTOP_WRY_DIRECT_REF_RE.search(code)
        if match:
            line = code.count("\n", 0, match.start()) + 1
            raise Violation(
                f"desktop Wry off-EDT gateway violation: {name}:{line} references "
                f"`{match.group(0)}` outside {DESKTOP_WRY_GATEWAY_FILE}; route all Wry native "
                "calls through RaftDesktopWryGateway / RaftDesktopWryBridge."
            )


FRESHNESS_LIVE_CATCH_UP_DECL_FILE = (
    "compose/shared/src/commonMain/kotlin/build/raft/app/thread/RaftLiveCatchUp.kt"
)
FRESHNESS_GATE_DECL_FILE = (
    "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/RaftFreshnessSignal.kt"
)
# Ratchet allowlist of legacy page-owned RaftLiveCatchUpEffect sites (#wg-mobile-feedback:#274).
# All legacy sites migrated to store-owned / sync/changes freshness; never add new sites.
FRESHNESS_LIVE_CATCH_UP_ALLOWLIST: tuple[tuple[str, int, str], ...] = ()
# Ratchet allowlist of legacy RaftFreshnessGate sites not yet passing trackOutcome = true (#273/#274).
# All RaftFreshnessGate sites now pass trackOutcome = true; never add new untracked sites.
FRESHNESS_GATE_UNTRACKED_ALLOWLIST: tuple[tuple[str, int, str], ...] = ()

FRESHNESS_LIVE_CATCH_UP_CALL_RE = re.compile(r"\bRaftLiveCatchUpEffect\s*\(")
FRESHNESS_GATE_CALL_RE = re.compile(r"\bRaftFreshnessGate\s*\(")
FRESHNESS_TRACK_OUTCOME_TRUE_RE = re.compile(r"\btrackOutcome\s*=\s*true\b")


def _extract_balanced_parens(code: str, open_paren_index: int) -> str:
    """Return the argument slice inside balanced parentheses starting at open_paren_index."""
    depth = 0
    for idx in range(open_paren_index, len(code)):
        ch = code[idx]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return code[open_paren_index + 1 : idx]
    return code[open_paren_index + 1 :]


def _validate_ratchet_allowlist(
    allowlist: tuple[tuple[str, int, str], ...],
    label: str,
) -> dict[str, int]:
    expected: dict[str, int] = {}
    for rel, count, reason in allowlist:
        if not reason.strip():
            raise Violation(f"{label} allowlist entry for {rel} has an empty reason")
        if count <= 0:
            raise Violation(f"{label} allowlist entry for {rel} must have count > 0, got {count}")
        if rel in expected:
            raise Violation(f"{label} allowlist has duplicate path {rel}")
        expected[rel] = count
    return expected


def check_freshness_by_default_invariants(
    sources: dict[str, str],
    live_catch_up_allowlist: tuple[tuple[str, int, str], ...] = FRESHNESS_LIVE_CATCH_UP_ALLOWLIST,
    untracked_gate_allowlist: tuple[tuple[str, int, str], ...] = FRESHNESS_GATE_UNTRACKED_ALLOWLIST,
) -> None:
    """Incident: #wg-mobile-feedback:#273/#274 (Freshness by Default).

    1. No new page-owned `RaftLiveCatchUpEffect(...)` call sites in production Kotlin: resources
       must be observed from their single per-server store and refreshed via `sync/changes` or
       store-owned freshness coordinators. Remaining legacy sites are pinned in a ratchet allowlist.
    2. Every new `RaftFreshnessGate(...)` construction in production Kotlin must set
       `trackOutcome = true` so a failed foreground read never consumes the 10 s coalescing window
       before `NetworkRestored` / `Reconnect` arrives. Existing 3 legacy sites are pinned in a
       ratchet allowlist.
    """
    expected_catch_up = _validate_ratchet_allowlist(
        live_catch_up_allowlist, "freshness RaftLiveCatchUpEffect"
    )
    expected_untracked_gate = _validate_ratchet_allowlist(
        untracked_gate_allowlist, "freshness untracked RaftFreshnessGate"
    )
    actual_catch_up: dict[str, int] = {}
    actual_untracked_gate: dict[str, int] = {}

    for name, text in sorted(sources.items()):
        code = _kotlin_code_only(text)

        if name != FRESHNESS_LIVE_CATCH_UP_DECL_FILE:
            matches = list(FRESHNESS_LIVE_CATCH_UP_CALL_RE.finditer(code))
            if matches:
                actual_catch_up[name] = len(matches)
                allowed = expected_catch_up.get(name, 0)
                if len(matches) > allowed:
                    line = code.count("\n", 0, matches[allowed].start()) + 1
                    raise Violation(
                        f"freshness-by-default violation (#wg-mobile-feedback:#274): {name}:{line} "
                        f"calls RaftLiveCatchUpEffect ({len(matches)} > allowed {allowed}); "
                        "do not add page-owned catch-up effects — observe the single store and "
                        "refresh via sync/changes or a store-owned coordinator."
                    )

        if name != FRESHNESS_GATE_DECL_FILE:
            untracked_lines: list[int] = []
            for match in FRESHNESS_GATE_CALL_RE.finditer(code):
                # Skip declaration `class RaftFreshnessGate(` if present in synthetic tests.
                prefix = code[max(0, match.start() - 24) : match.start()]
                if re.search(r"\bclass\s+$", prefix):
                    continue
                args_text = _extract_balanced_parens(code, match.end() - 1)
                if not FRESHNESS_TRACK_OUTCOME_TRUE_RE.search(args_text):
                    untracked_lines.append(code.count("\n", 0, match.start()) + 1)
            if untracked_lines:
                actual_untracked_gate[name] = len(untracked_lines)
                allowed = expected_untracked_gate.get(name, 0)
                if len(untracked_lines) > allowed:
                    line = untracked_lines[allowed]
                    raise Violation(
                        f"freshness-by-default violation (#wg-mobile-feedback:#274): {name}:{line} "
                        f"constructs RaftFreshnessGate without `trackOutcome = true` "
                        f"({len(untracked_lines)} > allowed {allowed}); failed catch-ups must not "
                        "consume the 10 s coalescing window before NetworkRestored/Reconnect."
                    )

    for rel, allowed in sorted(expected_catch_up.items()):
        actual = actual_catch_up.get(rel, 0)
        if actual < allowed:
            raise Violation(
                f"freshness-by-default ratchet (#wg-mobile-feedback:#274): {rel} has {actual} "
                f"RaftLiveCatchUpEffect call(s) (< allowlisted {allowed}); tighten "
                "FRESHNESS_LIVE_CATCH_UP_ALLOWLIST in scripts/ci/check_source_constraints.py."
            )

    for rel, allowed in sorted(expected_untracked_gate.items()):
        actual = actual_untracked_gate.get(rel, 0)
        if actual < allowed:
            raise Violation(
                f"freshness-by-default ratchet (#wg-mobile-feedback:#274): {rel} has {actual} "
                f"untracked RaftFreshnessGate call(s) (< allowlisted {allowed}); tighten "
                "FRESHNESS_GATE_UNTRACKED_ALLOWLIST in scripts/ci/check_source_constraints.py."
            )


WEB_CONTAINER_BUILD_GRADLE = "compose/web-container/build.gradle.kts"
WEB_CONTAINER_NATIVE_ROOT = "compose/web-container/native"
JAVASCRIPT_INTERFACE_RE = re.compile(
    r"@\s*(?:[A-Za-z_]\w*\s*:\s*)?(?:android\s*\.\s*webkit\s*\.\s*)?`?JavascriptInterface`?\b"
    r"|@\s*(?:[A-Za-z_]\w*\s*:\s*)?\[[^\]]*\b`?JavascriptInterface`?\b"
    r"|\bandroid\s*\.\s*webkit\s*\.\s*`?JavascriptInterface`?\b"
    r"|\baddJavascriptInterface\b"
)
# compose/web-container must have ZERO internal Raft module dependencies (no type-safe
# `projects.<module>` accessors and no `project(":...")` / `project(path = ":...")` calls).
WEB_CONTAINER_FORBIDDEN_INTERNAL_DEP_RE = re.compile(
    r"""\bprojects\.[A-Za-z_]\w*\b|"""
    r"""\bproject\s*\([^)]*["']:[^"'\n]+["']"""
)
NATIVE_DISPATCH_SYNC_RE = re.compile(r"\bdispatch_(?:barrier_)?sync(?:_f)?\s*\(")


CPP_DIGIT_SEP_PREFIX_RE = re.compile(
    r"(?:"
    r"0[xX][0-9a-fA-F']*(?:\.[0-9a-fA-F']*)?(?:[pP][+-]?[0-9']*)?"
    r"|0[bB][01']+"
    r"|[0-9][0-9']*(?:\.[0-9']*)?(?:[eE][+-]?[0-9']*)?"
    r"|\.[0-9][0-9']*(?:[eE][+-]?[0-9']*)?"
    r")"
)


def _is_cpp_digit_separator(text: str, pos: int) -> bool:
    """Return True iff `text[pos] == "'"` is a C++14 digit separator inside a numeric literal."""
    if pos <= 0 or pos + 1 >= len(text):
        return False
    prev_ch = text[pos - 1]
    next_ch = text[pos + 1]
    if not (prev_ch.isdigit() or prev_ch in "abcdefABCDEF"):
        return False
    if not (next_ch.isdigit() or next_ch in "abcdefABCDEF"):
        return False
    k = pos - 1
    while k > 0 and (text[k - 1].isalnum() or text[k - 1] in "_'."):
        k -= 1
    token_prefix = text[k:pos]
    if not CPP_DIGIT_SEP_PREFIX_RE.fullmatch(token_prefix):
        return False
    # Reject non-hex decimal/float prefixes ending on hex letters (e.g. `1e` followed by `'a`).
    is_hex = token_prefix.startswith(("0x", "0X"))
    if not is_hex and not (prev_ch.isdigit() and next_ch.isdigit()):
        return False
    return True


def _strip_c_comments_and_strings(text: str) -> str:
    """Strip C/ObjC/C++ comments and string/char literal contents while preserving newlines.

    Handles line/block comments, single-line `"..."` strings (with `\\` escapes and `\\\n`
    continuations), and `'...'` char literals without misparsing apostrophes in `#pragma mark`
    directives or C++14 digit separators (`1'000`) as unterminated literals.
    """
    out = list(text)
    n = len(text)
    i = 0
    while i < n:
        if text.startswith("//", i):
            stop = text.find("\n", i)
            stop = n if stop < 0 else stop
            for k in range(i, stop):
                out[k] = " "
            i = stop
        elif text.startswith("/*", i):
            stop = text.find("*/", i + 2)
            stop = n if stop < 0 else stop + 2
            for k in range(i, stop):
                if out[k] != "\n":
                    out[k] = " "
            i = stop
        elif text[i] == '"':
            i += 1
            while i < n:
                if text[i] == "\\":
                    for k in range(i, min(i + 2, n)):
                        if out[k] != "\n":
                            out[k] = " "
                    i += 2
                    continue
                if text[i] == '"':
                    i += 1
                    break
                if text[i] == "\n":
                    # Unterminated string does not span an unescaped newline in C/ObjC.
                    break
                out[i] = " "
                i += 1
        elif text[i] == "'":
            # Skip C++14 numeric digit separators (e.g. `1'000` or `0xFF'FF`), but never
            # confuse identifier-adjacent char literals like `case'"':` with digit separators.
            if _is_cpp_digit_separator(text, i):
                i += 1
                continue
            j = i + 1
            closed = False
            while j < n and text[j] != "\n":
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == "'":
                    closed = True
                    break
                j += 1
            if closed:
                for k in range(i + 1, j):
                    out[k] = " "
                i = j + 1
            else:
                # Unterminated apostrophe (e.g. inside `#pragma mark - Session's bridge`): leave intact.
                i += 1
        else:
            i += 1
    return "".join(out)


def _strip_kotlin_comments_only(text: str) -> str:
    """Strip Kotlin comments while keeping string literal contents (for Gradle project(':...') checks)."""
    out = list(text)
    n = len(text)
    i = 0
    while i < n:
        if text.startswith("//", i):
            stop = text.find("\n", i)
            stop = n if stop < 0 else stop
            for k in range(i, stop):
                out[k] = " "
            i = stop
        elif text.startswith("/*", i):
            depth = 0
            j = i
            while j < n:
                if text.startswith("/*", j):
                    depth += 1
                    j += 2
                elif text.startswith("*/", j):
                    depth -= 1
                    j += 2
                    if depth == 0:
                        break
                else:
                    j += 1
            for k in range(i, j):
                if out[k] != "\n":
                    out[k] = " "
            i = j
        elif text.startswith('"""', i):
            i += 3
            while i < n:
                if text.startswith('"""', i):
                    i += 3
                    while i < n and text[i] == '"':
                        i += 1
                    break
                i += 1
        elif text[i] == '"':
            i += 1
            while i < n:
                if text[i] == "\\":
                    i += 2
                    continue
                if text[i] == '"':
                    i += 1
                    break
                if text[i] == "\n":
                    break
                i += 1
        elif text[i] == "'":
            j = i + 1
            if j < n and text[j] == "\\":
                j += 2
                while j < n and text[j] not in "'\n":
                    j += 1
            else:
                j += 1
            if j < n and text[j] == "'":
                i = j + 1
            else:
                i += 1
        else:
            i += 1
    return "".join(out)


def _production_java_sources(root: Path) -> dict[str, str]:
    base = root / RUN_BLOCKING_SCAN_ROOT
    if not base.is_dir():
        raise Violation(f"web-container Java scan: missing source root {RUN_BLOCKING_SCAN_ROOT}")
    sources: dict[str, str] = {}
    for module_src in sorted(base.glob("*/src")) + sorted(base.glob("*/*/src")):
        if not module_src.is_dir():
            continue
        for path in sorted(module_src.rglob("*.java")):
            rel = str(path.relative_to(root))
            if any(rel.startswith(prefix) for prefix in RUN_BLOCKING_EXCLUDED_PREFIXES):
                continue
            parts = rel.split("/")
            source_set = parts[parts.index("src") + 1] if parts.index("src") + 1 < len(parts) else ""
            if "test" in source_set.lower():
                continue
            sources[rel] = path.read_text(encoding="utf-8").replace("\r\n", "\n")
    return sources


def _web_container_native_sources(root: Path) -> dict[str, str]:
    base = root / WEB_CONTAINER_NATIVE_ROOT
    if not base.is_dir():
        return {}
    sources: dict[str, str] = {}
    for pattern in ("*.m", "*.mm", "*.c", "*.cc", "*.cpp", "*.h", "*.hpp", "*.hxx"):
        for path in sorted(base.rglob(pattern)):
            rel = str(path.relative_to(root))
            if "/build/" in f"/{rel}/":
                continue
            sources[rel] = path.read_text(encoding="utf-8").replace("\r\n", "\n")
    return sources


def check_web_container_invariants(
    prod_kotlin: dict[str, str],
    prod_java: dict[str, str],
    web_container_build_gradle: str,
    native_sources: dict[str, str],
) -> None:
    """Enforce dm:@artin:#6 standalone WebView container security & architecture invariants:

    1. Zero `@JavascriptInterface` or `addJavascriptInterface` in production Kotlin/Java
       sources (Android JSB must exclusively use `WebViewCompat.addWebMessageListener`).
    2. `compose/web-container/build.gradle.kts` must never depend on any internal Gradle project
       module (`projects.*` or `project(":...")`) so `:web-container` remains an independently
       publishable zero-internal-dep KMP package.
    3. Zero `dispatch_sync` / `dispatch_sync_f` / `dispatch_barrier_sync` /
       `dispatch_barrier_sync_f` inside `compose/web-container/native/` to prevent macOS
       Thread-0 <-> AWT EDT AB-BA deadlocks in the native WKWebView bridge.
    """
    for name, text in sorted(prod_kotlin.items()):
        if "JavascriptInterface" not in text:
            continue
        code = _kotlin_code_only(text)
        match = JAVASCRIPT_INTERFACE_RE.search(code)
        if match:
            line = code.count("\n", 0, match.start()) + 1
            raise Violation(
                f"web-container security violation (dm:@artin:#6): {name}:{line} uses "
                f"`{match.group(0).strip()}`; Android JSB must use WebViewCompat.addWebMessageListener "
                "instead of reflective JavascriptInterface bindings."
            )

    for name, text in sorted(prod_java.items()):
        if "JavascriptInterface" not in text:
            continue
        code = _strip_c_comments_and_strings(text)
        match = JAVASCRIPT_INTERFACE_RE.search(code)
        if match:
            line = code.count("\n", 0, match.start()) + 1
            raise Violation(
                f"web-container security violation (dm:@artin:#6): {name}:{line} uses "
                f"`{match.group(0).strip()}`; Android JSB must use WebViewCompat.addWebMessageListener "
                "instead of reflective JavascriptInterface bindings."
            )

    gradle_code = _strip_kotlin_comments_only(web_container_build_gradle)
    dep_match = WEB_CONTAINER_FORBIDDEN_INTERNAL_DEP_RE.search(gradle_code)
    if dep_match:
        line = gradle_code.count("\n", 0, dep_match.start()) + 1
        raise Violation(
            f"web-container boundary violation (dm:@artin:#6): {WEB_CONTAINER_BUILD_GRADLE}:{line} "
            f"references internal project `{dep_match.group(0)}`; compose/web-container must stay "
            "free of internal Raft module dependencies."
        )

    for name, text in sorted(native_sources.items()):
        if "dispatch_" not in text:
            continue
        code = _strip_c_comments_and_strings(text)
        match = NATIVE_DISPATCH_SYNC_RE.search(code)
        if match:
            line = code.count("\n", 0, match.start()) + 1
            raise Violation(
                f"web-container native deadlock violation (dm:@artin:#6): {name}:{line} calls "
                f"`{match.group(0).strip()}`; never synchronously block on macOS main queue from JNI "
                "because AppKit/IME synchronously waits on the AWT EDT."
            )


IOS_INFO_PLIST = "compose/iosApp/iosApp/Info.plist"
IOS_INFO_PLIST_APP_DIR = "compose/iosApp/iosApp"
IOS_REQUIRED_MEDIA_USAGE_KEYS = (
    "NSCameraUsageDescription",
    "NSMicrophoneUsageDescription",
)
IOS_REQUIRED_INFOPLIST_LOCALES = (
    "en",
    "es",
    "ja",
    "ko",
    "pt-BR",
    "ru",
    "zh-Hans",
    "zh-Hant",
)


def _parse_plist_string_values(plist_xml: str, source_name: str) -> dict[str, str]:
    try:
        root = ET.fromstring(plist_xml)
    except ET.ParseError as error:
        raise Violation(f"iOS TCC guard (#wg-mobile-feedback:#308): {source_name} is invalid XML: {error}") from error
    top_dict = root.find("dict")
    if top_dict is None:
        raise Violation(f"iOS TCC guard (#wg-mobile-feedback:#308): {source_name} has no top-level <dict>")
    children = list(top_dict)
    values: dict[str, str] = {}
    index = 0
    while index + 1 < len(children):
        key_el = children[index]
        val_el = children[index + 1]
        if key_el.tag == "key":
            if val_el.tag == "string":
                values[key_el.text or ""] = val_el.text or ""
            index += 2
        else:
            index += 1
    return values


def _parse_apple_strings(text: str) -> dict[str, str]:
    """Parse Apple `.strings` (`"key" = "value";`) entries while ignoring `//` and `/* */` comments."""
    n = len(text)
    i = 0
    tokens: list[tuple[str, str]] = []

    while i < n:
        ch = text[i]
        if ch.isspace():
            i += 1
        elif text.startswith("//", i):
            nl = text.find("\n", i)
            i = n if nl < 0 else nl + 1
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            if end < 0:
                break
            i = end + 2
        elif ch == '"':
            i += 1
            buf: list[str] = []
            while i < n:
                c = text[i]
                if c == "\\" and i + 1 < n:
                    buf.append(text[i + 1])
                    i += 2
                elif c == '"':
                    i += 1
                    break
                else:
                    buf.append(c)
                    i += 1
            tokens.append(("str", "".join(buf)))
        elif ch in ("=", ";"):
            tokens.append(("punct", ch))
            i += 1
        else:
            i += 1

    entries: dict[str, str] = {}
    t = 0
    while t + 3 < len(tokens):
        if (
            tokens[t][0] == "str"
            and tokens[t + 1] == ("punct", "=")
            and tokens[t + 2][0] == "str"
            and tokens[t + 3] == ("punct", ";")
        ):
            entries[tokens[t][1]] = tokens[t + 2][1]
            t += 4
        else:
            t += 1
    return entries


def _ios_localized_info_plists(root: Path) -> dict[str, str]:
    app_dir = root / IOS_INFO_PLIST_APP_DIR
    if not app_dir.is_dir():
        raise Violation(f"iOS TCC guard (#wg-mobile-feedback:#308): missing directory {IOS_INFO_PLIST_APP_DIR}")
    localized: dict[str, str] = {}
    for lproj in sorted(app_dir.glob("*.lproj")):
        if not lproj.is_dir():
            continue
        strings_file = lproj / "InfoPlist.strings"
        if strings_file.is_file():
            rel = str(strings_file.relative_to(root))
            localized[rel] = strings_file.read_text(encoding="utf-8").replace("\r\n", "\n")
    return localized


def check_ios_webview_media_capture_tcc_guard(
    info_plist: str,
    localized_info_plists: dict[str, str],
    ios_kotlin_sources: dict[str, str],
) -> None:
    """Incident: Hands iOS 22cc5a87 / 1fa0888e (#wg-mobile-feedback:#308).

    A web page inside iOS `WKWebView` (e.g. Deck) requesting microphone capture triggered iOS
    `tccd` `SIGABRT` because `NSMicrophoneUsageDescription` was absent from `Info.plist` and
    `WKUIDelegateProtocol` did not implement `requestMediaCapturePermissionForOrigin`.

    Enforces both layers of defense:
    1. `compose/iosApp/iosApp/Info.plist` and all 8 `*.lproj/InfoPlist.strings` (plus any extra
       `.lproj` added later) declare non-blank `NSCameraUsageDescription` and
       `NSMicrophoneUsageDescription`.
    2. Every iOS production `WKUIDelegateProtocol` implementation overrides
       `requestMediaCapturePermissionForOrigin` so unguarded WebKit media prompts never reach `tccd`.
    """
    plist_values = _parse_plist_string_values(info_plist, IOS_INFO_PLIST)
    for key in IOS_REQUIRED_MEDIA_USAGE_KEYS:
        if not plist_values.get(key, "").strip():
            raise Violation(
                f"iOS TCC guard (#wg-mobile-feedback:#308): {IOS_INFO_PLIST} must declare a "
                f"non-blank <string> for {key}"
            )

    for locale in IOS_REQUIRED_INFOPLIST_LOCALES:
        expected_rel = f"{IOS_INFO_PLIST_APP_DIR}/{locale}.lproj/InfoPlist.strings"
        if expected_rel not in localized_info_plists:
            raise Violation(
                f"iOS TCC guard (#wg-mobile-feedback:#308): missing required localization {expected_rel}"
            )

    for rel, text in sorted(localized_info_plists.items()):
        entries = _parse_apple_strings(text)
        for key in IOS_REQUIRED_MEDIA_USAGE_KEYS:
            if not entries.get(key, "").strip():
                raise Violation(
                    f"iOS TCC guard (#wg-mobile-feedback:#308): {rel} must declare a non-blank "
                    f'"{key}" = "..."; entry'
                )

    ui_delegate_files = 0
    for name, text in sorted(ios_kotlin_sources.items()):
        code = _kotlin_code_only(text)
        if not re.search(r"\bWKUIDelegateProtocol\b", code):
            continue
        ui_delegate_files += 1
        if "requestMediaCapturePermissionForOrigin" not in code:
            raise Violation(
                f"iOS TCC guard (#wg-mobile-feedback:#308): {name} implements WKUIDelegateProtocol "
                "without overriding webView(_:requestMediaCapturePermissionForOrigin:initiatedByFrame:type:decisionHandler:)"
            )
    if ui_delegate_files == 0:
        raise Violation(
            "iOS TCC guard (#wg-mobile-feedback:#308): scan found no iosMain WKUIDelegateProtocol files"
        )


MIDDLE_TIMELINE_GAP_SCAN_PREFIXES = (
    "compose/shared/src/commonMain/",
    "compose/shared-data/src/commonMain/",
)
RETIRED_MIDDLE_TIMELINE_GAP_FILE = (
    "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadTimelineGaps.kt"
)
FORBIDDEN_MIDDLE_TIMELINE_GAP_TOKENS = re.compile(
    r"\b("
    r"ThreadTimelineGapRow"
    r"|ThreadTimelineGap"
    r"|timelineGaps"
    r"|fillTimelineGap"
    r"|FillTimelineGap"
    r"|ThreadFillTimelineGapAction"
    r"|crossGaps"
    r")\b"
)
THREAD_TIMELINE_ALPHA_ROW_FILES = (
    "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadTimelineRows.kt",
)
ALPHA_MODIFIER_CALL = re.compile(r"\.\s*alpha\s*\(")
ALPHA_ZERO_LITERAL = re.compile(r"\b0(?:\.0+)?[fF]\b")


def _extract_paren_body(text: str, open_paren_index: int) -> str:
    """Return the inner text of the balanced `(...)` starting at `open_paren_index`."""
    depth = 0
    for idx in range(open_paren_index, len(text)):
        ch = text[idx]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return text[open_paren_index + 1 : idx]
    return text[open_paren_index + 1 :]


def check_no_middle_timeline_gap_rows(common_main_sources: dict[str, str]) -> None:
    """Incident: #proj-mobile:#388 (artin directive) — zero middle-of-timeline gap/loading rows.

    A conversation timeline on screen is ALWAYS one single contiguous slice of messages: never
    bridge across unverified SQLite gaps (`crossGaps`), and never render inline gap / loading rows
    between two messages. Keep only the single outer older/newer boundary rows at timeline edges.
    """
    seen_prefixes: set[str] = set()
    for name in sorted(common_main_sources):
        matched_prefix = next(
            (prefix for prefix in MIDDLE_TIMELINE_GAP_SCAN_PREFIXES if name.startswith(prefix)),
            None,
        )
        if matched_prefix is None:
            continue
        seen_prefixes.add(matched_prefix)
        if name == RETIRED_MIDDLE_TIMELINE_GAP_FILE:
            raise Violation(
                f"middle timeline gap rows (#proj-mobile:#388): retired file {name} must not exist"
            )
        code = _kotlin_code_only(common_main_sources[name])
        match = FORBIDDEN_MIDDLE_TIMELINE_GAP_TOKENS.search(code)
        if match:
            line = code.count("\n", 0, match.start()) + 1
            raise Violation(
                f"middle timeline gap rows (#proj-mobile:#388): {name}:{line} references "
                f"forbidden token `{match.group(1)}`; timelines must remain one single contiguous "
                "slice with loading/offline status only at outer edges"
            )
    missing_prefixes = [p for p in MIDDLE_TIMELINE_GAP_SCAN_PREFIXES if p not in seen_prefixes]
    if missing_prefixes:
        raise Violation(
            "middle timeline gap rows (#proj-mobile:#388): scan never reached "
            + ", ".join(missing_prefixes)
        )


CHANNEL_ENTITY_STORE_ANCHOR_FILES = (
    "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/SharedChannelEntityStore.kt",
    "compose/shared/src/commonMain/kotlin/build/raft/app/channel/ChannelEntityCompose.kt",
)
FORBIDDEN_LEGACY_CHANNEL_METADATA_FANOUT_TOKENS = re.compile(
    r"\b("
    r"applyChannelMetadataUpdated"
    r"|applyChannelRenamed"
    r"|applyChannelMetadataUpdatedInMemory"
    r"|applyChannelRenamedInMemory"
    r"|applyChannelMetadataUpdatedOnDisk"
    r"|applyChannelRenamedOnDisk"
    r"|patchChannelProfile"
    r"|channelMetadataUpdatedEvents"
    r"|channelRenamedEvents"
    r"|ChannelMetadataUpdatedEvent"
    r"|ChannelRenamedEvent"
    r"|LocalRaftChannelKinds"
    r"|RaftChannelKinds"
    r"|currentRaftChannelKinds"
    r"|rememberRaftChannelKindsState"
    r"|raftChannelKindsOf"
    r"|ChannelProfileUpdated"
    r"|channelProfileUpdateSink"
    r"|publishChannelProfileUpdate"
    r"|onChannelMetadataUpdated"
    r"|homeSearchChannelGlyph"
    r"|homeSearchChannelIconGlyph"
    r"|homeSearchEntityLeadingIconName"
    r"|withChannelMetadataPatch"
    r"|withChannelMetadata"
    r"|withChannelRenamed"
    r")\b"
    r"|\bSharedActivityIntent\s*\.\s*ChannelRenamed\b"
)


def check_channel_entity_store_ssot_invariants(prod_kotlin_sources: dict[str, str]) -> None:
    """Architectural ratchet (#proj-mobile:#778): channel metadata SSOT via SharedChannelEntityStore.

    All channel metadata (name, description, channelType/visibility, visitorVisible, archived,
    external/bridge flags, announcement) flows through `SharedChannelEntityStore` and narrow Compose
    subscriptions (`LocalChannelEntityStore` / `rememberChannelDisplay` / `rememberChannelKindGlyph`).
    Scans all production Kotlin source sets (commonMain + platform source sets + androidApp/desktopApp)
    so retired per-store channel metadata fan-out methods, broadcast flows, or `LocalRaftChannelKinds`
    cannot be reintroduced anywhere in production code.
    """
    for anchor in CHANNEL_ENTITY_STORE_ANCHOR_FILES:
        if anchor not in prod_kotlin_sources:
            raise Violation(
                f"channel entity SSOT (#proj-mobile:#778): required anchor file missing (fail-closed): {anchor}"
            )
    for name in sorted(prod_kotlin_sources):
        code = _kotlin_code_only(prod_kotlin_sources[name])
        match = FORBIDDEN_LEGACY_CHANNEL_METADATA_FANOUT_TOKENS.search(code)
        if match:
            line = code.count("\n", 0, match.start()) + 1
            token = match.group(1) or match.group(0)
            raise Violation(
                f"channel entity SSOT (#proj-mobile:#778): {name}:{line} reintroduces retired "
                f"channel metadata fan-out / legacy kind-map symbol `{token}`; write patches to "
                "SharedChannelEntityStore and read via narrow entity-store selectors/hooks instead"
            )


def check_no_alpha_zero_loading_row(common_main_sources: dict[str, str]) -> None:
    """Incident: Hands a7842ad1 / #proj-mobile:#386 P0-2 — transparent alpha(0f) loading row.

    Hiding a loading status row with `.alpha(if (...) 1f else 0f)` reserves ~34dp of invisible
    blank space between messages for 600ms. Render immediately (`loadingRevealDelayMs = 0L`) or
    collapse to 0dp when unrevealed instead.
    """
    for rel in THREAD_TIMELINE_ALPHA_ROW_FILES:
        if rel not in common_main_sources:
            raise Violation(f"alpha-zero loading row (#proj-mobile:#386): missing {rel}")
        code = _kotlin_code_only(common_main_sources[rel])
        for match in ALPHA_MODIFIER_CALL.finditer(code):
            inner = _extract_paren_body(code, match.end() - 1)
            if ALPHA_ZERO_LITERAL.search(inner):
                line = code.count("\n", 0, match.start()) + 1
                snippet = re.sub(r"\s+", " ", inner).strip()
                raise Violation(
                    f"alpha-zero loading row (#proj-mobile:#386): {rel}:{line} uses "
                    f"`.alpha({snippet})` which reserves invisible blank layout height; "
                    "render immediately or collapse to 0dp instead"
                )


PULL_REFRESH_SCAN_PREFIX = "compose/shared/src/commonMain/kotlin/"
# The design system's RaftPullToRefresh (#proj-mobile:#540) and the app's store wrapper around it.
PULL_REFRESH_DEFINITION_FILE = (
    "compose/shared/src/commonMain/kotlin/build/raft/app/components/RaftStorePullToRefresh.kt"
)
PULL_REFRESH_CALL_RE = re.compile(r"\b(RaftPullToRefresh|RaftStorePullToRefreshBox)\s*\(")
PULL_REFRESH_INLINE_LOADING_RE = re.compile(
    r"\bRaftCenteredLoading\s*\("
    r"|\b(?![A-Za-z0-9_]*(?:LoadMore|Paging|Footer)[A-Za-z0-9_]*\s*\.)[A-Za-z0-9_]+\s*\.\s*Loading\b"
    r"|\bloading\s*=\s*true\b"
    r"|\b[A-Za-z0-9_]*Loading\s*\("
    r"|\b[A-Za-z0-9_]*Skeleton(?:Row)?\s*\("
)
# Call sites that omit `enabled = ...` ONLY because an outer branch / early return guarantees
# initial full-screen Loading never mounts this pull-to-refresh box. Any loading UI inside the
# trailing lambda is still rejected unconditionally, and stale entries fail closed.
PULL_REFRESH_OUTER_GUARDED_SITES: tuple[tuple[str, int, str], ...] = (
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/settings/SettingsHomeSaved.kt",
        1,
        "Early return `if (state.loading && projectedItems.isEmpty())` renders RaftCenteredLoading before RaftPullToRefresh",
    ),
    (
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadFilesContent.kt",
        1,
        "Outer `when (payload.status)` handles loading and ThreadFilesList early-returns on empty before RaftStorePullToRefreshBox",
    ),
)


def _scan_balanced_span(text: str, open_idx: int, open_ch: str, close_ch: str) -> int | None:
    if open_idx >= len(text) or text[open_idx] != open_ch:
        return None
    depth = 0
    for idx in range(open_idx, len(text)):
        ch = text[idx]
        if ch == open_ch:
            depth += 1
        elif ch == close_ch:
            depth -= 1
            if depth == 0:
                return idx
    return None


def _top_level_named_arg(args_text: str, name: str) -> str | None:
    """Return the expression assigned to top-level named arg `name = ...`, or None."""
    parts: list[str] = []
    paren = brace = bracket = 0
    start = 0
    for idx, ch in enumerate(args_text):
        if ch == "(":
            paren += 1
        elif ch == ")":
            paren = max(0, paren - 1)
        elif ch == "{":
            brace += 1
        elif ch == "}":
            brace = max(0, brace - 1)
        elif ch == "[":
            bracket += 1
        elif ch == "]":
            bracket = max(0, bracket - 1)
        elif ch == "," and paren == 0 and brace == 0 and bracket == 0:
            parts.append(args_text[start:idx])
            start = idx + 1
    parts.append(args_text[start:])
    pattern = re.compile(rf"^\s*{re.escape(name)}\s*=\s*(.+?)\s*$", re.DOTALL)
    for part in parts:
        match = pattern.match(part)
        if match:
            return match.group(1)
    return None


def _is_unconditional_true_expr(expr: str) -> bool:
    compact = re.sub(r"\s+", "", expr)
    while compact.startswith("(") and compact.endswith(")"):
        if _scan_balanced_span(compact, 0, "(", ")") == len(compact) - 1:
            compact = compact[1:-1]
        else:
            break
    return compact in ("true", "!false")


def check_pull_refresh_guards(
    sources: dict[str, str],
    outer_guarded_sites: tuple[tuple[str, int, str], ...] = PULL_REFRESH_OUTER_GUARDED_SITES,
) -> None:
    """Incident: #proj-mobile:#386 pull-to-refresh enabled during initial full-screen Loading.

    Enabling `RaftPullToRefresh` / `RaftStorePullToRefreshBox` while initial full-screen
    `Loading` is active causes double loading indicators and duplicate concurrent initial loads.
    Every call site in `compose/shared/src/commonMain/` must either pass a non-literal `enabled =`
    guard that disables pull-to-refresh during initial loading, or have its initial loading gated
    strictly outside the pull-to-refresh box (explicitly recorded in
    `PULL_REFRESH_OUTER_GUARDED_SITES` with no loading UI inside its body).
    """
    allowed: dict[str, int] = {}
    for path, count, reason in outer_guarded_sites:
        if count <= 0:
            raise Violation(f"pull-refresh guard allowlist entry for {path} must have positive count")
        if not reason.strip():
            raise Violation(f"pull-refresh guard allowlist entry for {path} is missing a reason")
        if path in allowed:
            raise Violation(f"duplicate pull-refresh guard allowlist entry for {path}")
        allowed[path] = count

    total_calls = 0
    unguarded_counts: dict[str, int] = {}

    for name in sorted(sources):
        if name == PULL_REFRESH_DEFINITION_FILE:
            continue
        code = _kotlin_code_only(sources[name])
        for match in PULL_REFRESH_CALL_RE.finditer(code):
            prefix = code[max(0, match.start() - 24) : match.start()]
            if re.search(r"\bfun\s+$", prefix):
                continue
            line_no = code.count("\n", 0, match.start()) + 1
            open_paren = match.end() - 1
            close_paren = _scan_balanced_span(code, open_paren, "(", ")")
            if close_paren is None:
                continue
            total_calls += 1
            args_text = code[open_paren + 1 : close_paren]
            enabled_expr = _top_level_named_arg(args_text, "enabled")

            trailing_body = ""
            cursor = close_paren + 1
            while cursor < len(code) and code[cursor].isspace():
                cursor += 1
            if cursor < len(code) and code[cursor] == "{":
                close_brace = _scan_balanced_span(code, cursor, "{", "}")
                if close_brace is not None:
                    trailing_body = code[cursor + 1 : close_brace]

            if enabled_expr is not None:
                if _is_unconditional_true_expr(enabled_expr):
                    raise Violation(
                        f"pull-refresh guard (#proj-mobile:#386): {name}:{line_no} passes "
                        f"unconditional `enabled = {enabled_expr.strip()}` to {match.group(1)}; "
                        "gate `enabled` on not being in initial Loading state"
                    )
                continue

            if trailing_body and PULL_REFRESH_INLINE_LOADING_RE.search(trailing_body):
                raise Violation(
                    f"pull-refresh guard (#proj-mobile:#386): {name}:{line_no} calls "
                    f"{match.group(1)} without `enabled = ...` while its body renders an initial "
                    "Loading / skeleton state; disable pull-to-refresh during initial Loading"
                )

            unguarded_counts[name] = unguarded_counts.get(name, 0) + 1
            if name not in allowed:
                raise Violation(
                    f"pull-refresh guard (#proj-mobile:#386): {name}:{line_no} calls "
                    f"{match.group(1)} without `enabled = ...`; pass `enabled = <not initial "
                    "loading>` (or, if initial Loading is gated strictly outside this box, add "
                    "it to PULL_REFRESH_OUTER_GUARDED_SITES in scripts/ci/check_source_constraints.py)"
                )

    if total_calls == 0:
        raise Violation("pull-refresh guard (#proj-mobile:#386): scan found no pull-to-refresh call sites")

    for path, expected in allowed.items():
        actual = unguarded_counts.get(path, 0)
        if actual != expected:
            raise Violation(
                f"pull-refresh guard allowlist mismatch for {path}: expected {expected} "
                f"outer-guarded call site(s), found {actual}; update PULL_REFRESH_OUTER_GUARDED_SITES"
            )


SHARED_SERVER_FEATURE_FLAGS_FILE = (
    "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/SharedServerFeatureFlags.kt"
)
# Frozen 1:1 mirror of `feature_flags.client_default_on = true` in `botiverse/slock`
# (`#raft-feature-flag:#53`, Tenny's hard rules (a) & (b)).
# Client defaults are immutable once shipped: never alter an existing key's default; register any
# new client-default-on flag in `botiverse/slock` (`feature_flags.client_default_on = true`) first
# and update this frozen set in the same coordinated change.
FROZEN_CLIENT_DEFAULT_ON_FEATURE_FLAGS: frozenset[str] = frozenset(
    {
        "mobile_activity_inplace_v1",
    }
)

_STRING_CONST_DECL_RE = re.compile(
    r'\bconst\s+val\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?::\s*String\s*)?=\s*"([^"]+)"'
)
_CLIENT_DEFAULT_ON_SET_RE = re.compile(
    r'\bval\s+SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS\s*(?::\s*Set<String>\s*)?=\s*'
    r'(?:setOf\s*\(([^)]*)\)|emptySet\s*(?:<String>\s*)?\(\s*\))',
    re.DOTALL,
)


def check_client_default_on_feature_flags_guard(shared_flags_source: str) -> None:
    """Enforce #raft-feature-flag:#53 hard rule (b): client_default_on keys match server registry 1:1."""
    stripped = _strip_kotlin_comments_only(shared_flags_source)
    match = _CLIENT_DEFAULT_ON_SET_RE.search(stripped)
    if match is None:
        raise Violation(
            f"{SHARED_SERVER_FEATURE_FLAGS_FILE}: missing SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS "
            f"declaration (fail-closed, #raft-feature-flag:#53)"
        )
    constants = dict(_STRING_CONST_DECL_RE.findall(stripped))
    raw_items = match.group(1) or ""
    resolved: set[str] = set()
    for token in raw_items.split(","):
        item = token.strip()
        if not item:
            continue
        if len(item) >= 2 and item[0] == '"' and item[-1] == '"':
            resolved.add(item[1:-1])
        elif item in constants:
            resolved.add(constants[item])
        else:
            raise Violation(
                f"{SHARED_SERVER_FEATURE_FLAGS_FILE}: unresolvable SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS "
                f"entry {item!r} (#raft-feature-flag:#53)"
            )
    if frozenset(resolved) != FROZEN_CLIENT_DEFAULT_ON_FEATURE_FLAGS:
        raise Violation(
            f"{SHARED_SERVER_FEATURE_FLAGS_FILE}: SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS "
            f"drifted from frozen server-registered set "
            f"{sorted(FROZEN_CLIENT_DEFAULT_ON_FEATURE_FLAGS)} (found {sorted(resolved)}). "
            f"Per #raft-feature-flag:#53, client defaults are immutable once shipped and any new "
            f"client-default-on flag must be registered in feature_flags.client_default_on in "
            f"botiverse/slock first."
        )


_IOS_CALL_IDENT_RE = re.compile(r"\b([A-Za-z_][A-Za-z0-9_]*)\s*\(")
_IOS_SKIP_CALL_KEYWORDS = frozenset(
    {
        "if",
        "else",
        "when",
        "while",
        "for",
        "catch",
        "synchronized",
        "return",
        "throw",
        "super",
        "this",
    }
)
_IOS_NULL_EXPR_PATTERN = r"\(*\s*null(?:\s+as\b.+)?\s*\)*"
_IOS_NAMED_NULL_COMPLETION_ARG_RE = re.compile(
    rf"^(?:with)?[Cc]ompletionHandler\s*=\s*{_IOS_NULL_EXPR_PATTERN}$",
    re.S,
)
_IOS_POSITIONAL_NULL_ARG_RE = re.compile(rf"^{_IOS_NULL_EXPR_PATTERN}$", re.S)
_IOS_OBJC_SWIFT_NULL_COMPLETION_RE = re.compile(
    r"(?:with)?[Cc]ompletionHandler\s*:\s*\(*\s*(?:nil|NULL)\b\s*\)*"
)
# WebKit & Apple async APIs whose final parameter is a completion block, where Kotlin/Native's
# imported name does NOT end in `WithCompletionHandler`. Maps method name -> minimum argument count
# when invoked without a trailing lambda.
_IOS_TRAILING_COMPLETION_MIN_ARGS: dict[str, int] = {
    "setAllMediaPlaybackSuspended": 2,
    "setCameraCaptureState": 2,
    "setMicrophoneCaptureState": 2,
    "evaluateJavaScript": 2,
    "callAsyncJavaScript": 5,
    "findString": 3,
    "startDownloadUsingRequest": 2,
    "resumeDownloadFromResumeData": 2,
    "takeSnapshotWithConfiguration": 2,
    "createPDFWithConfiguration": 2,
    "removeDataOfTypes": 3,
    "fetchDataRecordsOfTypes": 2,
    "removeDataStoreForIdentifier": 2,
    "fetchAllDataStoreIdentifiers": 1,
    "getAllCookies": 1,
    "setCookie": 2,
    "deleteCookie": 2,
    "setCookiePolicy": 2,
    "getCookiePolicy": 1,
    "compileContentRuleListForIdentifier": 3,
    "lookUpContentRuleListForIdentifier": 2,
    "removeContentRuleListForIdentifier": 2,
    "getAvailableContentRuleListIdentifiers": 1,
    "setBadgeCount": 2,
}


def _extract_kotlin_call_args_and_trailing_lambda(
    code: str,
    open_paren_idx: int,
) -> tuple[list[str], bool] | None:
    """Extract top-level call arguments from `_kotlin_code_only` output starting at `(`.

    Tracks nested `()`, `[]`, and `{}` to the end of `code` (no arbitrary truncation window).
    Note: generic commas inside `<A, B>` at depth 0 are not specially bracketed (so `<` comparisons
    like `a < b` cannot corrupt depth tracking); callers rely on the final argument position and
    minimum arity checks rather than exact equality.
    """
    n = len(code)
    paren_depth = 1
    bracket_depth = 0
    brace_depth = 0
    raw_args: list[str] = []
    arg_start = open_paren_idx + 1
    j = open_paren_idx + 1
    while j < n and paren_depth > 0:
        ch = code[j]
        if ch == "(":
            paren_depth += 1
        elif ch == ")":
            paren_depth -= 1
            if paren_depth == 0:
                raw_args.append(code[arg_start:j])
                break
        elif ch == "[":
            bracket_depth += 1
        elif ch == "]" and bracket_depth > 0:
            bracket_depth -= 1
        elif ch == "{":
            brace_depth += 1
        elif ch == "}" and brace_depth > 0:
            brace_depth -= 1
        elif ch == "," and paren_depth == 1 and bracket_depth == 0 and brace_depth == 0:
            raw_args.append(code[arg_start:j])
            arg_start = j + 1
        j += 1
    if paren_depth != 0:
        return None
    k = j + 1
    while k < n and code[k].isspace():
        k += 1
    has_trailing_lambda = k < n and code[k] == "{"
    args = [part.strip() for part in raw_args]
    # Because `_kotlin_code_only` preserves string/char delimiters (`""`, `''`), an empty final
    # segment means either an empty call `()` or a Kotlin trailing comma `foo(a, b,)`.
    if args and args[-1] == "":
        args.pop()
    return args, has_trailing_lambda


def check_no_null_ios_completion_handlers(
    ios_kotlin_sources: dict[str, str],
    apple_native_sources: dict[str, str] | None = None,
) -> None:
    """Incident: 1.40.0 (14000004) iOS 18.2 SIGSEGV (#proj-mobile:#672, Hands b8b1588b & 34fa6163).

    WebKit on iOS 18.2 invokes the completion block inside `CallbackAggregator`'s destructor in
    `-[WKWebView closeAllMediaPresentationsWithCompletionHandler:]` without a `nil` guard (newer
    iOS 27 WebKit checks `if (completionHandler)`, so iOS 27 simulators and devices do not crash).
    Guard every Apple/iOS Kotlin source (`iosMain`/`appleMain`/`nativeMain`) fail-closed against
    passing `null` as a completion handler:
      1. Any named `completionHandler = null` or `withCompletionHandler = null` argument.
      2. Any `*WithCompletionHandler(..., null)` call passing a positional `null` last argument
         without a trailing lambda.
      3. Any WebKit/Apple completion-handler API (`setAllMediaPlaybackSuspended`,
         `evaluateJavaScript`, `callAsyncJavaScript`, `removeDataStoreForIdentifier`, snapshot/PDF/
         data-store/cookie/content-rule-list/badge APIs) passing a positional `null` final argument
         without a trailing lambda.
      4. `WKDownload.cancel(null)` in any file referencing `platform.WebKit` / `WKDownload`.
    When `apple_native_sources` (ObjC/Swift) is supplied, also reject `completionHandler:nil` and
    `withCompletionHandler:nil`.
    """
    if not ios_kotlin_sources:
        raise Violation("iOS completionHandler guard: no iosMain sources scanned (fail-closed)")
    saw_media_api = False
    saw_eval_js_api = False
    for name, text in ios_kotlin_sources.items():
        code = _kotlin_code_only(text)
        if "closeAllMediaPresentationsWithCompletionHandler" in code:
            saw_media_api = True
        if "evaluateJavaScript" in code:
            saw_eval_js_api = True
        uses_webkit = "platform.WebKit" in code or "WKDownload" in code
        has_named_completion_token = "ompletionHandler" in code
        for match in _IOS_CALL_IDENT_RE.finditer(code):
            method_name = match.group(1)
            if method_name in _IOS_SKIP_CALL_KEYWORDS:
                continue
            prefix = code[max(0, match.start() - 40) : match.start()]
            if _FUN_DECLARATION_PREFIX_RE.search(prefix):
                continue
            is_with_completion = method_name.endswith("WithCompletionHandler")
            min_args = _IOS_TRAILING_COMPLETION_MIN_ARGS.get(method_name)
            is_webkit_cancel = method_name == "cancel" and uses_webkit
            is_known_api = is_with_completion or min_args is not None or is_webkit_cancel
            if not is_known_api and not has_named_completion_token:
                continue

            open_paren_idx = match.end() - 1
            parsed = _extract_kotlin_call_args_and_trailing_lambda(code, open_paren_idx)
            line = text.count("\n", 0, match.start()) + 1
            if parsed is None:
                if is_known_api:
                    raise Violation(
                        f"iOS completionHandler guard: {name}:{line} has unbalanced call "
                        f"parentheses on `{method_name}(...)` (fail-closed)"
                    )
                continue
            args, has_trailing_lambda = parsed

            if any(_IOS_NAMED_NULL_COMPLETION_ARG_RE.fullmatch(arg) for arg in args):
                raise Violation(
                    f"null iOS completionHandler: {name}:{line} passes `null` via named "
                    f"completionHandler in `{method_name}(...)`; pass a non-null completion block "
                    "(such as a shared NoOp val or `{}`)"
                )

            if has_trailing_lambda:
                continue

            if is_with_completion:
                if args and _IOS_POSITIONAL_NULL_ARG_RE.fullmatch(args[-1]):
                    raise Violation(
                        f"null iOS completionHandler: {name}:{line} passes `null` to "
                        f"`{method_name}(...)`; pass a non-null completion block "
                        "(such as a shared NoOp val or `{}`)"
                    )
                continue

            if min_args is not None:
                if len(args) >= min_args and _IOS_POSITIONAL_NULL_ARG_RE.fullmatch(args[-1]):
                    raise Violation(
                        f"null iOS WebKit completionHandler: {name}:{line} passes `null` as the "
                        f"completion handler of `{method_name}(...)`; pass a non-null completion "
                        "block (such as a shared NoOp val or trailing lambda)"
                    )
                continue

            if (
                is_webkit_cancel
                and len(args) == 1
                and _IOS_POSITIONAL_NULL_ARG_RE.fullmatch(args[0])
            ):
                raise Violation(
                    f"null iOS WKDownload completionHandler: {name}:{line} calls `cancel(null)` "
                    "in a WebKit iosMain file; pass a non-null completion block such as "
                    "NoOpWebDownloadCancelCompletion"
                )
    if not saw_media_api:
        raise Violation(
            "iOS completionHandler guard: scan never reached "
            "closeAllMediaPresentationsWithCompletionHandler (fail-closed)"
        )
    if not saw_eval_js_api:
        raise Violation(
            "iOS completionHandler guard: scan never reached evaluateJavaScript (fail-closed)"
        )

    if apple_native_sources is not None:
        if not apple_native_sources:
            raise Violation(
                "iOS completionHandler guard: no Apple ObjC/Swift sources scanned (fail-closed)"
            )
        for name, text in apple_native_sources.items():
            stripped = _strip_c_comments_and_strings(text)
            match = _IOS_OBJC_SWIFT_NULL_COMPLETION_RE.search(stripped)
            if match:
                line = text.count("\n", 0, match.start()) + 1
                raise Violation(
                    f"null Apple ObjC/Swift completionHandler: {name}:{line} passes `nil`/`NULL` "
                    "to a completionHandler; pass a non-null no-op block/closure"
                )


def _ios_apple_native_sources(root: Path) -> dict[str, str]:
    sources: dict[str, str] = {}
    for rel_dir, patterns in (
        ("compose/iosApp/iosApp", ("*.m", "*.mm", "*.swift")),
        ("compose/iosApp/ShareExtension", ("*.m", "*.mm", "*.swift")),
        ("compose/iosApp/ExternalShareShared", ("*.m", "*.mm", "*.swift")),
        ("compose/web-container/native", ("*.m", "*.mm")),
    ):
        base = root / rel_dir
        if not base.is_dir():
            raise Violation(f"iOS completionHandler guard: missing native source root {rel_dir}")
        for pattern in patterns:
            for path in sorted(base.rglob(pattern)):
                sources[str(path.relative_to(root))] = path.read_text(encoding="utf-8").replace(
                    "\r\n", "\n"
                )
    return sources


def run(root: Path) -> None:
    def read(rel: str) -> str:
        path = root / rel
        if not path.is_file():
            raise Violation(f"constraint source missing (fail-closed): {rel}")
        return path.read_text(encoding="utf-8").replace("\r\n", "\n")

    check_no_conditional_interaction_state(_conditional_state_sources(root))
    check_no_strong_invocation_object_return(_ios_objc_sources(root))
    check_native_apple_authentication_services(
        host=read(IOS_MOBILE_OAUTH_HOST),
        shared=read(IOS_MOBILE_OAUTH_SHARED),
        auth_data_source=read(AUTH_DATA_SOURCE),
        entitlements=read(IOS_ENTITLEMENTS),
        xcode_project=read(IOS_XCODE_PROJECT),
    )
    prod_kotlin = _production_kotlin_sources(root)
    check_no_production_run_blocking(prod_kotlin)
    check_server_refusal_surface_invariants(prod_kotlin)
    check_desktop_wry_off_edt_gateway(prod_kotlin)
    check_freshness_by_default_invariants(prod_kotlin)
    check_web_container_invariants(
        prod_kotlin=prod_kotlin,
        prod_java=_production_java_sources(root),
        web_container_build_gradle=read(WEB_CONTAINER_BUILD_GRADLE),
        native_sources=_web_container_native_sources(root),
    )
    check_ios_webview_media_capture_tcc_guard(
        info_plist=read(IOS_INFO_PLIST),
        localized_info_plists=_ios_localized_info_plists(root),
        ios_kotlin_sources={
            name: text for name, text in prod_kotlin.items() if "/src/iosMain/" in name
        },
    )
    check_no_null_ios_completion_handlers(
        {
            name: text
            for name, text in prod_kotlin.items()
            if any(seg in name for seg in ("/src/iosMain/", "/src/appleMain/", "/src/nativeMain/"))
        },
        apple_native_sources=_ios_apple_native_sources(root),
    )
    common_main_kotlin = {
        name: text for name, text in prod_kotlin.items() if "/src/commonMain/" in name
    }
    check_no_middle_timeline_gap_rows(common_main_kotlin)
    check_channel_entity_store_ssot_invariants(prod_kotlin)
    check_no_alpha_zero_loading_row(common_main_kotlin)
    check_native_safe_test_names(_native_test_sources(root))
    check_no_top_level_or_object_snapshot_state(_top_level_snapshot_state_sources(root))
    check_date_time_di_invariants(_date_time_di_sources(root))
    check_pull_refresh_guards(
        {name: text for name, text in prod_kotlin.items() if name.startswith(PULL_REFRESH_SCAN_PREFIX)}
    )
    check_client_default_on_feature_flags_guard(read(SHARED_SERVER_FEATURE_FLAGS_FILE))
    compose_perf_sources = {
        name: text
        for name, text in prod_kotlin.items()
        if any(name.startswith(prefix) for prefix in COMPOSE_PERF_SCAN_PREFIXES)
    }
    for required_prefix in (
        "compose/designsystem/src/commonMain/kotlin/",
        "compose/shared/src/commonMain/kotlin/",
    ):
        if not any(name.startswith(required_prefix) for name in compose_perf_sources):
            raise Violation(
                f"check_compose_perf_guardrails: scan never reached {required_prefix} (fail-closed)"
            )
    check_compose_perf_guardrails(compose_perf_sources)


COMPOSE_PERF_SCAN_PREFIXES: tuple[str, ...] = (
    "compose/designsystem/src/commonMain/kotlin/",
    "compose/shared/src/commonMain/kotlin/",
    "compose/ui-cmp/src/commonMain/kotlin/",
)

# Zero-tolerance guardrail (#proj-mobile:#548): all legacy Modifier.composed sites in
# compose/designsystem (#6416/#6419) and compose/shared (#6427) have been migrated to
# Modifier.Node / @Composable modifiers. Any new Modifier.composed call fails CI unless
# explicitly justified with `// composed-ok: <reason>`.
COMPOSE_PERF_LEGACY_COMPOSED_CEILINGS: dict[str, int] = {}

# Zero-tolerance guardrail (#proj-mobile:#548): all legacy unkeyed LazyColumn/LazyRow items(...)
# sites in compose/shared (#6433) and compose/designsystem (#6438) now supply stable keys. Any new
# unkeyed items(...) / itemsIndexed(...) call fails CI unless explicitly justified with
# `// unkeyed-items: <reason>`.
COMPOSE_PERF_LEGACY_UNKEYED_ITEMS_CEILINGS: dict[str, int] = {}

_MODIFIER_COMPOSED_CALL_RE = re.compile(r"(?<![A-Za-z0-9_])composed\s*(?:\(|\{)")
_LAZY_ITEMS_CALL_RE = re.compile(r"(?<![A-Za-z0-9_.])(items|itemsIndexed)\s*\(")
_LAZY_KEY_ARG_RE = re.compile(r"(?<![A-Za-z0-9_])key\s*=")
_COMPOSED_OK_RE = re.compile(r"//\s*composed-ok:\s*\S")
_UNKEYED_ITEMS_OK_RE = re.compile(r"//\s*unkeyed-items:\s*\S")
# A declaration, not a call: `fun items(`, `fun <T> items(` (a generic helper named like the Lazy DSL).
_FUN_DECLARATION_PREFIX_RE = re.compile(r"\bfun\s+(?:<[^<>()]*>\s*)?$")


@functools.lru_cache(maxsize=4096)
def _strip_kotlin_comments_and_strings(text: str) -> str:
    """Strip Kotlin comments (including nested /* */) and string literals while keeping newlines."""
    n = len(text)
    if not _KOTLIN_STRIP_ALL_CODE_TOKEN_RE.search(text):
        return text

    chunks: list[str] = []
    i = 0
    while i < n:
        match = _KOTLIN_STRIP_ALL_CODE_TOKEN_RE.search(text, i)
        if match is None:
            chunks.append(text[i:])
            break
        start = match.start()
        if start > i:
            chunks.append(text[i:start])
        tok = match.group(0)
        if tok == "//":
            stop = text.find("\n", start)
            stop = n if stop < 0 else stop
            chunks.append(" " * (stop - start))
            i = stop
        elif tok == "/*":
            depth = 1
            j = start + 2
            while j < n and depth > 0:
                bm = _KOTLIN_BLOCK_COMMENT_TOKEN_RE.search(text, j)
                if bm is None:
                    j = n
                    break
                if bm.group(0) == "/*":
                    depth += 1
                else:
                    depth -= 1
                j = bm.end()
            chunks.append(_blank_preserving_newlines(text[start:j]))
            i = j
        elif tok == '"""':
            end_marker = text.find('"""', start + 3)
            end = n if end_marker < 0 else min(end_marker + 3, n)
            chunks.append(_blank_preserving_newlines(text[start:end]))
            i = end
        else:  # '"'
            j = start + 1
            while j < n:
                sm = _KOTLIN_STRIP_ALL_STR_TOKEN_RE.search(text, j)
                if sm is None:
                    j = n
                    break
                if sm.group(0) == "\\":
                    j = min(sm.start() + 2, n)
                else:
                    j = sm.start() + 1
                    break
            chunks.append(_blank_preserving_newlines(text[start:j]))
            i = j
    return "".join(chunks)


def _has_line_escape_comment(raw_lines: list[str], line_no: int, pattern: re.Pattern[str]) -> bool:
    idx = line_no - 1
    if 0 <= idx < len(raw_lines) and pattern.search(raw_lines[idx]):
        return True
    if 0 <= idx - 1 < len(raw_lines) and pattern.search(raw_lines[idx - 1]):
        return True
    return False


def check_compose_perf_guardrails(
    shared_common_main_sources: dict[str, str],
    composed_ceilings: dict[str, int] = COMPOSE_PERF_LEGACY_COMPOSED_CEILINGS,
    unkeyed_items_ceilings: dict[str, int] = COMPOSE_PERF_LEGACY_UNKEYED_ITEMS_CEILINGS,
) -> None:
    """Enforce Compose performance guardrails on compose/shared/src/commonMain (#proj-mobile:#548).

    1. No new `Modifier.composed { ... }` calls (use `Modifier.Node` / `ModifierNodeElement`,
       or mark genuinely unavoidable sites `// composed-ok: <reason>`).
    2. No new unkeyed `LazyColumn`/`LazyRow` `items(...)` / `itemsIndexed(...)` calls (always
       supply a stable `key = { ... }`, or mark fixed static lists `// unkeyed-items: <reason>`).
    """
    if not shared_common_main_sources:
        raise Violation(
            "check_compose_perf_guardrails: scanned zero compose/shared/src/commonMain files (fail-closed)"
        )

    violations: list[str] = []
    for path, raw in sorted(shared_common_main_sources.items()):
        cleaned = _strip_kotlin_comments_and_strings(raw)
        raw_lines = raw.splitlines()

        composed_lines: list[int] = []
        for match in _MODIFIER_COMPOSED_CALL_RE.finditer(cleaned):
            prefix = cleaned[max(0, match.start() - 40) : match.start()]
            if _FUN_DECLARATION_PREFIX_RE.search(prefix):
                continue
            ln = cleaned.count("\n", 0, match.start()) + 1
            if _has_line_escape_comment(raw_lines, ln, _COMPOSED_OK_RE):
                continue
            composed_lines.append(ln)
        allowed_composed = composed_ceilings.get(path, 0)
        if len(composed_lines) > allowed_composed:
            violations.append(
                f"{path}:{composed_lines}: found {len(composed_lines)} Modifier.composed site(s) "
                f"(ceiling {allowed_composed}); migrate to Modifier.Node or add `// composed-ok: <reason>`"
            )

        unkeyed_lines: list[int] = []
        for match in _LAZY_ITEMS_CALL_RE.finditer(cleaned):
            prefix = cleaned[max(0, match.start() - 40) : match.start()]
            if _FUN_DECLARATION_PREFIX_RE.search(prefix):
                continue
            start = match.end()
            depth = 1
            j = start
            while j < len(cleaned) and depth > 0 and j - start < 800:
                if cleaned[j] == "(":
                    depth += 1
                elif cleaned[j] == ")":
                    depth -= 1
                j += 1
            if depth != 0:
                continue
            args = cleaned[start : j - 1]
            if re.fullmatch(r"\s*\d+\s*", args):
                continue
            if _LAZY_KEY_ARG_RE.search(args):
                continue
            ln = cleaned.count("\n", 0, match.start()) + 1
            if _has_line_escape_comment(raw_lines, ln, _UNKEYED_ITEMS_OK_RE):
                continue
            unkeyed_lines.append(ln)
        allowed_unkeyed = unkeyed_items_ceilings.get(path, 0)
        if len(unkeyed_lines) > allowed_unkeyed:
            violations.append(
                f"{path}:{unkeyed_lines}: found {len(unkeyed_lines)} unkeyed Lazy items() call(s) "
                f"(ceiling {allowed_unkeyed}); pass `key = {{ ... }}` or add `// unkeyed-items: <reason>`"
            )

    if violations:
        raise Violation(
            "Compose perf guardrail violation (#proj-mobile:#548):\n  - " + "\n  - ".join(violations)
        )


def self_test() -> None:
    """The checker must reject every violation shape and accept the good shape."""
    check_no_conditional_interaction_state(
        {"f": "val isPressed = raftIsPressed(source)\nval pressed = active && (isPressed || isHovered)"}
    )
    for bad in (
        "val pressed = active && (raftIsPressed(source) || raftIsHovered(source))",
        "val p = raftIsPressed(source) || raftIsHovered(source)",
        "focused += link.enabled &&\n    raftIsFocused(sources[i])",
        "val p = enabled && interactionSource.collectIsPressedAsState().value",
        "val f = enabled && !raftIsFocused(source)",
    ):
        try:
            check_no_conditional_interaction_state({"f": bad})
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: conditional-state checker accepted {bad!r}")

    good_native_apple_host = '''
let request = ASAuthorizationAppleIDProvider().createRequest()
request.requestedScopes = [.email]
request.nonce = pkce.challenge
let controller = ASAuthorizationController(authorizationRequests: [request])
guard result.presentation == "native_apple", result.authorizationUrl == nil else { return }
guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential else { return }
RaftIosMobileOAuthBridge.shared.completeNativeApple(
    generation: generation,
    authorizationCode: authorizationCode,
    identityToken: identityToken
)
if normalizedProvider == "apple" {
    RaftIosMobileOAuthBridge.shared.startNativeApple(
        mode: mode
    )
} else {
    RaftIosMobileOAuthBridge.shared.startBrowser(
        provider: normalizedProvider
    )
}
'''
    good_native_apple_shared = '''
private val IosBrowserOAuthProviders = setOf("google", "github")
if (normalizedProvider !in IosBrowserOAuthProviders) return
if (pending.provider !in IosBrowserOAuthProviders || pending.requestToken != null) return
presentation = "native_apple"
suspend fun startNativeApple() = Unit
suspend fun completeNativeApple() = Unit
'''
    good_native_apple_auth_data_source = '''
private val BrowserMobileOAuthProviders = setOf("google", "github")
'''
    good_native_apple_entitlements = '''<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>com.apple.developer.applesignin</key><array><string>Default</string></array>
</dict></plist>
'''
    good_native_apple_project = '''
com.apple.SignInWithApple = {
    enabled = 1;
};
'''
    check_native_apple_authentication_services(
        good_native_apple_host,
        good_native_apple_shared,
        good_native_apple_auth_data_source,
        good_native_apple_entitlements,
        good_native_apple_project,
    )
    bad_native_apple_shapes = (
        (
            good_native_apple_host.replace(
                "RaftIosMobileOAuthBridge.shared.startNativeApple(",
                "RaftIosMobileOAuthBridge.shared.startBrowser(",
                1,
            ),
            good_native_apple_shared,
            good_native_apple_auth_data_source,
            good_native_apple_entitlements,
            good_native_apple_project,
        ),
        (
            good_native_apple_host.replace("request.nonce = pkce.challenge", ""),
            good_native_apple_shared,
            good_native_apple_auth_data_source,
            good_native_apple_entitlements,
            good_native_apple_project,
        ),
        (
            good_native_apple_host,
            good_native_apple_shared.replace(
                'setOf("google", "github")',
                'setOf("google", "github", "apple")',
            ),
            good_native_apple_auth_data_source,
            good_native_apple_entitlements,
            good_native_apple_project,
        ),
        (
            good_native_apple_host,
            good_native_apple_shared,
            good_native_apple_auth_data_source.replace(
                'setOf("google", "github")',
                'setOf("google", "github", "apple")',
            ),
            good_native_apple_entitlements,
            good_native_apple_project,
        ),
        (
            good_native_apple_host,
            good_native_apple_shared,
            good_native_apple_auth_data_source,
            good_native_apple_entitlements.replace("Default", ""),
            good_native_apple_project,
        ),
        (
            good_native_apple_host,
            good_native_apple_shared,
            good_native_apple_auth_data_source,
            good_native_apple_entitlements,
            good_native_apple_project.replace("enabled = 1", "enabled = 0"),
        ),
    )
    for bad_host, bad_shared, bad_auth_data_source, bad_entitlements, bad_project in bad_native_apple_shapes:
        try:
            check_native_apple_authentication_services(
                bad_host,
                bad_shared,
                bad_auth_data_source,
                bad_entitlements,
                bad_project,
            )
        except Violation:
            pass
        else:
            raise SystemExit("self-test: task #82 native Apple checker accepted a violation")

    if not _is_production_kotlin("compose/shared/src/commonMain/kotlin/A.kt") or not _is_production_kotlin(
        "compose/androidApp/src/main/java/A.kt"
    ):
        raise SystemExit("self-test: runBlocking scan skipped a production source set")
    for test_path in (
        "compose/shared/src/commonTest/kotlin/A.kt",
        "compose/androidApp/src/test/java/A.kt",
        "compose/shared/src/androidUnitTest/kotlin/A.kt",
        "compose/buildSrc/src/main/kotlin/A.kt",
    ):
        if _is_production_kotlin(test_path):
            raise SystemExit(f"self-test: runBlocking scan included {test_path}")
    allow = (("a.kt", "runBlocking { allowed() }", "dedicated background thread"),)
    good_run_blocking = {
        "a.kt": "import kotlinx.coroutines.runBlocking\nval x = runBlocking { allowed() }\n",
        "b.kt": (
            "// runBlocking { readSession() } deadlocked (#3823)\n"
            "/**\n * Never call runBlocking { } here.\n */\n"
            "/* runBlocking(Dispatchers.IO) { } */ val y = 1\n"
            "val z = \"no runBlocking call\"\n"
            # Comments nest in Kotlin: the first */ does not end this one.
            "/* outer /* inner */ runBlocking { still a comment } */ val n = 1\n"
            "val raw = \"\"\"\n  runBlocking { in a raw string } /* not a comment\n\"\"\"\n"
            "val esc = \"quote \\\" runBlocking { still in the string }\"\n"
        ),
    }
    check_no_production_run_blocking(good_run_blocking, allow)
    for bad_sources, bad_allow in (
        ({**good_run_blocking, "c.kt": "val s = runBlocking { store.readSession() }"}, allow),
        ({**good_run_blocking, "c.kt": "runBlocking(Dispatchers.IO) {\n    work()\n}"}, allow),
        ({**good_run_blocking, "c.kt": "val v = runBlocking<Int> { 1 }"}, allow),
        # #3824 review (sindresorhus): string literals that look like comment delimiters.
        ({**good_run_blocking, "c.kt": 'val types = arrayOf("*/*")\nval s = runBlocking { x() }\n'}, allow),
        ({**good_run_blocking, "c.kt": 'val types = arrayOf("image/*")\nfun f() {}\nval s = runBlocking { x() }\n'}, allow),
        ({**good_run_blocking, "c.kt": 'val u = "https://x"; val s = runBlocking { x() }\n'}, allow),
        ({**good_run_blocking, "c.kt": 'val r = """ /* """\nval s = runBlocking { x() }\n'}, allow),
        ({**good_run_blocking, "c.kt": "/* a /* b */ c */ val s = runBlocking { x() }\n"}, allow),
        ({**good_run_blocking, "c.kt": "val q = '\"'\nval s = runBlocking { x() }\n"}, allow),
        ({**good_run_blocking, "c.kt": "val q = '\\''; val s = runBlocking { x() }\n"}, allow),
        ({**good_run_blocking, "c.kt": "val s = runBlocking\n{\n    x()\n}\n"}, allow),
        ({**good_run_blocking, "c.kt": "val s = runBlocking<Int>\n    (Dispatchers.IO) { 1 }\n"}, allow),
        ({**good_run_blocking, "c.kt": 'val t = "${runBlocking { x() }}"\n'}, allow),
        # Allowlisted file, second call site: still a violation.
        ({"a.kt": good_run_blocking["a.kt"] + "val w = runBlocking { other() }\n"}, allow),
        # Same pattern twice in the allowlisted file: the entry no longer pins one site.
        ({"a.kt": good_run_blocking["a.kt"] + "val w = runBlocking { allowed() }\n"}, allow),
        # Stale entry: the allowlisted call is gone.
        ({"a.kt": "val x = 1\n"}, allow),
        # An entry without a reason.
        (good_run_blocking, (("a.kt", "runBlocking { allowed() }", " "),)),
    ):
        try:
            check_no_production_run_blocking(bad_sources, bad_allow)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: runBlocking checker accepted {bad_sources!r}")

    check_native_safe_test_names(
        {"t": "@Test\nfun `a muted row's pill - stays put`() {}\nfun plain() {}"}
    )
    for bad in (
        "fun `arrives nothing, even when it drops`() {}",
        "@Test fun `reads v1.2`() {}",
        "fun `a: b`() {}",
    ):
        try:
            check_native_safe_test_names({"t": bad})
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: test-name checker accepted {bad!r}")

    check_no_strong_invocation_object_return(
        {
            "f": "NSUInteger raw = 0;\n[i getReturnValue:&raw];\n"
            "CGRect frame = CGRectNull;\n[i getReturnValue:&frame];\n"
            "__unsafe_unretained NSArray * _Nullable unretained = nil;\n[i getReturnValue:&unretained];\n"
            "void *bytes = NULL;\n[i getReturnValue:&bytes];\n"
        }
    )
    for bad in (
        "NSArray * _Nullable regions = nil;\n[invocation getReturnValue:&regions];",
        "id result;\n[invocation getReturnValue:&result];",
        "__strong NSString *s = nil;\n[inv getReturnValue: &s];",
    ):
        try:
            check_no_strong_invocation_object_return({"f": bad})
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: 1.17.1 NSInvocation checker accepted {bad!r}")

    snap_allow = (("a.kt", "var allowed by mutableStateOf(0)", "Main-only test"),)
    good_snap = {
        "a.kt": "object A {\n    var allowed by mutableStateOf(0)\n}\n",
        "b.kt": (
            "@Stable class ViewHolder {\n    var x by mutableStateOf(1)\n    val m = mutableStateMapOf<String, Int>()\n}\n"
            "data class PlainDto(val id: String)\n"
            "fun makeState() = mutableStateOf(0)\n"
            "suspend fun makeAsyncState() = mutableStateOf(0)\n"
            "fun makeMultilineState() =\n    mutableStateOf(0)\n"
            "fun makeParamState(\n    x: Int,\n) = mutableStateOf(x)\n"
            "fun makeHolder() =\n    object : Any() { var x by mutableStateOf(0) }\n"
            "fun makeInline() { val s = mutableStateOf(0) }\n"
            "object Outer : Base {\n    class Inner {\n        var y by mutableIntStateOf(0)\n    }\n"
            "    fun helper() {\n        val local = mutableStateOf(true)\n    }\n"
            "    override fun factory() = mutableStateOf(0)\n"
            "    val fresh get() = mutableStateOf(0)\n}\n"
            "@Composable fun C() { val s = remember { mutableStateOf(0) } }\n"
            "// var commented by mutableStateOf(0)\n"
            'val text = "var str by mutableStateOf(0)"\n'
        ),
    }
    check_no_top_level_or_object_snapshot_state(good_snap, snap_allow)
    for bad_sources, bad_allow in (
        ({**good_snap, "c.kt": "private val Empty = mutableStateOf(0)\n"}, snap_allow),
        ({**good_snap, "c.kt": "internal object Bad {\n    var x by mutableStateOf(false)\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "class Host {\n    companion object {\n        private val m = mutableStateMapOf<String, Int>()\n    }\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "class Host {\n    companion object { var x by mutableStateOf(0) }\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad { val x by lazy { mutableStateOf(0) } }\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad {\n    var rememberedCount by mutableStateOf(0)\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad {\n    lateinit var s: Any\n    init {\n        s = mutableStateOf(0)\n    }\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad {\n    var n by\n        mutableIntStateOf(0)\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad\n{\n    val items = mutableStateListOf<String>()\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "data class Dto(val a: Int)\nval lazyBad by lazy {\n    mutableStateOf(0)\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad {\n    val set = mutableStateSetOf<String>()\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad {\n    val list = SnapshotStateList<String>()\n}\n"}, snap_allow),
        ({**good_snap, "c.kt": "object Bad {\n    val derived = derivedStateOf { 1 }\n}\n"}, snap_allow),
        ({"a.kt": good_snap["a.kt"] + "object A2 {\n    var allowed by mutableStateOf(0)\n}\n"}, snap_allow),
        ({"a.kt": "object A { val x = 1 }\n"}, snap_allow),
        (good_snap, (("a.kt", "var allowed by mutableStateOf(0)", " "),)),
    ):
        try:
            check_no_top_level_or_object_snapshot_state(bad_sources, bad_allow)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: top-level snapshot-state checker accepted {bad_sources!r}")

    dt_ui = "compose/shared/src/commonMain/kotlin/build/raft/app/settings/SamplePage.kt"
    dt_data = "compose/shared/src/commonMain/kotlin/build/raft/app/data/SampleProtocol.kt"
    dt_allow = ((dt_ui, 1, "Phase 2C: test allowlist"),)
    good_dt = {
        DATE_TIME_DI_LIVE_CONTEXT_FILE: (
            "val p = LocalRaftTimeContextProvider.current ?: LocalRaftPageBaseTimeContextProvider.current\n"
        ),
        dt_ui: (
            "// TimeZone.currentSystemDefault() and x.toLocalDateTime(z) in comments are fine\n"
            'val note = "iso.substringBefore(\'T\') and iso.take(10).split(\'-\')"\n'
            "val ctx = caps.staticContext()\n"
        ),
        dt_data: (
            "val z = TimeZone.currentSystemDefault()\n"
            "val local = instant.toLocalDateTime(z)\n"
        ),
    }
    check_date_time_di_invariants(good_dt, dt_allow)
    for bad_sources, bad_allow in (
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val z = TimeZone.currentSystemDefault()\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val d = instant.toLocalDateTime(z)\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val p = LocalRaftPageBaseTimeContextProvider.current\n"}, dt_allow),
        ({**good_dt, dt_data: good_dt[dt_data] + "val p = LocalRaftPageBaseTimeContextProvider.current\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val d = iso.substringBefore('T')\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + 'val d = iso.substringBefore("T")\n'}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val d = iso?.substringBefore('T')\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val p = iso.take(10).split('-')\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + 'val p = iso.take(10).split("-")\n'}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val p = iso?.take(10)?.split('-')\n"}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + 'val p = iso?.take(10)?.split("-")\n'}, dt_allow),
        ({**good_dt, dt_ui: good_dt[dt_ui] + "val extra = caps.staticContext()\n"}, dt_allow),
        ({**good_dt, dt_data: good_dt[dt_data] + "val c = caps.staticContext()\n"}, dt_allow),
        ({**good_dt, "compose/shared/src/commonMain/kotlin/build/raft/app/Other.kt": "val c = x.staticContext()\n"}, dt_allow),
        ({**good_dt, DATE_TIME_DI_LIVE_CONTEXT_FILE: "val p = LocalRaftTimeContextProvider.current\n"}, dt_allow),
        (
            {
                **good_dt,
                DATE_TIME_DI_LIVE_CONTEXT_FILE: (
                    good_dt[DATE_TIME_DI_LIVE_CONTEXT_FILE]
                    + "val p2 = LocalRaftPageBaseTimeContextProvider.current\n"
                ),
            },
            dt_allow,
        ),
        ({**good_dt, dt_ui: "val ok = 1\n"}, dt_allow),
        (good_dt, ((dt_ui, 1, " "),)),
        (good_dt, ((dt_ui, 0, "zero count"),)),
        (good_dt, ((dt_ui, -1, "negative count"),)),
        (good_dt, ((dt_ui, 1, "first"), (dt_ui, 1, "duplicate path"))),
    ):
        try:
            check_date_time_di_invariants(bad_sources, bad_allow)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: date/time DI checker accepted {bad_sources!r}")

    good_refusal = {
        "a.kt": (
            "// channelConversionServerWords in comments is fine\n"
            'val note = "channelConversionServerWords"\n'
            'val ok = code?.startsWith("channel_conversion_") == true\n'
        ),
    }
    check_server_refusal_surface_invariants(good_refusal)
    for bad_refusal in (
        {"a.kt": "val msg = channelConversionServerWords(code, err, true)\n"},
        {"a.kt": "internal fun channelConversionServerWords(): String? = null\n"},
    ):
        try:
            check_server_refusal_surface_invariants(bad_refusal)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: server-refusal checker accepted {bad_refusal!r}")

    good_wry = {
        DESKTOP_WRY_GATEWAY_FILE: (
            "import io.github.kdroidfilter.webview.wry.WryWebViewPanel\n"
            "val panel = WryWebViewPanel(initialUrl = \"about:blank\")\n"
            "replaceBlockingFocusMouseListener(panel) {}\n"
            "panel.addNavigateListener { true }\n"
            "io.github.kdroidfilter.webview.wry.loadUrl(id, url)\n"
        ),
        "compose/shared/src/desktopMain/kotlin/build/raft/app/Other.kt": (
            "// WryWebViewPanel and io.github.kdroidfilter.webview.wry in comments are fine\n"
            "val bridge: RaftDesktopWryBridge = gateway\n"
        ),
    }
    check_desktop_wry_off_edt_gateway(good_wry)
    for bad_wry in (
        {"other.kt": "val x = 1\n"},
        {**good_wry, "other.kt": "import io.github.kdroidfilter.webview.wry.WryWebViewPanel\n"},
        {**good_wry, "other.kt": "val p = WryWebViewPanel(\"about:blank\")\n"},
        {**good_wry, "other.kt": "io.github.kdroidfilter.webview.wry.setBounds(1u, 0, 0, 1, 1)\n"},
        {**good_wry, DESKTOP_WRY_GATEWAY_FILE: good_wry[DESKTOP_WRY_GATEWAY_FILE] + "panel.loadUrl(\"x\")\n"},
        {**good_wry, DESKTOP_WRY_GATEWAY_FILE: good_wry[DESKTOP_WRY_GATEWAY_FILE] + "panel.evaluateJavaScript(\"1\") {}\n"},
        {**good_wry, DESKTOP_WRY_GATEWAY_FILE: good_wry[DESKTOP_WRY_GATEWAY_FILE] + "panel.requestWebViewFocus()\n"},
        {**good_wry, DESKTOP_WRY_GATEWAY_FILE: good_wry[DESKTOP_WRY_GATEWAY_FILE].replace("replaceBlockingFocusMouseListener", "noop")},
    ):
        try:
            check_desktop_wry_off_edt_gateway(bad_wry)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: desktop Wry off-EDT gateway checker accepted {bad_wry!r}")

    fresh_legacy_page = "compose/shared/src/commonMain/kotlin/build/raft/app/LegacyPage.kt"
    fresh_legacy_gate = "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/LegacyStore.kt"
    fresh_good_store = "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/NewStore.kt"
    good_fresh = {
        FRESHNESS_LIVE_CATCH_UP_DECL_FILE: (
            "internal fun RaftLiveCatchUpEffect() { val g = RaftFreshnessGate(trackOutcome = true) }\n"
        ),
        FRESHNESS_GATE_DECL_FILE: "class RaftFreshnessGate(val trackOutcome: Boolean = false)\n",
        fresh_legacy_page: "fun P() { RaftLiveCatchUpEffect(serverId = id) {} }\n",
        fresh_legacy_gate: "val g = RaftFreshnessGate(nowMillis = clock)\n",
        fresh_good_store: (
            "// RaftLiveCatchUpEffect( in comments is ignored\n"
            "val g = RaftFreshnessGate(\n"
            "    nowMillis = clock,\n"
            "    trackOutcome = true,\n"
            ")\n"
        ),
    }
    fresh_cu_allow = ((fresh_legacy_page, 1, "legacy"),)
    fresh_gate_allow = ((fresh_legacy_gate, 1, "legacy"),)
    check_freshness_by_default_invariants(good_fresh, fresh_cu_allow, fresh_gate_allow)
    for bad_fresh, bad_cu, bad_gt in (
        # New RaftLiveCatchUpEffect outside allowlist
        ({**good_fresh, "new.kt": "fun N() { RaftLiveCatchUpEffect(id) {} }\n"}, fresh_cu_allow, fresh_gate_allow),
        # Second call in allowlisted file
        ({**good_fresh, fresh_legacy_page: good_fresh[fresh_legacy_page] * 2}, fresh_cu_allow, fresh_gate_allow),
        # Stale RaftLiveCatchUpEffect allowlist entry (must ratchet down)
        ({**good_fresh, fresh_legacy_page: "fun P() {}\n"}, fresh_cu_allow, fresh_gate_allow),
        # New RaftFreshnessGate without trackOutcome = true
        ({**good_fresh, "new_store.kt": "val g = RaftFreshnessGate(nowMillis = clock)\n"}, fresh_cu_allow, fresh_gate_allow),
        # New RaftFreshnessGate with trackOutcome = false
        ({**good_fresh, "new_store.kt": "val g = RaftFreshnessGate(trackOutcome = false)\n"}, fresh_cu_allow, fresh_gate_allow),
        # Stale RaftFreshnessGate allowlist entry (must ratchet down)
        ({**good_fresh, fresh_legacy_gate: "val g = RaftFreshnessGate(trackOutcome = true)\n"}, fresh_cu_allow, fresh_gate_allow),
    ):
        try:
            check_freshness_by_default_invariants(bad_fresh, bad_cu, bad_gt)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: freshness-by-default checker accepted {bad_fresh!r}")

    good_wc_kt = {
        "compose/web-container/src/androidMain/kotlin/A.kt": (
            "// @JavascriptInterface and .addJavascriptInterface( in comments are fine\n"
            'val note = "@JavascriptInterface addJavascriptInterface("\n'
            "WebViewCompat.addWebMessageListener(webView, name, origins, listener)\n"
        ),
    }
    good_wc_java = {
        "compose/androidApp/src/main/java/A.java": (
            "/* @JavascriptInterface in comment */\n"
            'String s = "addJavascriptInterface(";\n'
        ),
    }
    good_wc_gradle = (
        "// project(':shared') in comment is fine\n"
        "val q = '\"'\n"
        "// project(':core') after char quote is still a comment\n"
        "val r = \"\"\"hello\"\"\"\"\n"
        "// project(path = ':designsystem') after 4-quote raw string is still a comment\n"
        "dependencies { implementation(libs.androidx.webkit) }\n"
    )
    good_wc_native = {
        "compose/web-container/native/macos/Bridge.m": (
            "#pragma mark - Session's bridge\n"
            "int count = 1'000;\n"
            "int hex = 0xFF'FF;\n"
            "// dispatch_sync(dispatch_get_main_queue(), ^{}) in comment is fine\n"
            'const char *msg = "dispatch_sync("; dispatch_async(dispatch_get_main_queue(), ^{});\n'
        ),
    }
    check_web_container_invariants(good_wc_kt, good_wc_java, good_wc_gradle, good_wc_native)
    for bad_kt, bad_java, bad_gradle, bad_native in (
        ({**good_wc_kt, "bad.kt": "@JavascriptInterface\nfun post(s: String) {}\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "@get:JavascriptInterface\nval x: String get() = \"\"\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "@android.webkit.JavascriptInterface\nfun post(s: String) {}\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "import android.webkit.JavascriptInterface as Jsi\n@Jsi\nfun post(s: String) {}\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "import android.webkit.`JavascriptInterface` as Jsi\n@Jsi\nfun post(s: String) {}\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "typealias Jsi = android.webkit.JavascriptInterface\n@Jsi\nfun post(s: String) {}\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "@[Suppress(\"x\") JavascriptInterface]\nfun post(s: String) {}\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "@field:[JavascriptInterface]\nval x = 1\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "webView.addJavascriptInterface(bridge, \"x\")\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "WebView(ctx).apply { addJavascriptInterface(bridge, \"x\") }\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        ({**good_wc_kt, "bad.kt": "val ref = WebView::addJavascriptInterface\n"}, good_wc_java, good_wc_gradle, good_wc_native),
        (good_wc_kt, {**good_wc_java, "Bad.java": "@JavascriptInterface\npublic void f() {}\n"}, good_wc_gradle, good_wc_native),
        (good_wc_kt, {**good_wc_java, "Bad.java": "view.addJavascriptInterface(obj, \"x\");\n"}, good_wc_gradle, good_wc_native),
        (good_wc_kt, good_wc_java, "implementation(projects.shared)\n", good_wc_native),
        (good_wc_kt, good_wc_java, "implementation(projects.sharedData)\n", good_wc_native),
        (good_wc_kt, good_wc_java, "implementation(projects.core)\n", good_wc_native),
        (good_wc_kt, good_wc_java, 'implementation(project(":shared"))\n', good_wc_native),
        (good_wc_kt, good_wc_java, 'implementation(project(path = ":shared"))\n', good_wc_native),
        (good_wc_kt, good_wc_java, "implementation(project(':core'))\n", good_wc_native),
        (good_wc_kt, good_wc_java, 'implementation(project(":designsystem"))\n', good_wc_native),
        (good_wc_kt, good_wc_java, 'implementation(project(":realtime-socket"))\n', good_wc_native),
        (good_wc_kt, good_wc_java, "implementation(project(':shared-data'))\n", good_wc_native),
        (good_wc_kt, good_wc_java, 'implementation(project(":ui-cmp"))\n', good_wc_native),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "dispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "dispatch_sync_f(q, ctx, fn);\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "dispatch_barrier_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "dispatch_barrier_sync_f(q, ctx, fn);\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "#pragma mark - Session's bridge\ndispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.mm": "int n = 1'000;\ndispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "case'\"': dispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.m": "case'a': dispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.mm": "double a = 1e1'0; char c = '\"'; dispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.mm": "double a = 0x1.a'bp0; char c = '\"'; dispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.mm": "double a = 1e1'0; dispatch_sync(q, ^{}); double b = 1e2'0;\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.mm": "long x = time+1'000; char c = '\"'; dispatch_sync(q, ^{});\n"}),
        (good_wc_kt, good_wc_java, good_wc_gradle, {"compose/web-container/native/macos/Bad.mm": "long x = value-1'000; char c = '\"'; dispatch_sync(q, ^{});\n"}),
    ):
        try:
            check_web_container_invariants(bad_kt, bad_java, bad_gradle, bad_native)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: web-container checker accepted {(bad_kt, bad_java, bad_gradle, bad_native)!r}"
            )

    good_ios_plist = """<?xml version="1.0" encoding="UTF-8"?>
<plist version="1.0"><dict>
<key>NSCameraUsageDescription</key><string>Camera usage</string>
<key>NSMicrophoneUsageDescription</key><string>Microphone usage</string>
</dict></plist>
"""
    good_ios_strings_body = (
        '"NSCameraUsageDescription" = "Camera usage";\n'
        '"NSMicrophoneUsageDescription" = "Microphone usage";\n'
    )
    good_ios_localized = {
        f"{IOS_INFO_PLIST_APP_DIR}/{loc}.lproj/InfoPlist.strings": good_ios_strings_body
        for loc in IOS_REQUIRED_INFOPLIST_LOCALES
    }
    good_ios_kt = {
        "compose/web-container/src/iosMain/kotlin/Host.kt": (
            "class D : NSObject(), WKUIDelegateProtocol {\n"
            "  override fun webView(webView: WKWebView, requestMediaCapturePermissionForOrigin: WKSecurityOrigin) {}\n"
            "}\n"
        ),
    }
    check_ios_webview_media_capture_tcc_guard(good_ios_plist, good_ios_localized, good_ios_kt)
    bad_ios_tcc_cases = (
        # Missing NSMicrophoneUsageDescription in Info.plist
        (
            good_ios_plist.replace("<key>NSMicrophoneUsageDescription</key><string>Microphone usage</string>", ""),
            good_ios_localized,
            good_ios_kt,
        ),
        # Blank NSMicrophoneUsageDescription in Info.plist
        (
            good_ios_plist.replace("Microphone usage", "   "),
            good_ios_localized,
            good_ios_kt,
        ),
        # Missing NSCameraUsageDescription in Info.plist
        (
            good_ios_plist.replace("<key>NSCameraUsageDescription</key><string>Camera usage</string>", ""),
            good_ios_localized,
            good_ios_kt,
        ),
        # Missing one required locale
        (
            good_ios_plist,
            {k: v for k, v in good_ios_localized.items() if "/ja.lproj/" not in k},
            good_ios_kt,
        ),
        # Blank microphone entry in one locale
        (
            good_ios_plist,
            {
                **good_ios_localized,
                f"{IOS_INFO_PLIST_APP_DIR}/ko.lproj/InfoPlist.strings": (
                    '"NSCameraUsageDescription" = "Camera";\n"NSMicrophoneUsageDescription" = "   ";\n'
                ),
            },
            good_ios_kt,
        ),
        # Commented-out microphone entry in one locale
        (
            good_ios_plist,
            {
                **good_ios_localized,
                f"{IOS_INFO_PLIST_APP_DIR}/en.lproj/InfoPlist.strings": (
                    '"NSCameraUsageDescription" = "Camera";\n// "NSMicrophoneUsageDescription" = "Mic";\n'
                ),
            },
            good_ios_kt,
        ),
        # WKUIDelegateProtocol missing requestMediaCapturePermissionForOrigin override
        (
            good_ios_plist,
            good_ios_localized,
            {
                "compose/shared/src/iosMain/kotlin/Bad.kt": (
                    "class D : NSObject(), WKUIDelegateProtocol {\n"
                    "  // requestMediaCapturePermissionForOrigin in comment does not count\n"
                    "}\n"
                ),
            },
        ),
        # Empty iosMain scan (fail-closed)
        (
            good_ios_plist,
            good_ios_localized,
            {"compose/shared/src/iosMain/kotlin/NoDelegate.kt": "class Plain\n"},
        ),
    )
    for bad_plist, bad_loc, bad_kt in bad_ios_tcc_cases:
        try:
            check_ios_webview_media_capture_tcc_guard(bad_plist, bad_loc, bad_kt)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: iOS WebView TCC guard accepted {(bad_plist, bad_loc, bad_kt)!r}"
            )

    good_no_middle_gaps = {
        "compose/shared/src/commonMain/kotlin/build/raft/app/thread/ThreadPaging.kt": (
            "// ThreadTimelineGapRow and crossGaps in comment are ignored\n"
            'val note = "timelineGaps fillTimelineGap FillTimelineGap ThreadFillTimelineGapAction"\n'
            "val p = dataSource.durableOlderPageIfCurrent(route, ctx, beforeSeq, ownerId)\n"
        ),
        "compose/shared-data/src/commonMain/kotlin/build/raft/app/network/sync/ThreadDurableLastKnownReader.kt": (
            "data class Before(val beforeSeq: Long, val limit: Int)\n"
        ),
    }
    check_no_middle_timeline_gap_rows(good_no_middle_gaps)
    for bad_middle_gaps in (
        # Fail-closed: missing shared-data root
        {"compose/shared/src/commonMain/kotlin/A.kt": "val x = 1\n"},
        # Fail-closed: missing shared root
        {"compose/shared-data/src/commonMain/kotlin/B.kt": "val x = 1\n"},
        # Retired file resurrected
        {**good_no_middle_gaps, RETIRED_MIDDLE_TIMELINE_GAP_FILE: "package build.raft.app\n"},
        # Every forbidden token rejected in shared and shared-data
        {**good_no_middle_gaps, "compose/shared/src/commonMain/kotlin/A.kt": "ThreadTimelineGapRow()\n"},
        {**good_no_middle_gaps, "compose/shared/src/commonMain/kotlin/A.kt": "val g: ThreadTimelineGap? = null\n"},
        {**good_no_middle_gaps, "compose/shared/src/commonMain/kotlin/A.kt": "val xs = payload.timelineGaps\n"},
        {**good_no_middle_gaps, "compose/shared/src/commonMain/kotlin/A.kt": "paging.fillTimelineGap(1L, 5L)\n"},
        {**good_no_middle_gaps, "compose/shared/src/commonMain/kotlin/A.kt": "SharedThreadIntent.FillTimelineGap(1L, 5L)\n"},
        {**good_no_middle_gaps, "compose/shared/src/commonMain/kotlin/A.kt": "if (action == ThreadFillTimelineGapAction) Unit\n"},
        {**good_no_middle_gaps, "compose/shared-data/src/commonMain/kotlin/B.kt": "data class Before(val crossGaps: Boolean)\n"},
    ):
        try:
            check_no_middle_timeline_gap_rows(bad_middle_gaps)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: middle timeline gap checker accepted {bad_middle_gaps!r}")

    good_alpha_rows = {
        THREAD_TIMELINE_ALPHA_ROW_FILES[0]: (
            "// Modifier.alpha(if (loadingRevealed) 1f else 0f) in comment is ignored\n"
            "val c = RaftColor.TextBlack.copy(alpha = 0.4f)\n"
            "Box(modifier = Modifier.fillMaxWidth())\n"
        ),
    }
    check_no_alpha_zero_loading_row(good_alpha_rows)
    for bad_alpha in (
        {},
        {
            THREAD_TIMELINE_ALPHA_ROW_FILES[0]: "Column(Modifier.alpha(if (loadingRevealed) 1f else 0f)) {}\n",
        },
        {
            THREAD_TIMELINE_ALPHA_ROW_FILES[0]: "Column(Modifier.alpha(if (!loadingRevealed) 0.0f else 1f)) {}\n",
        },
        {
            THREAD_TIMELINE_ALPHA_ROW_FILES[0]: "Column(Modifier.alpha(0f)) {}\n",
        },
    ):
        try:
            check_no_alpha_zero_loading_row(bad_alpha)
        except Violation:
            pass
        else:
            raise SystemExit(f"self-test: alpha-zero loading row checker accepted {bad_alpha!r}")

    ptr_guarded = "compose/shared/src/commonMain/kotlin/build/raft/app/GuardedPage.kt"
    ptr_outer = "compose/shared/src/commonMain/kotlin/build/raft/app/OuterGuardedPage.kt"
    ptr_allow = ((ptr_outer, 1, "outer when excludes Loading"),)
    good_ptr = {
        PULL_REFRESH_DEFINITION_FILE: (
            "internal fun RaftPullToRefresh(enabled: Boolean = true, content: () -> Unit) {}\n"
            "internal fun RaftStorePullToRefreshBox(enabled: Boolean = true, content: () -> Unit) {\n"
            "    RaftPullToRefresh(enabled = enabled, content = content)\n"
            "}\n"
        ),
        ptr_guarded: (
            "// RaftStorePullToRefreshBox(refreshing = r, onRefresh = {}) in comment is ignored\n"
            'val note = "RaftPullToRefresh(isRefreshing = r, onRefresh = {})"\n'
            "RaftStorePullToRefreshBox(\n"
            "    refreshing = list.refreshing,\n"
            "    onRefresh = actions.onRefresh,\n"
            "    enabled = list.phase != FeedbackTicketsListPhase.Loading,\n"
            ") {\n"
            "    when (list.phase) {\n"
            "        FeedbackTicketsListPhase.Loading -> RaftCenteredLoading()\n"
            "        else -> LazyColumn {}\n"
            "    }\n"
            "}\n"
        ),
        ptr_outer: (
            "RaftPullToRefresh(isRefreshing = r, onRefresh = onRefresh) {\n"
            "    LazyColumn { items(rows) { Row() } }\n"
            "}\n"
        ),
    }
    check_pull_refresh_guards(good_ptr, ptr_allow)
    for bad_ptr_sources, bad_ptr_allow in (
        # Omitted enabled with inline RaftCenteredLoading
        (
            {
                **good_ptr,
                "compose/shared/src/commonMain/kotlin/build/raft/app/Bad1.kt": (
                    "RaftStorePullToRefreshBox(refreshing = r, onRefresh = {}) {\n"
                    "    RaftCenteredLoading()\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Omitted enabled with inline .Loading state
        (
            {
                **good_ptr,
                "compose/shared/src/commonMain/kotlin/build/raft/app/Bad2.kt": (
                    "RaftStorePullToRefreshBox(refreshing = r, onRefresh = {}) {\n"
                    "    if (state.phase == Phase.Loading) Box {}\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Omitted enabled with inline loading = true
        (
            {
                **good_ptr,
                "compose/shared/src/commonMain/kotlin/build/raft/app/Bad3.kt": (
                    "RaftPullToRefresh(isRefreshing = r, onRefresh = {}) {\n"
                    "    StateBlock(loading = true)\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Omitted enabled in non-allowlisted file (even when loading is in a child composable)
        (
            {
                **good_ptr,
                "compose/shared/src/commonMain/kotlin/build/raft/app/Bad4.kt": (
                    "RaftStorePullToRefreshBox(refreshing = r, onRefresh = {}) {\n"
                    "    Content(model = model)\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Unconditional enabled = true
        (
            {
                **good_ptr,
                "compose/shared/src/commonMain/kotlin/build/raft/app/Bad5.kt": (
                    "RaftStorePullToRefreshBox(refreshing = r, onRefresh = {}, enabled = true) {\n"
                    "    Content()\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Unconditional enabled = !false / (true)
        (
            {
                **good_ptr,
                "compose/shared/src/commonMain/kotlin/build/raft/app/Bad6.kt": (
                    "RaftPullToRefresh(isRefreshing = r, onRefresh = {}, enabled = ( !false )) {\n"
                    "    Content()\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Allowlisted outer-guarded file that adds inline RaftCenteredLoading inside body
        (
            {
                **good_ptr,
                ptr_outer: (
                    "RaftPullToRefresh(isRefreshing = r, onRefresh = onRefresh) {\n"
                    "    RaftCenteredLoading()\n"
                    "}\n"
                ),
            },
            ptr_allow,
        ),
        # Second unguarded call in allowlisted file
        (
            {**good_ptr, ptr_outer: good_ptr[ptr_outer] * 2},
            ptr_allow,
        ),
        # Stale allowlist entry
        (
            {**good_ptr, ptr_outer: "val plain = 1\n"},
            ptr_allow,
        ),
        # Empty scan (fail-closed)
        (
            {"compose/shared/src/commonMain/kotlin/build/raft/app/NoPtr.kt": "val x = 1\n"},
            (),
        ),
    ):
        try:
            check_pull_refresh_guards(bad_ptr_sources, bad_ptr_allow)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: pull-refresh guard accepted {(bad_ptr_sources, bad_ptr_allow)!r}"
            )

    # Self-test #raft-feature-flag:#53 client_default_on 1:1 registry guard.
    check_client_default_on_feature_flags_guard(
        'const val MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY: String = "mobile_activity_inplace_v1"\n'
        'val SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS: Set<String> =\n'
        '    setOf(MOBILE_ACTIVITY_INPLACE_V1_FEATURE_FLAG_KEY)\n'
    )
    check_client_default_on_feature_flags_guard(
        'val SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS = setOf("mobile_activity_inplace_v1")\n'
    )
    for bad_default_on_src in (
        # Extra key added without server registration
        'const val A: String = "mobile_activity_inplace_v1"\n'
        'const val B: String = "unregistered_default_on_v0"\n'
        'val SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS = setOf(A, B)\n',
        # Frozen key removed (empty set)
        'val SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS: Set<String> = emptySet()\n',
        # Declaration missing (fail-closed)
        'const val OTHER = "x"\n',
        # Unresolvable identifier
        'val SERVER_FEATURE_FLAG_CLIENT_DEFAULT_ON_KEYS = setOf(UNKNOWN_CONST)\n',
    ):
        try:
            check_client_default_on_feature_flags_guard(bad_default_on_src)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: client_default_on guard accepted {bad_default_on_src!r}"
            )

    # Self-test #proj-mobile:#548 Compose performance guardrails (Modifier.composed + unkeyed Lazy items).
    good_perf_sources = {
        "compose/shared/src/commonMain/kotlin/build/raft/app/GoodList.kt": (
            "// Comment mentioning composed { and items(rows) must be ignored.\n"
            "/* Nested /* composed { items(x) */ comment */\n"
            'val doc = """composed { items(x) }"""\n'
            "fun render(rows: List<String>) {\n"
            "    items(rows, key = { it }) { Text(it) }\n"
            "    itemsIndexed(rows, key = { _, r -> r }) { _, r -> Text(r) }\n"
            "    items(3) { ShimmerRow() }\n"
            "    // unkeyed-items: static 2-row footer\n"
            "    items(rows.size) { idx -> Text(rows[idx]) }\n"
            "}\n"
            "// composed-ok: temporary platform bridge\n"
            "fun Modifier.okMod() = composed { this }\n"
            "object Defaults {\n"
            "    fun <T> items(servers: List<T>, shown: Int): List<T> = servers.take(shown)\n"
            "}\n"
        ),
        "compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": (
            "fun Modifier.legacy() = composed { this }\n"
        ),
    }
    check_compose_perf_guardrails(
        good_perf_sources,
        composed_ceilings={"compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": 1},
        unkeyed_items_ceilings={},
    )
    # Ratchet allows legacy files to drop down to 0 without failing CI.
    check_compose_perf_guardrails(
        {"compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": "fun clean() = Unit\n"},
        composed_ceilings={"compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": 1},
        unkeyed_items_ceilings={"compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": 2},
    )
    for bad_perf_sources in (
        # New Modifier.composed outside ceiling (shared and designsystem)
        {"compose/shared/src/commonMain/kotlin/build/raft/app/Bad.kt": "fun Modifier.bad() = composed { this }\n"},
        {
            "compose/designsystem/src/commonMain/kotlin/build/raft/designsystem/BadDs.kt": (
                "fun Modifier.badDs() = composed { this }\n"
            )
        },
        # New unkeyed Lazy items() (shared and designsystem)
        {"compose/shared/src/commonMain/kotlin/build/raft/app/Bad.kt": "fun list(xs: List<String>) { items(xs) { Text(it) } }\n"},
        {
            "compose/designsystem/src/commonMain/kotlin/build/raft/designsystem/BadDsList.kt": (
                "fun list(xs: List<String>) { items(xs) { Text(it) } }\n"
            )
        },
        # New unkeyed itemsIndexed()
        {"compose/shared/src/commonMain/kotlin/build/raft/app/Bad.kt": "fun list(xs: List<String>) { itemsIndexed(xs) { _, x -> Text(x) } }\n"},
        # Exceeding legacy ceiling
        {
            "compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": (
                "fun Modifier.a() = composed { this }\nfun Modifier.b() = composed { this }\n"
            )
        },
        # Empty scan (fail-closed)
        {},
    ):
        try:
            check_compose_perf_guardrails(
                bad_perf_sources,
                composed_ceilings={"compose/shared/src/commonMain/kotlin/build/raft/app/LegacyFile.kt": 1},
                unkeyed_items_ceilings={},
            )
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: compose perf guardrail accepted {bad_perf_sources!r}"
            )

    # Self-test #proj-mobile:#672 iOS completionHandler non-null guard (WebKit + Apple ObjC APIs).
    good_ios_completion_sources = {
        "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/WebMediaSilencerIos.kt": (
            "import platform.WebKit.WKWebView\n"
            "import platform.WebKit.WKDownload\n"
            "// Comment mentioning closeAllMediaPresentationsWithCompletionHandler(null), "
            "evaluateJavaScript(s, null), and download.cancel(null) is ignored.\n"
            'val note = "evaluateJavaScript(s, completionHandler = null)"\n'
            "private val NoOp: () -> Unit = {}\n"
            "private val NoOpJs: (Any?, NSError?) -> Unit = { _, _ -> }\n"
            "private val NoOpDownload: (NSData?) -> Unit = { _ -> }\n"
            "fun f(w: WKWebView, d: WKDownload, scope: CoroutineScope, cb: (Any?) -> Unit) {\n"
            "    w.setAllMediaPlaybackSuspended(true, NoOp)\n"
            "    w.pauseAllMediaPlaybackWithCompletionHandler(NoOp)\n"
            "    w.closeAllMediaPresentationsWithCompletionHandler(NoOp)\n"
            "    w.setAllMediaPlaybackSuspended(false) {}\n"
            "    w.evaluateJavaScript(\"1\", completionHandler = NoOpJs)\n"
            "    w.evaluateJavaScript(\"1\", null, WKContentWorld.defaultClientWorld, NoOpJs)\n"
            "    w.evaluateJavaScript(\"'1'\", null, WKContentWorld.defaultClientWorld) { _, _ -> }\n"
            "    w.evaluateJavaScript(javaScriptString = \"1\", completionHandler = NoOpJs, inContentWorld = world, inFrame = null)\n"
            "    w.takeSnapshotWithConfiguration(completionHandler = NoOpJs, snapshotConfiguration = null)\n"
            "    w.takeSnapshotWithConfiguration(null) { _, _ -> }\n"
            "    w.doSomethingWithCompletionHandler(completionHandler = NoOp, config = null)\n"
            "    store.removeDataStoreForIdentifier(uuid) { _ -> }\n"
            "    d.cancel(NoOpDownload)\n"
            "    scope.cancel()\n"
            "    scope.cancel(cause = null)\n"
            "    cb(null)\n"
            "}\n"
            "fun invokeDelegate(completionHandler: (NSURL?) -> Unit) {\n"
            "    completionHandler(null)\n"
            "}\n"
        ),
        "compose/shared/src/iosMain/kotlin/build/raft/app/NonWebKitComment.kt": (
            "// This helper does not use platform.WebKit\n"
            "fun cancelScope(scope: CoroutineScope) { scope.cancel(null) }\n"
        ),
    }
    good_apple_native_sources = {
        "compose/iosApp/iosApp/Host/Sample.m": (
            "// completionHandler:nil in comment is ignored\n"
            'NSString *s = @"withCompletionHandler:nil";\n'
            "[[UIApplication sharedApplication] openURL:url options:@{} completionHandler:^(BOOL ok) { (void)ok; }];\n"
            "[[UNUserNotificationCenter currentNotificationCenter] setBadgeCount:0 withCompletionHandler:^(NSError *e) { (void)e; }];\n"
        ),
    }
    check_no_null_ios_completion_handlers(good_ios_completion_sources, good_apple_native_sources)
    base_good_ios_file = good_ios_completion_sources[
        "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/WebMediaSilencerIos.kt"
    ]
    for bad_webkit_sources in (
        # Fail-closed: empty scan or missing anchor APIs
        {},
        {"compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/Empty.kt": "fun f() = Unit\n"},
        {
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/OnlyMedia.kt": (
                "fun f(w: WKWebView) { w.closeAllMediaPresentationsWithCompletionHandler {} }\n"
            )
        },
        {
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/OnlyEval.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(\"1\") { _, _ -> } }\n"
            )
        },
        # Media APIs
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadClose.kt": (
                "fun f(w: WKWebView) { w.closeAllMediaPresentationsWithCompletionHandler(null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadCloseNamed.kt": (
                "fun f(w: WKWebView) { w.closeAllMediaPresentationsWithCompletionHandler(completionHandler = null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadPause.kt": (
                "fun f(w: WKWebView) { w.pauseAllMediaPlaybackWithCompletionHandler(null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadSuspend.kt": (
                "fun f(w: WKWebView) { w.setAllMediaPlaybackSuspended(true, null) }\n"
            ),
        },
        # evaluateJavaScript (named, positional, generic-arg, comparison-arg, implicit receiver, >4000-char arg, nested parens, cast, 4-arg multiline trailing comma)
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalNamed.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(script, completionHandler = null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalPos.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(\"1\", null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalGenericArg.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(mapOf<String, Int>(\"a\" to 1).toString(), null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalComparisonArg.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(if (a < b) s1 else s2, null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalImplicitReceiver.kt": (
                "fun f(w: WKWebView) { w.apply { evaluateJavaScript(\"1\", null) } }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalLongScript.kt": (
                'fun f(w: WKWebView) { w.evaluateJavaScript("""' + ("x" * 4500) + '""", null) }\n'
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalNestedParens.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(\"1\", ((null))) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadEvalCastNull.kt": (
                "fun f(w: WKWebView) { w.evaluateJavaScript(\"1\", null as ((Any?, NSError?) -> Unit)?) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadEval4Arg.kt": (
                "fun f(w: WKWebView) {\n"
                "    w.evaluateJavaScript(\n"
                "        buildScript(a, b),\n"
                "        null,\n"
                "        WKContentWorld.defaultClientWorld,\n"
                "        null,\n"
                "    )\n"
                "}\n"
            ),
        },
        # WKDownload.cancel(null) and named completionHandler = null
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadDownload.kt": (
                "import platform.WebKit.WKDownload\n"
                "fun f(d: WKDownload) { d.cancel(null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadDownloadNamed.kt": (
                "import platform.WebKit.WKDownload\n"
                "fun f(d: WKDownload) { d.cancel(completionHandler = null) }\n"
            ),
        },
        # Generic *WithCompletionHandler and other WebKit/Apple completion APIs
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadArchive.kt": (
                "fun f(w: WKWebView) { w.createWebArchiveDataWithCompletionHandler(null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadSnapshot.kt": (
                "fun f(w: WKWebView) { w.takeSnapshotWithConfiguration(null, null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/BadRemoveDataStore.kt": (
                "fun f(uuid: NSUUID) { WKWebsiteDataStore.removeDataStoreForIdentifier(uuid, null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadBadgeNamed.kt": (
                "fun f(c: UNUserNotificationCenter) { c.setBadgeCount(0, withCompletionHandler = null) }\n"
            ),
        },
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadBadgePos.kt": (
                "fun f(c: UNUserNotificationCenter) { c.setBadgeCount(0, null) }\n"
            ),
        },
        # Inside string interpolation ${...}
        {
            **good_ios_completion_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadTemplate.kt": (
                'fun f(w: WKWebView) { val s = "${w.evaluateJavaScript("1", null)}" }\n'
            ),
        },
        # Ensure base file itself fails if a null call is appended
        {
            "compose/web-container/src/iosMain/kotlin/build/raft/webcontainer/WebMediaSilencerIos.kt": (
                base_good_ios_file + "\nfun extra(w: WKWebView) { w.setCookie(c, null) }\n"
            )
        },
    ):
        try:
            check_no_null_ios_completion_handlers(bad_webkit_sources)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: iOS completionHandler guard accepted {bad_webkit_sources!r}"
            )
    for bad_native_sources in (
        {},
        {
            "compose/iosApp/iosApp/Host/BadOpen.m": (
                "[[UIApplication sharedApplication] openURL:url options:@{} completionHandler:nil];\n"
            )
        },
        {
            "compose/iosApp/iosApp/Host/BadBadge.m": (
                "[[UNUserNotificationCenter currentNotificationCenter] setBadgeCount:count withCompletionHandler:nil];\n"
            )
        },
        {
            "compose/iosApp/iosApp/BadSwift.swift": (
                "UNUserNotificationCenter.current().setBadgeCount(0, withCompletionHandler: nil)\n"
            )
        },
    ):
        try:
            check_no_null_ios_completion_handlers(good_ios_completion_sources, bad_native_sources)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: Apple native completionHandler guard accepted {bad_native_sources!r}"
            )

    good_channel_entity_sources = {
        CHANNEL_ENTITY_STORE_ANCHOR_FILES[0]: (
            "// Retired applyChannelMetadataUpdated / LocalRaftChannelKinds in comment is ignored.\n"
            'val note = "patchChannelProfile channelRenamedEvents"\n'
            "class SharedChannelEntityStore\n"
        ),
        CHANNEL_ENTITY_STORE_ANCHOR_FILES[1]: (
            "val LocalChannelEntityStore = Unit\n"
        ),
    }
    check_channel_entity_store_ssot_invariants(good_channel_entity_sources)
    for bad_channel_entity_sources in (
        # Fail-closed: missing anchor files / scan prefixes
        {},
        {CHANNEL_ENTITY_STORE_ANCHOR_FILES[0]: "class SharedChannelEntityStore\n"},
        {CHANNEL_ENTITY_STORE_ANCHOR_FILES[1]: "val LocalChannelEntityStore = Unit\n"},
        # Retired fan-out / broadcast / LocalRaftChannelKinds symbols
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadFanout.kt": (
                "fun f() { store.applyChannelMetadataUpdated() }\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/BadHub.kt": (
                "fun f() { hub.patchChannelProfile() }\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/BadFlow.kt": (
                "val x = channelRenamedEvents\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadKinds.kt": (
                "fun f() { val k = LocalRaftChannelKinds.current }\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadKindsHelper.kt": (
                "fun f() { val k = currentRaftChannelKinds() }\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadKindsRemember.kt": (
                "fun f() { val k = rememberRaftChannelKindsState(state) }\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/BadIntent.kt": (
                "val i = SharedHomeIntent.ChannelProfileUpdated()\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/BadActivityIntent.kt": (
                "val i = SharedActivityIntent.ChannelRenamed\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadSink.kt": (
                "val s = channelProfileUpdateSink\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared-data/src/commonMain/kotlin/build/raft/app/data/BadWithMeta.kt": (
                "fun f() = row.withChannelMetadata()\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/iosMain/kotlin/build/raft/app/BadIosPlatformLeak.kt": (
                "fun f() { val k = LocalRaftChannelKinds.current }\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadSettingsCb.kt": (
                "fun f(onChannelMetadataUpdated: () -> Unit) = onChannelMetadataUpdated()\n"
            ),
        },
        {
            **good_channel_entity_sources,
            "compose/shared/src/commonMain/kotlin/build/raft/app/BadSearchGlyph.kt": (
                "fun f() = homeSearchChannelGlyph()\n"
            ),
        },
    ):
        try:
            check_channel_entity_store_ssot_invariants(bad_channel_entity_sources)
        except Violation:
            pass
        else:
            raise SystemExit(
                f"self-test: channel entity SSOT guard accepted {bad_channel_entity_sources!r}"
            )

    print("check_source_constraints self-test passed")


def main(argv: list[str]) -> int:
    if len(argv) == 2 and argv[1] == "--self-test":
        self_test()
        return 0
    if len(argv) != 1:
        print(__doc__, file=sys.stderr)
        return 2
    try:
        run(REPO_ROOT)
    except Violation as violation:
        print(f"source-constraint violation: {violation}", file=sys.stderr)
        return 1
    print(
        "source constraints hold (1.15.0 conditional interaction state, task #82 native Apple, "
        "#3823 no production runBlocking, #3845 Native-safe test names, "
        "1.17.1 NSInvocation object return, #264 no top-level/object snapshot state, "
        "dm:@artin:#2 date/time DI invariants, #proj-mobile:#319 server refusal invariants, "
        "#wg-mobile-sync:bf308ade desktop Wry off-EDT gateway, "
        "#wg-mobile-feedback:#274 freshness by default, "
        "dm:@artin:#6 web-container security & module boundary invariants, "
        "#wg-mobile-feedback:#308 iOS WebView media capture TCC guard, "
        "#proj-mobile:#388 no middle timeline gap rows, #proj-mobile:#386 no alpha-zero loading row & pull-refresh loading guards, "
        "#proj-mobile:#548 Compose perf guardrails (no new Modifier.composed / unkeyed Lazy items), "
        "#proj-mobile:#672 iOS WebKit/Apple non-null completion handlers, "
        "#proj-mobile:#778 channel entity store SSOT ratchet)"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
