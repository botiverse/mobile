#!/usr/bin/env bash
# Runs one `xcodebuild ... test` command with its output in LOG and its result bundle at BUNDLE.
# Retries once after resetting the simulator when attempt 1 either:
#   - fails with "The test runner hung before establishing connection" (hosted-runner flake:
#     runs 45059027125, 45101806901 and others passed unchanged on a plain rerun), or
#   - stalls past XCTEST_ATTEMPT_TIMEOUT_SECONDS (default 1080 s = 18 min, leaving room for a
#     full CoreSimulator reset and a second attempt inside the 42-min step timeout;
#     run 52581167166 attempt 2 hung with zero output until the step timeout), EXCEPT when
#     the attempt-1 log already recorded a completed failing test suite ("Test Suite 'All tests'
#     failed" / "Test Suite '*.xctest' failed", run 53177411016 attempt 2: xcodebuild hung on
#     teardown after 267 tests finished with 1 failure — in that case exit 1 without retrying
#     so the failure log stays intact at LOG).
# Any other failure, or a second hang/timeout, returns xcodebuild's status unchanged.
#
# usage: xctest_retry_on_runner_hang.sh LOG BUNDLE DEVICE_ID -- xcodebuild ... test
set -uo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
log=$1
bundle=$2
device_id=$3
shift 3
if [ "${1:-}" = "--" ]; then
  shift
fi

attempt_timeout="${XCTEST_ATTEMPT_TIMEOUT_SECONDS:-1080}"
simctl_timeout="${XCTEST_SIMCTL_TIMEOUT_SECONDS:-20}"
boot_timeout="${XCTEST_BOOT_TIMEOUT_SECONDS:-60}"
reset_sleep="${XCTEST_SIMULATOR_RESET_SLEEP_SECONDS:-2}"

rm -f "$log.attempt1"

run_bounded() {
  local seconds=$1
  shift
  python3 - "$seconds" "$@" <<'PY'
import os
import signal
import subprocess
import sys

timeout = float(sys.argv[1])
cmd = sys.argv[2:]
grace = min(5.0, max(0.5, timeout / 2.0))
proc = subprocess.Popen(cmd, start_new_session=True)


def signal_process_group(sig):
    try:
        os.killpg(proc.pid, sig)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        # macOS can return EPERM for killpg if any member of the process group
        # cannot be signaled (e.g. a zombie or helper spawned by xcodebuild /
        # CoreSimulator, run 53177411016). Fall back to signaling the direct child
        # so the timeout still tears down the attempt and returns 124 for retry.
        try:
            proc.send_signal(sig)
            return True
        except (ProcessLookupError, PermissionError):
            return False


def kill_group():
    if signal_process_group(signal.SIGTERM):
        try:
            proc.wait(timeout=grace)
            return
        except subprocess.TimeoutExpired:
            pass
    if signal_process_group(signal.SIGKILL):
        try:
            proc.wait(timeout=grace)
        except subprocess.TimeoutExpired:
            pass


def on_signal(signum, _frame):
    kill_group()
    sys.exit(128 + signum)


signal.signal(signal.SIGTERM, on_signal)
signal.signal(signal.SIGINT, on_signal)

try:
    sys.exit(proc.wait(timeout=timeout))
except subprocess.TimeoutExpired:
    kill_group()
    sys.exit(124)
PY
}

reset_simulator() {
  local hard_reset=$1
  local shutdown_rc=0
  if [ "$hard_reset" = "1" ]; then
    run_bounded "$simctl_timeout" xcrun simctl shutdown all > /dev/null 2>&1 || shutdown_rc=$?
  else
    run_bounded "$simctl_timeout" xcrun simctl shutdown "$device_id" > /dev/null 2>&1 || shutdown_rc=$?
  fi
  if [ "$hard_reset" = "1" ] || [ "$shutdown_rc" -ne 0 ]; then
    killall -9 Simulator com.apple.CoreSimulator.CoreSimulatorService > /dev/null 2>&1 || true
    if [ "$reset_sleep" != "0" ]; then
      sleep "$reset_sleep"
    fi
  fi
  run_bounded "$boot_timeout" xcrun simctl bootstatus "$device_id" -b > /dev/null 2>&1 || true
}

attempt() {
  # xcodebuild refuses a result bundle path that already exists.
  rm -rf "$bundle"
  run_bounded "$attempt_timeout" "$@" > "$log" 2>&1
}

print_attempt_failures() {
  if [ -s "$log" ] && [ -f "$script_dir/print_xctest_failures.py" ]; then
    python3 "$script_dir/print_xctest_failures.py" "$log" >&2 || true
  fi
}

attempt "$@"
status=$?
if [ "$status" -eq 0 ]; then
  exit 0
fi

if [ "$status" -eq 124 ]; then
  if [ -s "$log" ] && grep -Eq "Test Suite 'All tests' failed|Test Suite '[^']+\.xctest' failed" "$log"; then
    echo "::error::XCTest attempt 1 timed out after ${attempt_timeout}s after recording test suite failure(s); failing without retry so the failure log is preserved." >&2
    exit 1
  fi
  echo "::warning::XCTest attempt 1 timed out after ${attempt_timeout}s (likely wedged CoreSimulator); resetting CoreSimulator and running the tests once more." >&2
  if [ -s "$log" ]; then
    print_attempt_failures
    echo "--- attempt 1 log tail ---" >&2
    tail -n 40 "$log" >&2 || true
  fi
  mv "$log" "$log.attempt1"
  reset_simulator 1
  attempt "$@"
  status=$?
elif grep -qi "test runner hung before establishing connection" "$log"; then
  echo "::warning::The XCTest runner hung before connecting to the simulator (infrastructure flake); rebooting the simulator and running the tests once more." >&2
  mv "$log" "$log.attempt1"
  reset_simulator 0
  attempt "$@"
  status=$?
fi
exit "$status"
