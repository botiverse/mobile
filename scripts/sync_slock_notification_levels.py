#!/usr/bin/env python3
"""Vendor or check botiverse/slock's notification level fixture.

Source: <slock>/packages/shared/src/notification-levels.json (the cases resolveEffectiveLevel, the
server policy and every client agree on). Slock first kept it at docs/contracts/fixtures/
notification-levels.json; a commit that only has the old path (an older SOURCE_SHA) is read there.
Copy:
compose/shared/src/commonTest/resources/contract-cases/notification-levels/ with the slock commit in
SOURCE_SHA; NotificationLevelContractCasesTest runs it.

    SLOCK_SOURCE_REPO=<slock> python3 scripts/sync_slock_notification_levels.py --ref <ref>   # re-vendor
    python3 scripts/sync_slock_notification_levels.py --check [--ref <ref>]                  # exit 1 on drift
    python3 scripts/sync_slock_notification_levels.py --check --pinned   # against the commit in SOURCE_SHA

--check compares bytes only. A source with the file at neither path (a ref before the notification
contract landed, or after slock moved it again) is reported and passes, so the scheduled check against staging is not red for
it. --pinned (the pull request check, contract-cases-drift.yml) reads the commit SOURCE_SHA records,
fetching it from origin when the checkout lacks it; there the file must exist.

Exit codes: 0 match / synced, 1 drift, 2 error, 3 slock unavailable (scripts/slock_source.py).
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from slock_source import EXIT_ERROR, ensure_commit, failure_code, path_in_commit, read_pinned_sha  # noqa: E402

# Where slock keeps the fixture, newest first: read from the first path the commit has.
FIXTURES = ("packages/shared/src/notification-levels.json", "docs/contracts/fixtures/notification-levels.json")
ROOT = Path(__file__).resolve().parent.parent
DEST = ROOT / "compose/shared/src/commonTest/resources/contract-cases/notification-levels"
SHA_PATH = DEST / "SOURCE_SHA"


def git(repo: Path, *args: str) -> subprocess.CompletedProcess:
    return subprocess.run(["git", "-C", str(repo), *args], capture_output=True)


def die(message: str, code: int = EXIT_ERROR) -> "NoReturn":  # type: ignore[name-defined]
    print(f"notification-levels: {message}", file=sys.stderr)
    sys.exit(code)


def read_source(repo: Path, ref: str | None) -> tuple[str, str | None, bytes | None]:
    """(commit sha, the slock path the fixture was read from, its bytes); (sha, None, None) if absent."""
    if ref:
        sha = git(repo, "rev-parse", f"{ref}^{{commit}}")
        if sha.returncode != 0:
            die(f"cannot resolve {ref} in {repo}")
        for fixture in FIXTURES:
            if not path_in_commit(repo, ref, fixture):
                continue
            # The tree says the file is there, so a failed read is git failing to get the blob (a lazy
            # fetch in a blobless clone), not a missing fixture.
            shown = git(repo, "show", f"{ref}:{fixture}")
            if shown.returncode != 0:
                stderr = shown.stderr.decode(errors="replace").strip()
                die(f"cannot read {fixture} at {ref}: {stderr}", failure_code(stderr))
            return sha.stdout.decode().strip(), fixture, shown.stdout
        return sha.stdout.decode().strip(), None, None
    head = git(repo, "rev-parse", "HEAD").stdout.decode().strip() or "worktree"
    for fixture in FIXTURES:
        if (repo / fixture).exists():
            return head, fixture, (repo / fixture).read_bytes()
    return head, None, None


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--check", action="store_true")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--ref")
    source.add_argument("--pinned", action="store_true", help="read the slock commit in SOURCE_SHA")
    parser.add_argument("--source-repo")
    args = parser.parse_args()
    repo_arg = args.source_repo or os.environ.get("SLOCK_SOURCE_REPO") or os.environ.get("SLOCK_REACT_REPO_DIR")
    if not repo_arg:
        die("set SLOCK_SOURCE_REPO or pass --source-repo")
    repo = Path(repo_arg)
    if args.pinned:
        try:
            args.ref = read_pinned_sha(SHA_PATH)
        except ValueError as error:
            die(f"--pinned: {error}")
        code, message = ensure_commit(repo, args.ref)
        if code:
            die(message, code)
    sha, fixture, source = read_source(repo, args.ref)
    vendored_path = DEST / "notification-levels.json"
    pinned = (DEST / "SOURCE_SHA").read_text().strip() if (DEST / "SOURCE_SHA").exists() else "none"
    if source is None and args.pinned:
        die(f"{' / '.join(FIXTURES)} is not in slock {sha}, the commit SOURCE_SHA records")
    if source is None:
        print(
            f"notification-levels: {' / '.join(FIXTURES)} is not in slock {sha}; "
            f"nothing to compare (vendored from {pinned})"
        )
        return 0
    if args.check:
        vendored = vendored_path.read_bytes() if vendored_path.exists() else b""
        if vendored != source:
            print(f"notification-levels: DRIFT. vendored from {pinned}, slock {sha} {fixture} differs. Re-vendor with --ref.")
            return 1
        print(f"notification-levels: matches slock {sha} {fixture} (vendored from {pinned})")
        return 0
    DEST.mkdir(parents=True, exist_ok=True)
    vendored_path.write_bytes(source)
    (DEST / "SOURCE_SHA").write_text(sha + "\n")
    print(f"notification-levels: vendored from slock {sha} {fixture}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
