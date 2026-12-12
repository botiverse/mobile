# Slock contract cases: vendored copies, the PR check, and re-syncing

The app runs pinned copies of rules it shares with botiverse/slock. Each copy sits under
`compose/shared/src/commonTest/resources/contract-cases/<set>/`, with `SOURCE_SHA` holding the slock
commit it was copied from. Do not edit a copy by hand: re-vendor it with its script.

| Set | Slock source | Script | Tests |
| --- | --- | --- | --- |
| `unread` | `packages/shared/contract-cases/unread/` | `scripts/sync_slock_contract_cases.py --set unread` | `UnreadContractCasesTest` |
| `activity-row` | `packages/shared/contract-cases/activity-row/` | `scripts/sync_slock_contract_cases.py --set activity-row` | `ActivityRowContractCasesTest`, `ActivityRowContractCaseReducerTest` |
| `activity-done` | `packages/shared/contract-cases/activity-done/` | `scripts/sync_slock_contract_cases.py --set activity-done` | `ActivityDoneContractCasesTest` |
| `notification-levels` | `packages/shared/src/notification-levels.json` (older commits: `docs/contracts/fixtures/`) | `scripts/sync_slock_notification_levels.py` | `NotificationLevelContractCasesTest` |
| `runtime-raft-capabilities` | `packages/shared/src/runtimeCatalog.ts` (parsed) | `scripts/sync_slock_runtime_capabilities.py` | `RuntimeRaftCapabilitiesContractTest` (also update `RuntimeRaftCapabilityTable` and its `SLOCK_SHA` by hand) |

`server-enums` and `voice-dictation-dictionary` have their own refresh scripts and READMEs. They
are not part of this flow.

## Two checks, two questions

**Pull requests: does the copy match the commit it records?**
`.github/workflows/contract-cases-drift.yml`, check "Unread contract cases match slock". It runs on
PRs that touch the copies, the scripts, or the app code the cases drive. Each script runs with
`--check --pinned`: it reads the set at the slock commit in its own `SOURCE_SHA` and fetches that
commit from slock if the staging checkout does not have it. The answer depends only on the PR, so
the check goes red only for the PR's own change:

- a vendored file was edited by hand, or
- `SOURCE_SHA` was bumped without the files of that commit (or the files without the SHA).

Slock merging something new never turns an unrelated PR red. (Before #proj-mobile:#627 this check
compared with slock `staging`, so it went red on every PR whenever slock changed.)

**Weekdays: has slock moved on?**
`.github/workflows/contract-cases-resync.yml` runs at 01:17, 05:17, 09:17 and 13:17 UTC on weekdays,
and on `workflow_dispatch`. It checks out slock `staging` and runs
`scripts/ci/contract_cases_resync.py`, which:

1. runs every set's script with `--check --ref <staging sha>`,
2. re-vendors each set that differs, or that the script cannot compare,
3. uploads the `contract-cases-resync` artifact: `contract-cases-resync.patch` and `summary.md`
   (per-set status, the exact commands, every script's output). The summary also goes to the run's
   step summary.

The job keeps **one** GitHub issue for drift, titled
`slock contract cases drifted: <sets> @ <slock sha>` and marked by `<!-- contract-cases-resync -->`.
The first run that finds drift opens it. Later runs that still find drift edit its title and body.
The first run that finds no drift closes it with a comment. Only the default branch files issues,
and only on the schedule or on a dispatch with `file_issue` on. A dispatch with `file_issue` off is
a dry run: summary and artifact only. The workflow also runs on PRs that edit it or the scripts,
again as a dry run.

Nothing opens or merges a pull request automatically. To open the re-sync PR itself, the job would
need a GitHub App token with contents and pull_requests write on botiverse/mobile, which an admin
would have to add. A PR opened with `GITHUB_TOKEN` does not start `pull_request` workflows, so CI gate
would never run on it.

### Who watches the drift issue

Nothing posts the issue to Raft yet; there is no chat hook in this repo. Until there is one, @Lagoon
(#proj-mobile) checks for an open `slock contract cases drifted` issue every weekday morning
(Beijing), re-syncs the same day, and posts in #proj-mobile when a re-sync PR turns a contract test
red. An issue open for more than a day without a linked PR has been missed: ping @Lagoon.

### What is public

botiverse/mobile is public; botiverse/slock is not. The issue body, the step summary and the
artifact hold only what a re-sync PR publishes anyway: the vendored fixtures, file names, SHAs,
commands and the scripts' match or drift reports. When a script fails, its output is left out of
all three, because an error can quote slock source (the runtime catalog parser shows the text it
could not read). Run the command locally to see it. Keep it that way when you change the job.

## Re-syncing

From the drift issue, on a branch off `origin/main`:

```sh
export SLOCK_SOURCE_REPO=<botiverse/slock checkout>   # with the issue's slock commit fetched
python3 scripts/sync_slock_contract_cases.py --ref <slock sha>              # all three case sets
python3 scripts/sync_slock_notification_levels.py --ref <slock sha>         # if listed
python3 scripts/sync_slock_runtime_capabilities.py --ref <slock sha>        # if listed; then the Kotlin table
```

You can also apply the job's patch:
`gh run download <run id> -R botiverse/mobile -n contract-cases-resync && git apply contract-cases-resync.patch`.

Open the PR. It runs the normal checks, including the contract tests above. If a contract test
fails, slock changed behaviour the app has to follow: fix the app in the same PR and leave the cases
as they are. Once the PR merges, the next scheduled run closes the issue.

The script modes still work by hand:

```sh
python3 scripts/sync_slock_contract_cases.py                      # copy from the checkout's work tree
python3 scripts/sync_slock_contract_cases.py --set X --ref origin/staging
python3 scripts/sync_slock_contract_cases.py --check [--ref ...]   # compare with a slock ref
python3 scripts/sync_slock_contract_cases.py --check --pinned      # what the PR check runs
python3 scripts/sync_slock_contract_cases.py --pinned              # restore the copies from SOURCE_SHA
```

Exit codes: 0 match or synced, 1 drift, 2 error (`sync_slock_contract_cases.py`).

## Making the PR check required

Only "CI gate" is required on `main`. Since the check now compares against the recorded commit, it
is safe to require. Requiring it as it stands would not work, though: its `pull_request` trigger is
path-filtered, and a required check that never reports blocks the PR.

The agreed plan (Tenny, #proj-mobile:#627) needs no ruleset change. In a separate PR, run the
`--check --pinned` steps inside `test.yml` as part of what CI gate waits on, and skip them when the
slock secret is absent, so fork PRs are not blocked.
