#!/usr/bin/env bash
set -euo pipefail

# The iOS release must refuse to publish unless reviewed zh-CN, en and ja notes
# are all present; otherwise TestFlight silently ships a build with missing or
# stale notes for some locales.
python3 - <<'PY'
from pathlib import Path

workflow = Path(".github/workflows/ios-release.yml").read_text()

required_files = (
    '${SLOCK_RELEASE_CHANGELOG_PLATFORM_DIR}/zh-CN.md',
    '${SLOCK_RELEASE_CHANGELOG_PLATFORM_DIR}/en.md',
    '${SLOCK_RELEASE_CHANGELOG_PLATFORM_DIR}/ja.md',
)
platform_guard = next(
    line for line in workflow.splitlines()
    if line.lstrip().startswith("if [ -s") and "SLOCK_RELEASE_CHANGELOG_PLATFORM_DIR" in line
)
for required_file in required_files:
    if required_file not in platform_guard:
        raise SystemExit(f"iOS workflow does not require {required_file}")

if workflow.count('export SLOCK_RELEASE_CHANGELOG_JA_FILE=') != 2:
    raise SystemExit("iOS workflow must export Japanese notes for platform and legacy layouts")
if workflow.count("changelog is incomplete; zh-CN.md, en.md, and ja.md are all required.") != 2:
    raise SystemExit("iOS workflow must fail closed on incomplete platform and legacy notes")
if "unset SLOCK_RELEASE_CHANGELOG_ZH_FILE SLOCK_RELEASE_CHANGELOG_EN_FILE SLOCK_RELEASE_CHANGELOG_JA_FILE" not in workflow:
    raise SystemExit("iOS workflow fallback must clear all reviewed-note variables")

print("iOS Hands release notes locale guard: PASS")
PY

# Audit tag helper must accept both canonical release/X.Y.Z and platform-ahead
# release/X.Y.Z-ios branches (SOP §3.1) while rejecting arbitrary branch names.
python3 - <<'PY'
import re
from pathlib import Path

script = Path("scripts/create_ios_release_audit_tag.sh").read_text()
match = re.search(r'\[\[ "\$\{RELEASE_BRANCH\}" =~ ([^ ]+) \]\]', script)
if not match:
    raise SystemExit("Could not locate RELEASE_BRANCH regex in scripts/create_ios_release_audit_tag.sh")
pattern = re.compile(match.group(1))
for good in ("release/1.29.0", "release/1.29.0-ios", "release-1.29.0"):
    if not pattern.match(good):
        raise SystemExit(f"Audit tag branch regex must accept {good!r}: {match.group(1)}")
for bad in ("main", "release/1.29.0-android", "release/1.29.0-ios-extra", "agent/lagoon/test"):
    if pattern.match(bad):
        raise SystemExit(f"Audit tag branch regex must reject {bad!r}: {match.group(1)}")
print("iOS audit tag branch regex guard: PASS")
PY

# Simulator and QA carrier builds must pass RAFT_GIT_COMMIT explicitly to xcodebuild,
# Info.plist must expand $(RAFT_GIT_COMMIT), and Stamp Hands Build Metadata must run
# AFTER Embed App Extensions with $(TARGET_BUILD_DIR)/$(INFOPLIST_PATH) in inputPaths
# (Xcode 27 runs ProcessInfoPlistFile after Embed App Extensions due to privacy-manifest
# scanning of RaftShareExtension.appex; an earlier phase skips stamping with a warning).
python3 - <<'PY'
import re
from pathlib import Path

sim_workflow = Path(".github/workflows/ios-simulator-app.yml").read_text()
if 'RAFT_GIT_COMMIT="$RAFT_GIT_COMMIT"' not in sim_workflow:
    raise SystemExit(
        'ios-simulator-app.yml must pass RAFT_GIT_COMMIT="$RAFT_GIT_COMMIT" to xcodebuild'
    )

qa_workflow = Path(".github/workflows/qa-acceptance-ios.yml").read_text()
if 'RAFT_GIT_COMMIT="$GITHUB_SHA"' not in qa_workflow:
    raise SystemExit(
        'qa-acceptance-ios.yml must pass RAFT_GIT_COMMIT="$GITHUB_SHA" to xcodebuild'
    )

info_plist = Path("compose/iosApp/iosApp/Info.plist").read_text()
if "<key>HandsBuildCommit</key>\n        <string>$(RAFT_GIT_COMMIT)</string>" not in info_plist:
    raise SystemExit("compose/iosApp/iosApp/Info.plist must bind HandsBuildCommit to $(RAFT_GIT_COMMIT)")

# The Hands address and client key come from the release build only, never from this public source.
release_workflow = Path(".github/workflows/ios-release.yml").read_text()
bridge = Path("compose/iosApp/iosApp/Host/HRBridgeModule.m").read_text()
for plist_key, setting in (("RaftHandsBaseURL", "RAFT_HANDS_BASE_URL"), ("RaftHandsClientKey", "RAFT_HANDS_CLIENT_KEY")):
    if f"<key>{plist_key}</key>\n        <string>$({setting})</string>" not in info_plist:
        raise SystemExit(f"Info.plist must bind {plist_key} to $({setting})")
    if not re.search(rf'"{setting}=[^"$]+"', release_workflow):
        raise SystemExit(f"ios-release.yml must pass {setting} to xcodebuild")
if '@"https://hands.build' in bridge or '@"qk_' in bridge:
    raise SystemExit("HRBridgeModule.m must not hard-code the Hands address or client key")

pbxproj = Path("compose/iosApp/iosApp.xcodeproj/project.pbxproj").read_text()
target_match = re.search(
    r'7555FF7A242A565900829871 /\* iosApp \*/ = \{.*?buildPhases = \((.*?)\);',
    pbxproj,
    re.S,
)
if not target_match:
    raise SystemExit("Could not locate iosApp target buildPhases in project.pbxproj")
phases = target_match.group(1)
embed_idx = phases.find("E36000050000000000000001 /* Embed App Extensions */")
stamp_idx = phases.find("D4C7A0122E15000100C0DE01 /* Stamp Hands Build Metadata */")
if embed_idx < 0 or stamp_idx < 0 or stamp_idx < embed_idx:
    raise SystemExit(
        "Stamp Hands Build Metadata must be ordered AFTER Embed App Extensions in iosApp buildPhases"
    )

phase_match = re.search(
    r'D4C7A0122E15000100C0DE01 /\* Stamp Hands Build Metadata \*/ = \{(.*?)\};',
    pbxproj,
    re.S,
)
if not phase_match:
    raise SystemExit("Could not locate Stamp Hands Build Metadata phase definition in project.pbxproj")
phase_body = phase_match.group(1)
if '"$(TARGET_BUILD_DIR)/$(INFOPLIST_PATH)"' not in phase_body:
    raise SystemExit(
        'Stamp Hands Build Metadata must declare "$(TARGET_BUILD_DIR)/$(INFOPLIST_PATH)" in inputPaths'
    )
if "alwaysOutOfDate = 1;" not in phase_body:
    raise SystemExit("Stamp Hands Build Metadata must set alwaysOutOfDate = 1")

print("iOS Simulator HandsBuildCommit xcodebuild & phase-order guard: PASS")
PY

# ios-simulator-app.yml must expose the Debug/Release configuration option (#proj-mobile:#552),
# keep Debug as default, stamp configuration into metadata.json via stamp_ios_xcode_lane.py,
# and check binary QA-bootstrap exclusion on Release Simulator builds.
python3 - <<'PY'
import json
import os
import stat
import subprocess
import sys
import tempfile
from pathlib import Path

sim_workflow = Path(".github/workflows/ios-simulator-app.yml").read_text()
for required in (
    "configuration:",
    'default: "Debug"',
    "-Pkotlin.native.cocoapods.configuration=Release",
    "-Pkotlin.native.cocoapods.configuration=Debug",
    '-configuration "$BUILD_CONFIG"',
    "DerivedData/Build/Products/${BUILD_CONFIG}-iphonesimulator",
    "RAFT_BUILD_CONFIGURATION: ${{ steps.config.outputs.configuration }}",
    "check_ios_qa_bootstrap_exclusion.py",
):
    if required not in sim_workflow:
        raise SystemExit(f"ios-simulator-app.yml missing required configuration contract snippet: {required!r}")

with tempfile.TemporaryDirectory() as tmp:
    tmp_path = Path(tmp)
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    for name, body in (
        ("xcodebuild", "#!/bin/sh\nprintf 'Xcode 27.1\\nBuild version 27B100\\n'\n"),
        ("xcrun", "#!/bin/sh\nprintf '27.1\\n'\n"),
    ):
        tool = bin_dir / name
        tool.write_text(body)
        tool.chmod(tool.stat().st_mode | stat.S_IXUSR)

    base_env = {
        **os.environ,
        "PATH": f"{bin_dir}:{os.environ.get('PATH', '')}",
        "XCODE_APP_PATH": "/Applications/Xcode_27.1.app",
        "RAFT_DEFAULT_XCODE_APP": "/Applications/Xcode_27.1.app",
    }
    for cfg in ("Debug", "Release"):
        meta = tmp_path / f"metadata-{cfg}.json"
        meta.write_text('{"platform": "ios-simulator"}\n')
        subprocess.run(
            [sys.executable, "scripts/ci/stamp_ios_xcode_lane.py", str(meta)],
            env={**base_env, "RAFT_BUILD_CONFIGURATION": cfg},
            check=True,
            capture_output=True,
            text=True,
        )
        data = json.loads(meta.read_text())
        if data.get("configuration") != cfg or data.get("xcode_lane") != "default":
            raise SystemExit(f"stamp_ios_xcode_lane.py produced unexpected metadata for {cfg}: {data}")

    bad_meta = tmp_path / "metadata-bad.json"
    bad_meta.write_text('{"platform": "ios-simulator"}\n')
    bad_proc = subprocess.run(
        [sys.executable, "scripts/ci/stamp_ios_xcode_lane.py", str(bad_meta)],
        env={**base_env, "RAFT_BUILD_CONFIGURATION": "Profile"},
        capture_output=True,
        text=True,
    )
    if bad_proc.returncode == 0:
        raise SystemExit("stamp_ios_xcode_lane.py must reject invalid RAFT_BUILD_CONFIGURATION")

print("iOS Simulator Debug/Release configuration contract guard: PASS")
PY

# #proj-mobile:#582: iOS Release defaults to instabox-macos-large + xcode_app_path=auto
# with isolated JDK 25 konanc JVM (CompactObjectHeaders + G1GC 32m + periodic heap uncommit)
# and always-on restoration of compose/gradle/gradle-daemon-jvm.properties; zero Blacksmith
# runner references remain in ios-release.yml.
python3 - <<'PY'
import re
from pathlib import Path

rel_text = Path(".github/workflows/ios-release.yml").read_text()
sim_text = Path(".github/workflows/ios-simulator-app.yml").read_text()

if "blacksmith" in rel_text.lower():
    raise SystemExit("ios-release.yml must not reference Blacksmith runners")

runner_block = re.search(r'^      macos_runner:\n(.*?)(?=^      \w+:|\Z)', rel_text, re.M | re.S)
if not runner_block or 'default: "instabox-macos-large"' not in runner_block.group(1):
    raise SystemExit("ios-release.yml macos_runner default must be instabox-macos-large")

xcode_block = re.search(r'^      xcode_app_path:\n(.*?)(?=^      \w+:|\Z)', rel_text, re.M | re.S)
if not xcode_block or 'default: "auto"' not in xcode_block.group(1):
    raise SystemExit("ios-release.yml xcode_app_path default must be auto")

for name, text in (("ios-release.yml", rel_text), ("ios-simulator-app.yml", sim_text)):
    for token in (
        "kotlin.native.disableCompilerDaemon=true",
        "-XX:+UseG1GC -XX:G1HeapRegionSize=32m -XX:+UseCompactObjectHeaders",
        "-XX:G1PeriodicGCInterval=30000",
        "gradle-daemon-jvm.properties.bak",
        "Restore Gradle daemon JVM criteria",
    ):
        if token not in text:
            raise SystemExit(f"{name} missing isolated JDK 25 Release JVM contract token: {token!r}")

print("iOS Release instabox-macos-large & isolated JDK 25 JVM contract guard: PASS")
PY
