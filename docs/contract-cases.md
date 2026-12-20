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

In `activity-row`, an unreadable case (a rule, act or field the loader does not know) fails
`ActivityRowContractCaseReducerTest`, `ActivityRowContractCasesTest` and `ActivityRowContractCaseListsTest`
unless its rule is on `ActivityRowUnreadableAllowList` with a reason and a follow-up (empty today). A re-sync that
brings something new turns red instead of being skipped. The `sync_inbox_pull` and `sync_inbox_stream_only` cases run
through `InboxRowsPullReference.kt`, a test-only port of slock's `inboxRowsPull.ts` + `inboxRowCheck.ts` (its header
names the slock SHA it was ported at; port slock changes there when a re-sync changes those cases). The App has no
inbox_row.v2 consumer yet, so the store driver reports those cases as "no app driver" (their own `knownGaps: app`).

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
   and counts a set whose source file is not in that commit at all as drift too. Slock moving or
   removing a fixture is how `notification-levels` once went untracked without notice,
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

Exit codes, all three scripts: 0 match or synced, 1 drift, 2 error, 3 slock unavailable (network or
access; `scripts/slock_source.py`).

## CI gate runs the same check

The required check "CI gate" covers the recorded-commit check too. No ruleset change was needed
(Tenny, #proj-mobile:#627). The `plan` job of `test.yml` ("CI path plan + contract"), which CI gate
requires, runs `scripts/ci/check_pinned_slock_contracts.sh`. It runs when a change touches
`contract-cases/`, the sync scripts or `scripts/slock_source.py`, and on the nightly. Other changes
cannot affect the answer, so they skip it.

- **Red** when a copy does not match its `SOURCE_SHA` (exit 1), or on a real error (exit 2), for
  example a `SOURCE_SHA` that slock does not have.
- **Warning, still green** when slock cannot be read. That covers four cases: the slock checkout
  failed (no secret, as on a fork PR, or a secret without access), a script reports slock
  unavailable (exit 3, matched on git's network and access messages in `scripts/slock_source.py`),
  a script timed out, or GitHub was unreachable. A slock outage must not turn CI gate red for every
  PR. The warning appears as a run annotation and in the step summary.
- **Red on the nightly** in that same case (`SLOCK_UNAVAILABLE_FAILS`). If the slock secret expired,
  every PR would only warn from then on and the check would be off for good. A red nightly shows up
  in the daily CI note within a day.

`contract-cases-drift.yml` ("Unread contract cases match slock") still runs the same `--pinned`
comparison as an advisory check on the same paths.
