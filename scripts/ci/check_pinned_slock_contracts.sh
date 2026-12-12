#!/usr/bin/env bash
# CI gate's slock contract cases check (test.yml, plan job; #proj-mobile:#627, docs/contract-cases.md).
#
# Every vendored slock fixture must equal the slock commit its own SOURCE_SHA records
# (`--check --pinned`), so a pull request fails here only through its own change: a hand-edited
# copy, or a SOURCE_SHA bump without the files of that commit. Slock moving on never fails it
# (contract-cases-resync.yml files an issue for that instead).
#
# Fails on a mismatch (exit 1) or a real error (exit 2: a SOURCE_SHA slock does not have, a malformed
# one). Only WARNS, and passes, when slock could not be read: the checkout step failed
# (SLOCK_CHECKOUT != success: no slock secret, as on a fork pull request, a secret without access, or
# GitHub unreachable), a script reports slock unavailable (exit 3, scripts/slock_source.py), or a
# script ran out of time. A slock outage must not turn CI gate red for every pull request.
#
# SLOCK_UNAVAILABLE_FAILS=true (the nightly) turns those warnings into a failure: if the slock secret
# expired, every pull request would only warn from then on and the check would be off for good; a red
# nightly shows up in the daily CI note within a day.
#
#   SLOCK_SOURCE_REPO=<botiverse/slock checkout> SLOCK_CHECKOUT=success scripts/ci/check_pinned_slock_contracts.sh

set -uo pipefail

cd "$(dirname "$0")/../.."
summary="${GITHUB_STEP_SUMMARY:-/dev/null}"

status=0
unavailable_fails="${SLOCK_UNAVAILABLE_FAILS:-false}"

# slock could not be read: a warning, or a failure when SLOCK_UNAVAILABLE_FAILS=true.
unavailable() {
  if [ "$unavailable_fails" = true ]; then
    echo "::error title=Slock contract cases not compared::$1 Failing because this run requires slock (nightly): check the slock secret."
    printf -- '- FAILED, not compared: %s\n' "$1" >> "$summary"
    status=1
  else
    echo "::warning title=Slock contract cases not compared::$1"
    printf -- '- Not compared: %s\n' "$1" >> "$summary"
  fi
}

if [ "${SLOCK_CHECKOUT:-success}" != success ]; then
  unavailable "could not check out botiverse/slock (no slock secret on this run, e.g. a fork pull request; a secret without access; or GitHub unreachable). The vendored copies were not compared with their SOURCE_SHA."
  exit "$status"
fi

# script, seconds: the contract cases read ~160 files, each a lazy blob fetch in the blobless checkout.
for entry in sync_slock_contract_cases.py:150 sync_slock_notification_levels.py:60 sync_slock_runtime_capabilities.py:60; do
  script="scripts/${entry%%:*}"
  seconds="${entry##*:}"
  timeout "$seconds" python3 "$script" --check --pinned
  rc=$?
  case "$rc" in
    0) printf -- '- %s: matches its SOURCE_SHA\n' "$script" >> "$summary" ;;
    3) unavailable "$script could not reach botiverse/slock (exit 3)." ;;
    124) unavailable "$script did not finish within ${seconds}s (slock slow or unreachable)." ;;
    *)
      echo "::error title=Slock contract cases::$script --check --pinned failed (exit $rc). See docs/contract-cases.md: restore the copy with --pinned, or re-vendor files and SOURCE_SHA together with --ref."
      printf -- '- %s: FAILED (exit %s)\n' "$script" "$rc" >> "$summary"
      status=1
      ;;
  esac
done
exit "$status"
