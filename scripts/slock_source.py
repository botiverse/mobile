"""Shared by the scripts that vendor botiverse/slock fixtures (sync_slock_contract_cases.py,
sync_slock_notification_levels.py, sync_slock_runtime_capabilities.py): reading the pinned
SOURCE_SHA, fetching that commit, and telling "slock could not be reached" apart from a real answer.

Exit codes every one of those scripts uses:

    0  the copy matches (or was synced)
    1  the copy differs from the slock commit it was compared with
    2  error: bad input, a SOURCE_SHA slock does not have, a reshaped upstream file
    3  slock unavailable: the fetch or a lazy object read failed for network or access reasons

CI gate (test.yml, plan job) fails on 1 and 2 and only warns on 3, so a slock outage or a secret
that lost access cannot turn every pull request red.
"""

from __future__ import annotations

import re
import subprocess
from pathlib import Path

EXIT_DRIFT = 1
EXIT_ERROR = 2
EXIT_UNAVAILABLE = 3

# git's messages for "could not talk to the remote", over HTTPS or SSH, including a lazy blob fetch
# in a partial clone. "not our ref" (the commit does not exist upstream) is an answer, not an outage.
_REMOTE_FAILURE = re.compile(
    r"could not read from remote repository|unable to access|authentication failed|repository not found"
    r"|from promisor remote|could not resolve host|could not connect|connection (?:timed out|reset|refused|closed)"
    r"|operation timed out|early eof|remote end hung up|rpc failed|ssl|gnutls|returned error: [45]\d\d"
    r"|permission denied|terminal prompts disabled|could not read username|unexpected disconnect",
    re.IGNORECASE,
)


def is_remote_failure(stderr: str) -> bool:
    return "not our ref" not in stderr and bool(_REMOTE_FAILURE.search(stderr))


def failure_code(stderr: str) -> int:
    return EXIT_UNAVAILABLE if is_remote_failure(stderr) else EXIT_ERROR


def read_pinned_sha(sha_path: Path) -> str:
    """The full commit SHA in a SOURCE_SHA file; ValueError when it is missing or not 40 hex digits."""
    sha = sha_path.read_text().strip() if sha_path.is_file() else ""
    if len(sha) != 40 or any(c not in "0123456789abcdef" for c in sha):
        raise ValueError(f"{sha_path} must hold a full 40-character slock commit SHA, found {sha or 'nothing'!r}")
    return sha


def ensure_commit(repo: Path, sha: str) -> tuple[int, str]:
    """Make `sha` readable in `repo`, fetching it from `origin` when the checkout lacks it (a shallow CI
    checkout of staging; GitHub serves a commit reachable from a branch or tag by its SHA).
    (0, "") or (exit code, git's message)."""
    def git(*args: str) -> subprocess.CompletedProcess:
        return subprocess.run(["git", "-C", str(repo), *args], capture_output=True, text=True)

    if git("cat-file", "-e", f"{sha}^{{commit}}").returncode == 0:
        return 0, ""
    shallow = git("rev-parse", "--is-shallow-repository").stdout.strip() == "true"
    fetched = git("fetch", "--no-tags", "--quiet", *(["--depth=1"] if shallow else []), "origin", sha)
    if fetched.returncode != 0:
        message = fetched.stderr.strip()
        return failure_code(message), f"cannot fetch slock {sha}: {message}"
    return 0, ""


def path_in_commit(repo: Path, ref: str, path: str) -> bool:
    """Whether `path` is in the tree of `ref`. Reads trees only, which a blobless clone has locally."""
    listed = subprocess.run(
        ["git", "-C", str(repo), "ls-tree", "--name-only", ref, "--", path], capture_output=True, text=True
    )
    return listed.returncode == 0 and listed.stdout.strip() == path


def _self_test() -> None:
    unavailable = [
        "fatal: unable to access 'https://github.com/botiverse/slock/': Could not resolve host: github.com",
        "remote: Repository not found.\nfatal: repository 'https://github.com/botiverse/slock/' not found",
        "fatal: could not fetch 1234abcd from promisor remote",
        "fatal: the remote end hung up unexpectedly\nfatal: early EOF",
        "fatal: Authentication failed for 'https://github.com/botiverse/slock/'",
        "fatal: could not read Username for 'https://github.com': terminal prompts disabled",
        "git@github.com: Permission denied (publickey).\nfatal: Could not read from remote repository.",
    ]
    errors = [
        "fatal: remote error: upload-pack: not our ref 1111111111111111111111111111111111111111",
        "fatal: path 'packages/shared/src/x.ts' does not exist in 'abc'",
        "fatal: Not a valid object name abc",
        "",
    ]
    for message in unavailable:
        assert failure_code(message) == EXIT_UNAVAILABLE, message
    for message in errors:
        assert failure_code(message) == EXIT_ERROR, message
    print(f"slock_source self-test: PASS ({len(unavailable)} unavailable, {len(errors)} errors)")


if __name__ == "__main__":
    _self_test()
