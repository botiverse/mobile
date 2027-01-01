#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
sut="$script_dir/xctest_retry_on_runner_hang.sh"

tmp_dir="$(mktemp -d)"
trap 'rm -rf "$tmp_dir"' EXIT

mock_bin="$tmp_dir/bin"
mkdir -p "$mock_bin"
calls_file="$tmp_dir/calls.log"

cat > "$mock_bin/xcrun" <<'EOF'
#!/usr/bin/env bash
echo "xcrun $*" >> "$MOCK_CALLS_FILE"
if [ "${MOCK_SIMCTL_HANG:-0}" = "1" ] && [ "${1:-}" = "simctl" ] && [ "${2:-}" = "shutdown" ]; then
  exec sleep 30
fi
exit "${MOCK_XCRUN_EXIT:-0}"
EOF
chmod +x "$mock_bin/xcrun"

cat > "$mock_bin/killall" <<'EOF'
#!/usr/bin/env bash
echo "killall $*" >> "$MOCK_CALLS_FILE"
exit 0
EOF
chmod +x "$mock_bin/killall"

export PATH="$mock_bin:$PATH"
export MOCK_CALLS_FILE="$calls_file"
export XCTEST_SIMULATOR_RESET_SLEEP_SECONDS=0
export XCTEST_SIMCTL_TIMEOUT_SECONDS=1
export XCTEST_BOOT_TIMEOUT_SECONDS=2

reset_case() {
  : > "$calls_file"
  rm -f "$tmp_dir/run.log" "$tmp_dir/run.log.attempt1" "$tmp_dir/attempt.count"
  rm -rf "$tmp_dir/out.xcresult"
  unset MOCK_SIMCTL_HANG MOCK_XCRUN_EXIT
}

# 1. Immediate pass: no retry, no simulator reset.
reset_case
bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-1 -- bash -c 'echo "pass"; exit 0'
[ ! -e "$tmp_dir/run.log.attempt1" ]
[ ! -s "$calls_file" ]

# 2. Normal test failure: returns non-zero without retrying or resetting simulator.
reset_case
set +e
bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-2 -- bash -c 'echo "Assertion failed"; exit 65'
rc=$?
set -e
[ "$rc" -eq 65 ]
[ ! -e "$tmp_dir/run.log.attempt1" ]
[ ! -s "$calls_file" ]

# 3. Runner hang message: reboots simulator and succeeds on attempt 2 (no hard killall when shutdown succeeds).
reset_case
cat > "$tmp_dir/fake_xcodebuild.sh" <<'EOF'
#!/usr/bin/env bash
count_file="$1"
n=0
[ -f "$count_file" ] && n=$(cat "$count_file")
n=$((n + 1))
echo "$n" > "$count_file"
if [ "$n" -eq 1 ]; then
  echo "The test runner hung before establishing connection."
  exit 65
fi
echo "Test Suite passed"
exit 0
EOF
chmod +x "$tmp_dir/fake_xcodebuild.sh"
bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-3 -- "$tmp_dir/fake_xcodebuild.sh" "$tmp_dir/attempt.count"
[ "$(cat "$tmp_dir/attempt.count")" = "2" ]
[ -f "$tmp_dir/run.log.attempt1" ]
grep -q "xcrun simctl shutdown SIM-3" "$calls_file"
grep -q "xcrun simctl bootstatus SIM-3 -b" "$calls_file"
! grep -q "killall" "$calls_file"

# 4. Silent attempt-1 hang past XCTEST_ATTEMPT_TIMEOUT_SECONDS: kills child group, hard-resets CoreSimulator, retries and succeeds.
reset_case
cat > "$tmp_dir/fake_hang_once.sh" <<'EOF'
#!/usr/bin/env bash
count_file="$1"
n=0
[ -f "$count_file" ] && n=$(cat "$count_file")
n=$((n + 1))
echo "$n" > "$count_file"
if [ "$n" -eq 1 ]; then
  echo "booting simulator..."
  sleep 30 &
  wait
fi
echo "Test Suite passed on retry"
exit 0
EOF
chmod +x "$tmp_dir/fake_hang_once.sh"
XCTEST_ATTEMPT_TIMEOUT_SECONDS=1 bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-4 -- "$tmp_dir/fake_hang_once.sh" "$tmp_dir/attempt.count"
[ "$(cat "$tmp_dir/attempt.count")" = "2" ]
[ -f "$tmp_dir/run.log.attempt1" ]
grep -q "xcrun simctl shutdown all" "$calls_file"
grep -q "killall -9 Simulator com.apple.CoreSimulator.CoreSimulatorService" "$calls_file"
grep -q "xcrun simctl bootstatus SIM-4 -b" "$calls_file"

# 5. Wedged simctl shutdown during hard reset is bounded and still proceeds to killall + attempt 2.
reset_case
MOCK_SIMCTL_HANG=1 XCTEST_ATTEMPT_TIMEOUT_SECONDS=1 bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-5 -- "$tmp_dir/fake_hang_once.sh" "$tmp_dir/attempt.count"
[ "$(cat "$tmp_dir/attempt.count")" = "2" ]
grep -q "xcrun simctl shutdown all" "$calls_file"
grep -q "killall -9 Simulator com.apple.CoreSimulator.CoreSimulatorService" "$calls_file"
grep -q "xcrun simctl bootstatus SIM-5 -b" "$calls_file"

# 6. Two consecutive hangs stop after attempt 2 with exit 124 (no third retry).
reset_case
cat > "$tmp_dir/fake_hang_always.sh" <<'EOF'
#!/usr/bin/env bash
count_file="$1"
n=0
[ -f "$count_file" ] && n=$(cat "$count_file")
n=$((n + 1))
echo "$n" > "$count_file"
echo "hang attempt $n"
exec sleep 30
EOF
chmod +x "$tmp_dir/fake_hang_always.sh"
set +e
XCTEST_ATTEMPT_TIMEOUT_SECONDS=1 bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-6 -- "$tmp_dir/fake_hang_always.sh" "$tmp_dir/attempt.count"
rc=$?
set -e
[ "$rc" -eq 124 ]
[ "$(cat "$tmp_dir/attempt.count")" = "2" ]

# 7. PermissionError from os.killpg (macOS EPERM on xcodebuild/CoreSimulator children, run 53177411016):
#    falls back to signaling the direct child (SIGTERM -> SIGKILL), returns 124, hard-resets CoreSimulator,
#    and succeeds on attempt 2.
reset_case
mock_py="$tmp_dir/mock_py"
mkdir -p "$mock_py"
killpg_log="$tmp_dir/killpg.log"
: > "$killpg_log"
cat > "$mock_py/sitecustomize.py" <<'EOF'
import os

def _eperm_killpg(pgid, sig):
    log_path = os.environ.get("MOCK_KILLPG_LOG")
    if log_path:
        with open(log_path, "a", encoding="utf-8") as fh:
            fh.write(f"killpg {int(sig)}\n")
    raise PermissionError(1, "Operation not permitted")

os.killpg = _eperm_killpg
EOF
cat > "$tmp_dir/fake_hang_ignore_term_once.sh" <<'EOF'
#!/usr/bin/env bash
count_file="$1"
n=0
[ -f "$count_file" ] && n=$(cat "$count_file")
n=$((n + 1))
echo "$n" > "$count_file"
if [ "$n" -eq 1 ]; then
  echo "hanging with SIGTERM ignored..."
  trap '' TERM
  exec sleep 30
fi
echo "Test Suite passed after EPERM fallback"
exit 0
EOF
chmod +x "$tmp_dir/fake_hang_ignore_term_once.sh"
PYTHONPATH="$mock_py${PYTHONPATH:+:$PYTHONPATH}" \
  MOCK_KILLPG_LOG="$killpg_log" \
  XCTEST_ATTEMPT_TIMEOUT_SECONDS=1 \
  bash "$sut" "$tmp_dir/run.log" "$tmp_dir/out.xcresult" SIM-7 -- "$tmp_dir/fake_hang_ignore_term_once.sh" "$tmp_dir/attempt.count"
[ "$(cat "$tmp_dir/attempt.count")" = "2" ]
[ -f "$tmp_dir/run.log.attempt1" ]
[ "$(wc -l < "$killpg_log" | tr -d ' ')" -ge 2 ]
grep -q "xcrun simctl shutdown all" "$calls_file"
grep -q "killall -9 Simulator com.apple.CoreSimulator.CoreSimulatorService" "$calls_file"
grep -q "xcrun simctl bootstatus SIM-7 -b" "$calls_file"

echo "PASS: test_xctest_retry_on_runner_hang.sh (7/7 cases)"
