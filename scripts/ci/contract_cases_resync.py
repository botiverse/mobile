#!/usr/bin/env python3
"""Compare every vendored slock contract set with one slock commit and prepare the re-sync.

The scheduled job .github/workflows/contract-cases-resync.yml runs this against slock `staging`. For
each set it runs the set's own sync script with `--check --ref <sha>`; every set that differs (or that
the script cannot compare) is then re-vendored from that commit with the same script, so the work tree
holds the re-sync. A set whose source file is not in the commit at all (slock moved or removed it; the
script compares nothing and exits 0) counts as drift too, so it cannot go untracked silently. `--out` gets:

    contract-cases-resync.patch   `git diff --binary` of the re-vendored copies (empty when nothing drifted)
    summary.md                    per-set status, the commands to re-sync by hand, the scripts' match /
                                  drift reports (an error is not shown: it can quote slock source)
    issue-title.txt               "slock contract cases drifted: <sets> @ <slock sha>" (only on drift)

and, under GitHub Actions, `drift=true|false` and `slock_sha=<sha>` in $GITHUB_OUTPUT. The workflow
turns summary.md into the one drift issue; nothing here opens a pull request or writes to GitHub.
botiverse/mobile is public and botiverse/slock is not: the patch and the summary carry only the vendored
fixtures (what a re-sync PR publishes anyway), file names, SHAs and commands, never other slock source.

    python3 scripts/ci/contract_cases_resync.py --source-repo <slock checkout> --ref origin/staging --out <dir>

Run by hand it leaves the re-vendored files in the work tree, like the sync scripts do. Exit 0 whether
or not anything drifted; 2 when the slock ref cannot be read or the work tree is unusable.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
CASES_ROOT = "compose/shared/src/commonTest/resources/contract-cases"
MARKER = "<!-- contract-cases-resync -->"


@dataclass(frozen=True)
class CaseSet:
    name: str
    script: tuple[str, ...]  # the sync script plus its set selector
    tests: str
    note: str = ""


CASE_SETS = (
    CaseSet("unread", ("scripts/sync_slock_contract_cases.py", "--set", "unread"), "UnreadContractCasesTest"),
    CaseSet(
        "activity-row",
        ("scripts/sync_slock_contract_cases.py", "--set", "activity-row"),
        "ActivityRowContractCasesTest, ActivityRowContractCaseReducerTest",
    ),
    CaseSet(
        "activity-done",
        ("scripts/sync_slock_contract_cases.py", "--set", "activity-done"),
        "ActivityDoneContractCasesTest",
    ),
    CaseSet("notification-levels", ("scripts/sync_slock_notification_levels.py",), "NotificationLevelContractCasesTest"),
    CaseSet(
        "runtime-raft-capabilities",
        ("scripts/sync_slock_runtime_capabilities.py",),
        "RuntimeRaftCapabilitiesContractTest",
        note="also update `RuntimeRaftCapabilityTable` and its `SLOCK_SHA` in RuntimeRaftCapabilities.kt by hand",
    ),
)


@dataclass
class Result:
    case_set: CaseSet
    vendored_from: str
    check_code: int
    check_output: str
    sync_code: int | None = None
    sync_output: str = ""

    @property
    def missing(self) -> bool:
        """The script found no source file at this commit and so compared nothing (exit 0). That is how
        the notification fixture went untracked when slock moved it: it needs attention, like drift."""
        return self.check_code == 0 and "is not in slock" in self.check_output

    @property
    def needs_attention(self) -> bool:
        return self.check_code != 0 or self.missing

    @property
    def status(self) -> str:
        if self.missing:
            return "**not in slock at this commit** (slock moved or removed it: update the script's source path)"
        if self.check_code == 0:
            return "matches"
        if self.check_code == 1:
            return "drifted"
        return f"could not compare (exit {self.check_code})"


def run(*args: str, cwd: Path = REPO_ROOT) -> tuple[int, str]:
    done = subprocess.run(list(args), cwd=cwd, capture_output=True, text=True)
    return done.returncode, (done.stdout + done.stderr).strip()


def die(message: str) -> "NoReturn":  # type: ignore[name-defined]
    print(f"contract_cases_resync: {message}", file=sys.stderr)
    sys.exit(2)


def vendored_from(name: str) -> str:
    path = REPO_ROOT / CASES_ROOT / name / "SOURCE_SHA"
    return path.read_text().strip() if path.is_file() else "(none)"


def compare_and_sync(source_repo: Path, sha: str) -> list[Result]:
    results = []
    for case_set in CASE_SETS:
        before = vendored_from(case_set.name)
        base = (sys.executable, *case_set.script, "--source-repo", str(source_repo), "--ref", sha)
        code, output = run(*base, "--check")
        result = Result(case_set, before, code, output)
        if code != 0:
            result.sync_code, result.sync_output = run(*base)
        results.append(result)
    return results


def write_patch(path: Path) -> str:
    # Intent-to-add so a file new upstream shows in the diff, then undo it: the index stays as it was.
    run("git", "add", "--intent-to-add", "--", CASES_ROOT)
    code, _ = run("git", "diff", "--binary", "--output", str(path), "--", CASES_ROOT)
    _, stat = run("git", "diff", "--stat", "--", CASES_ROOT)
    run("git", "reset", "--quiet", "--", CASES_ROOT)
    if code != 0:
        die("git diff failed")
    return stat


def clip(text: str, limit: int = 4000) -> str:
    """Keep the issue body under GitHub's 65536-character limit whatever a script prints."""
    return text if len(text) <= limit else text[:limit] + f"\n... ({len(text) - limit} more characters in the run log)"


WITHHELD = (
    "(output not shown: the script failed, and its error can quote botiverse/slock source, which is "
    "private while this summary is public. Run the command above locally to see it.)"
)


def public_output(code: int, text: str, ok_codes: tuple[int, ...]) -> str:
    """The script output that may go into the public issue and artifact: a match or drift report (file
    names, the vendored fixture's own values), never an error, which can quote private slock source."""
    if code not in ok_codes:
        return WITHHELD
    return clip(text or "(no output)")


def summary(results: list[Result], sha: str, label: str, stat: str, job: dict[str, str] | None) -> str:
    attention = [r for r in results if r.needs_attention]
    lines = [MARKER, ""]
    if attention:
        lines += [
            f"The vendored slock contract copies differ from botiverse/slock `{sha}` ({label}).",
            "Re-sync them in a pull request and run the listed tests. A test that fails on the new cases means",
            "slock changed behaviour the app has to follow: fix the app in the same pull request, do not edit",
            "the cases. The pull request check compares each copy with the commit in its own SOURCE_SHA, so",
            "unrelated pull requests stay green meanwhile.",
            "",
        ]
    else:
        lines += [f"Every vendored slock contract copy matches botiverse/slock `{sha}` ({label}).", ""]
    if job:
        lines += [f"Run: {job['url']}", ""]
    lines += ["| Set | Vendored from | Status | Tests |", "| --- | --- | --- | --- |"]
    for r in results:
        lines.append(f"| {r.case_set.name} | `{r.vendored_from[:12]}` | {r.status} | {r.case_set.tests} |")
    if attention:
        lines += ["", "### Re-sync by hand", "", "From a mobile checkout on a branch off `origin/main`:", "", "```sh"]
        lines.append("export SLOCK_SOURCE_REPO=<botiverse/slock checkout>  # with this commit fetched")
        for r in attention:
            if r.missing:
                lines.append(f"# {r.case_set.name}: find where slock keeps it now and update {r.case_set.script[0]}")
            else:
                lines.append(f"python3 {' '.join(r.case_set.script)} --ref {sha}")
        lines += ["```", ""]
        lines.append("Then run " + "; ".join(f"`{r.case_set.tests}`" for r in attention) + ".")
        for r in attention:
            if r.case_set.note:
                lines.append(f"- {r.case_set.name}: {r.case_set.note}.")
        if job:
            lines += [
                "",
                "Or apply the job's patch (artifact `contract-cases-resync`):",
                f"`gh run download {job['id']} -R {job['repository']} -n contract-cases-resync && git apply contract-cases-resync.patch`.",
            ]
        if stat:
            lines += ["", "```", stat, "```"]
    lines += ["", "<details><summary>Script output</summary>", ""]
    for r in results:
        lines += [f"**{r.case_set.name}** `--check` (exit {r.check_code})", "", "```", public_output(r.check_code, r.check_output, (0, 1)), "```"]
        if r.sync_code is not None:
            lines += [f"re-vendor (exit {r.sync_code})", "", "```", public_output(r.sync_code, r.sync_output, (0,)), "```"]
        lines.append("")
    lines.append("</details>")
    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--source-repo", required=True, type=Path, help="botiverse/slock checkout")
    parser.add_argument("--ref", default="HEAD", help="slock ref to compare with (default: the checkout's HEAD)")
    parser.add_argument("--ref-label", help="how the summary names the ref (default: --ref), e.g. staging")
    parser.add_argument("--out", required=True, type=Path, help="directory for the patch, summary and title")
    args = parser.parse_args()

    source_repo = args.source_repo.expanduser().resolve()
    code, sha = run("git", "-C", str(source_repo), "rev-parse", "--verify", f"{args.ref}^{{commit}}")
    if code != 0:
        die(f"cannot resolve {args.ref} in {source_repo}: {sha}")
    code, dirty = run("git", "status", "--porcelain", "--", CASES_ROOT)
    if code != 0 or dirty:
        die(f"{CASES_ROOT} has local changes; run this on a clean checkout")

    args.out.mkdir(parents=True, exist_ok=True)
    results = compare_and_sync(source_repo, sha)
    stat = write_patch(args.out / "contract-cases-resync.patch")
    server, repository, run_id = (os.environ.get(k) for k in ("GITHUB_SERVER_URL", "GITHUB_REPOSITORY", "GITHUB_RUN_ID"))
    run_info = (
        {"id": run_id, "repository": repository, "url": f"{server}/{repository}/actions/runs/{run_id}"}
        if server and repository and run_id
        else None
    )
    label = f"`{args.ref_label or args.ref}`"
    (args.out / "summary.md").write_text(summary(results, sha, label, stat, run_info))

    attention = [r.case_set.name for r in results if r.needs_attention]
    title = f"slock contract cases drifted: {', '.join(attention)} @ {sha[:9]}" if attention else ""
    if title:
        (args.out / "issue-title.txt").write_text(title + "\n")
    for r in results:
        print(f"{r.case_set.name}: {r.status} (vendored from {r.vendored_from})")
    print(title or f"no drift against botiverse/slock@{sha}")

    github_output = os.environ.get("GITHUB_OUTPUT")
    if github_output:
        with open(github_output, "a") as handle:
            handle.write(f"drift={'true' if attention else 'false'}\nslock_sha={sha}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
