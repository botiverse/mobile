# `mobile_perf` — Closed-Loop Mobile Performance Harness

Pure Python 3.10+ standard-library package for Raft Android and iOS closed-loop
performance benchmarking, trace diagnostics, ScopeDB ingestion validation,
cohort-guarded paired A/B verdicts, and per-scenario sensitivity calibration.

Zero third-party Python dependencies. Existing `scripts/perf/` helpers remain
untouched.

## ScopeDB Schema Contract

Two authoritative tables are enforced by `scripts/mobile_perf/schema.py`:

| Table | Columns | Purpose |
| --- | --- | --- |
| `scopedb.perf.mobile_runs` | 38 | Longitudinal baseline, paired A/B, and calibration run metrics |
| `scopedb.perf.mobile_diagnose_runs` | 40 | Deep trace breakdown (`ui_thread_ms`, `render_thread_ms`, `metal_ms`, `top_hotspots`, `trace_sha256`, `trace_link`) |

### Cohort Key Invariant

Every row carries a deterministic `cohort_key`:

```text
dev:{device_id}|os:{os_version}|build:{build_type}|fx:{fixture_tag}|layout:{layout_mode}|hz:{refresh_hz}|warm:{warm_state}
```

- `refresh_hz` is mandatory (supplied explicitly via `--refresh-hz` or parsed from Android `dumpsys display`; no silent 60Hz fallback) and formatted as an integer when whole (`90`, `60`, `120`) or trimmed decimal (`59.94`).
- `cohort_key` **never** includes `app_version`, `app_build`, `commit_sha`, `thermal_start`, or `thermal_end`.

### Data Hygiene Rules

1. **Absent metrics are `null` (`None`), never `0`.** Positive timing/memory metrics reject `0`; Android keeps `metal_ms: null` and iOS keeps `render_thread_ms: null`.
2. **Release/R8 builds only (`#proj-mobile:#552`).** Any `build_type` containing `debug`, `non-r8`, `no-r8`, or `unoptimized` (case-insensitive) — or `extra.configuration` / `extra.build_configuration` set to `Debug`, or `extra.optimized=false` / `extra.r8_enabled=false` — is rejected by schema validation and fails closed in `rc-gate`. Use `android-alpha.yml` (`optimized=true`) / Release APK on Android, and `ios-simulator-app.yml` (`configuration=Release`; the default `macos_runner=auto` picks `instabox-macos-large`, `xcode-27-xlarge` is the fallback) / Release IPA on iOS.
3. **Cross-field `run_kind` and `calibration_injected_ms`.** Non-calibration rows (`baseline`, `ab`, `diagnose`) reject `calibration_injected_ms > 0`.
4. **Canonical per-project thermal enums.** Non-null `thermal_start`/`thermal_end` must match `raft-android` (`{none, light, moderate, severe, critical, emergency, shutdown}`) or `raft-ios` (`{nominal, fair, serious, critical}`).
5. **Zero-sample and thermally throttled rows stay in the table with `valid: false`.** `samples == 0` forces `valid = false` with `null` frame metrics; capture-time thermal throttling (either `thermal_start` or `thermal_end` in `{severe, critical, emergency, shutdown, serious}`, after stripping any optional `THERMAL_STATUS_` prefix, or thermal tier jump `>= 2`) marks `valid = false` and records `extra.thermal_invalid_reason`.
6. **Explicit units on `segments` & capture provenance.** Every numeric key in `segments` must end with `_ms`, `_mb`, `_count`, `_dp`, or `_ratio`. Parsers always populate `extra.capture_mode` (`perfetto`, `dumpsys_fallback`, `perfetto+dumpsys`, or `xctrace`).
7. **Canonical `top_hotspots` shape.** Each entry in `mobile_diagnose_runs.top_hotspots` has exact keys `{symbol, thread, self_ms, total_ms}` with `total_ms >= self_ms`.
8. **UTC timestamps.** `taken_at` must be ISO-8601 UTC ending in `Z`.

## Canonical Scenarios (`mobile-bench-v1` + `mobile-bench-large-v1` + Design System)

All 14 canonical scenarios cover core (`mobile-bench-v1`), large-server (`mobile-bench-large-v1`: 24 channels, 3,180 tasks, 180-reply thread), and Design System (`ds_list_scroll`) flows:

| Scenario | Fixture | Gate Profile | Primary KPI (Android / iOS) | Required `segments` |
| --- | --- | --- | --- | --- |
| `cold_start` | `mobile-bench-v1` | `cold_start` | `ttfd_ms` / `ttfd_ms` | `process_init_ms`, `compose_first_frame_ms`, `auth_bootstrap_ms`, `first_feed_render_ms` |
| `channel_switch` | `mobile-bench-v1` | `nav_push` | `duration_ms` / `duration_ms` | `input_delay_ms`, `network_ms`, `recompose_layout_ms`, `render_gpu_ms`, `frame_count` |
| `thread_scroll_ime` | `mobile-bench-v1` | `scroll_gesture` | `frame_p95_ms` / `hitch_ms_per_s` | `ui_thread_ms`, `recompose_ms`, `render_thread_or_metal_ms`, `ime_settle_ms`, `frame_count` |
| `thread_reply_ime_toggle` | `mobile-bench-v1` | `scroll_gesture` | `frame_p95_ms` / `hitch_ms_per_s` | `ui_thread_ms`, `recompose_ms`, `render_thread_or_metal_ms`, `ime_settle_ms`, `frame_count` |
| `composer_first_char` | `mobile-bench-v1` | `interaction_latency` | `duration_ms` / `duration_ms` | `first_char_p50_ms`, `first_char_p95_ms`, `key_to_state_ms`, `text_layout_ms`, `recompose_ms`, `draw_ms`, `frame_count` |
| `webview_open` | `mobile-bench-v1` | `interaction_latency` | `duration_ms` / `duration_ms` | `container_init_ms`, `prewarm_hit_count`, `network_ms`, `first_paint_ms` |
| `thread_open` | `mobile-bench-v1` | `nav_push` | `duration_ms` / `duration_ms` | `cache_rows_shown_ms`, `network_applied_ms`, `reading_anchor_attempt_count`, `visible_shift_dp`, `shift_count`, `frame_count` |
| `foreground_resume` | `mobile-bench-v1` | `interaction_latency` | `duration_ms` / `duration_ms` | `resume_first_frame_ms`, `mutex_wait_ms`, `jitter_wait_ms`, `network_fetch_ms`, `rss_mb`, `pss_mb`, `frame_count` |
| `tasks_tab_open_and_filter` | `mobile-bench-large-v1` | `scroll_gesture` | `frame_p95_ms` / `hitch_ms_per_s` | `ui_thread_ms`, `recompose_ms`, `render_thread_or_metal_ms`, `frame_count` |
| `server_drawer_swipe` | `mobile-bench-large-v1` | `scroll_gesture` | `frame_p95_ms` / `hitch_ms_per_s` | `ui_thread_ms`, `recompose_ms`, `render_thread_or_metal_ms`, `frame_count` |
| `activity_scroll_and_swipe` | `mobile-bench-large-v1` | `scroll_gesture` | `frame_p95_ms` / `hitch_ms_per_s` | `ui_thread_ms`, `recompose_ms`, `render_thread_or_metal_ms`, `frame_count` |
| `global_search_typeahead` | `mobile-bench-large-v1` | `interaction_latency` | `duration_ms` / `duration_ms` | `network_ms`, `recompose_layout_ms`, `frame_count` |
| `members_directory_and_detail_push` | `mobile-bench-large-v1` | `nav_push` | `duration_ms` / `duration_ms` | `network_ms`, `recompose_layout_ms`, `frame_count` |
| `ds_list_scroll` | `mobile-bench-v1` | `scroll_gesture` | `frame_p95_ms` / `hitch_ms_per_s` | `ui_thread_ms`, `recompose_ms`, `render_thread_or_metal_ms`, `frame_count` |

`thread_reply_ime_toggle` exercises a 2-layer navigation stack (`AppShell -> Channel -> ThreadReply`, `stack_depth=2`) with repeated IME open/close toggles (`ime_toggle_count=6`) to catch stacked-route recomposition and IME animation stalls on both 120Hz phones and lower-Hz cloud/virtual devices.

## Scenario-Aware `rc-gate` & Hz-Independent Invariants

`rc-gate` evaluates each scenario using its `gate_profile`:
- `nav_push`: `nav_transition_push_longest_frame_max_ms` (`≥90Hz`: ≤33/50ms; `60Hz`: ≤50/66ms) and `nav_transition_push_jank_ratio` (≤15%/25%).
- `scroll_gesture`: `frame_p95_ms` (`≥90Hz`: ≤12/16.7ms; `60Hz`: ≤16.7/25ms), `slow_frame_ratio` (≤5%/10%), and Apple HIG `hitch_ms_per_s` (≤5/10 ms/s).
- `cold_start`: `ttfd_ms` (≤1500/2000ms).
- `interaction_latency`: `duration_ms` against per-scenario budgets.

**Hz-independent invariants (enforced even on `<55Hz` software-rendered emulators):**
- **Android Vitals Frozen Frames (`>700ms`)**: any `frozen_frames_gt_700ms_count > 0` fails closed.
- **Store Threading Integrity**: any `store_write_off_dispatcher` or `blocking_call_on_store_dispatcher` violation fails closed (`== 0` required).
- **HTTP Fan-Out & Exact Duplicates**: tracks both path-normalized (`http_duplicate_request_count`) and query-canonical exact duplicates (`http_exact_duplicate_request_count`), failing on exact duplicate storms (`>2` by default or `--max-http-exact-duplicates`) or per-scenario fan-out ceilings (`--max-http-requests`).
- **Design System Recomposition & `Modifier.Node` Counters (`#proj-mobile:#547`)**: parses `ds_node_updates_count`, `ds_node_creates_count`, `ds_recomp_total_count`, `ds_recomp_redundant_count`, `ds_recomp_max_per_item_count`, and per-component `ds_recomp component=... count=... redundant=... maxPerItem=...` lines on both Android and iOS. `rc-gate` emits `WARN` during initial soak and escalates to `FAIL` with `--strict-ds-recomp`.

## Fixed-Budget Slow-Frame Breakdown (`>8.3ms` and `>16.7ms`)

Alongside refresh-rate-aware `slow_frame_count` and `slow_frame_ratio` (which compare frames against `1000 / refresh_hz`), parsers emit fixed-budget slow-frame metrics into `segments` whenever per-frame durations or full-window `dumpsys gfxinfo` `HISTOGRAM:` buckets are available:

- `segments.slow_frames_gt_8_3ms_count` / `segments.slow_frames_gt_8_3ms_ratio`: frames exceeding `1000 / 120` ms (`8.333ms`, 120Hz budget).
- `segments.slow_frames_gt_16_7ms_count` / `segments.slow_frames_gt_16_7ms_ratio`: frames exceeding `1000 / 60` ms (`16.667ms`, 60Hz budget).
- Provenance is recorded in `extra.fixed_budget_slow_frames_source` (`perfetto`, `gfxinfo_profiledata`, `gfxinfo_histogram`, or `xctrace_frame_duration`).
- **Data hygiene:** On summary-only / truncated-`PROFILEDATA` captures without `HISTOGRAM:`, hitch-only iOS traces without `<frame-duration>`, or zero-sample (`samples == 0`) runs, all four keys are omitted from `segments` (never fabricated as `0` or `null`). This avoids low-Hz virtual display blind spots (e.g. 15Hz / 30Hz devices where 18–25ms frames look 0% janky under refresh-rate budget) while keeping unknown data strictly absent.

## Capture Parser Notes

- **Android Perfetto (`android_perfetto.py`):** Hotspot SQL uses `INCLUDE PERFETTO MODULE slices.self_dur;` joined against `slice_self_dur`. Full-window `ui_thread_ms` and `render_thread_ms` come exclusively from `sched_slice` (`--perfetto-thread-cpu`), and trace `window_ms` from `trace_bounds` (`--perfetto-trace-bounds`) — never summed from `LIMIT 25` hotspots. When `--perfetto-compose` is supplied, both `compose_recomp_count` and `recompose_ms` (from `SUM(s.dur)/1e6`) are also propagated to `segments` so `ab-verdict` can evaluate them directly on `mobile_runs` JSONL.
- **Android `dumpsys gfxinfo` & logcat:** Both the summary block and `---PROFILEDATA---` are parsed; when the 120-frame ring buffer is truncated (`Total frames rendered > len(PROFILEDATA)`), full-window summary metrics are used with `worst_frame_ms = null` and `extra.gfxinfo_profiledata_truncated = true` (fixed-budget slow frames fall back to full-window `HISTOGRAM:` buckets when present, or are omitted when `HISTOGRAM:` is absent). Summary-only fallback always leaves `worst_frame_ms = null`. Non-zero `Flags` are retained by default (filtered by timestamp validity); pass `--exclude-window-layout-frames` to opt into dropping `Flags & 1`. `Displayed <package>/...` populates `segments.ttid_ms` and `segments.compose_first_frame_ms` (never `ttfd_ms`); `Fully drawn <package>/...` (or explicit `--ttfd-ms` / `SlockPerf` `ttfd_ms=` / `first_feed_render_ms=`) populates `ttfd_ms`. `SlockIme` `ime_animation_end` lines (both raw logcat and `raft-diagnostics.jsonl` JSON lines) populate `segments.ime_animation_count`, `segments.ime_animation_elapsed_p50_ms`, `segments.ime_animation_elapsed_p95_ms`, `segments.ime_animation_elapsed_max_ms`, `segments.ime_open_elapsed_p50_ms`, `segments.ime_close_elapsed_p50_ms`, `segments.ime_progress_frame_count`, `segments.ime_animation_timeout_count`, and `segments.ime_settle_ms` (plus `duration_ms` on `thread_reply_ime_toggle` when no explicit duration was provided). `SlockNavTransitionFrames` `nav_transition_frames` lines (both raw logcat and `raft-diagnostics.jsonl` JSON lines) populate `segments.nav_transition_*` and push-isolated `segments.nav_transition_push_*` metrics (omitted when absent; populates `duration_ms` on `channel_switch` only when no explicit duration was provided, and never hijacks `open_trace_summary.duration_ms` on `thread_open`).
- **iOS `xctrace` (`ios_xctrace.py`):** `--refresh-hz` is mandatory and there is no silent `5000ms` window default (`window_ms` is inferred from XML timestamps when available or taken from `--window-ms`; if unavailable, `window_ms` and `hitch_ms_per_s` stay `null`). `samples` counts frame samples strictly (from `<frame-duration>`, `--frame-count`, or app-log `frame_count`), while Time Profiler sample counts go to `extra.time_profile_sample_count`. Smooth 0-hitch runs with `samples > 0` emit `slow_frame_count = 0`, `hitch_ms_per_s = 0.0` (when `window_ms` is known), and `valid = true`. Fixed-budget slow-frame metrics are emitted whenever `<frame-duration>` rows are present and omitted on hitch-only traces. App-log `nav_transition_frames` lines (from `RaftIosFrameMetricsSessions.swift`, raw or `raft-diagnostics.jsonl` JSON lines) emit the exact same `segments.nav_transition_*` and `segments.nav_transition_push_*` keys as Android (including the same `channel_switch` `duration_ms` fallback when no explicit duration was provided, while never hijacking `open_trace_summary.duration_ms` on `thread_open`). Use `--process-name` to exclude rows from unrelated processes.

## CLI Usage

```bash
# List registered scenarios
python3 -m scripts.mobile_perf scenarios

# Validate ScopeDB JSONL files
python3 -m scripts.mobile_perf validate --kind run runs.jsonl
python3 -m scripts.mobile_perf validate --kind diagnose diagnose.jsonl

# Emit a Perfetto protobuf-text config for build.raft.app
python3 -m scripts.mobile_perf parse-android --emit-perfetto-config --config-duration-ms 10000 > mobile_perf.pbtx

# Parse Android dumpsys + logcat (or Perfetto SQL outputs) into validated JSONL (--append for multi-run files)
python3 -m scripts.mobile_perf parse-android \
  --run-id run-001 --commit-sha 0123456789abcdef0123456789abcdef01234567 \
  --app-version 1.31.0 --app-build 13100019 --scenario thread_open \
  --device-id 3f9a1c22 --device-model "Redmi Note 12" --os-version android-14 \
  --gfxinfo gfxinfo.txt --meminfo meminfo.txt --display display.txt \
  --thermal-start-file thermal_start.txt --thermal-end-file thermal_end.txt \
  --logcat logcat.txt --out-run runs.jsonl --out-diagnose diagnose.jsonl --append

# Parse iOS xctrace XML exports + app logs into validated JSONL
python3 -m scripts.mobile_perf parse-ios \
  --run-id ios-001 --commit-sha 0123456789abcdef0123456789abcdef01234567 \
  --app-version 1.31.0 --app-build 13100006 --scenario thread_open \
  --device-id 9b20e4d1 --device-model "iPhone 11" --os-version ios-17.6 \
  --refresh-hz 60 --process-name Raft \
  --hitches-xml hitches.xml --time-profile-xml time_profile.xml \
  --thermal-xml thermal.xml --metal-xml metal.xml --app-log diag.log \
  --out-run ios_runs.jsonl --out-diagnose ios_diagnose.jsonl --append

# Evaluate paired interleaved A/B runs (exit 0=improved/neutral, 1=regressed, 2=insufficient/noisy/invalid_cohort)
python3 -m scripts.mobile_perf ab-verdict ab_runs.jsonl --metric duration_ms
python3 -m scripts.mobile_perf ab-verdict ab_runs.jsonl --metric segments.slow_frames_gt_8_3ms_ratio
python3 -m scripts.mobile_perf ab-verdict ab_runs.jsonl --metric segments.slow_frames_gt_16_7ms_ratio
python3 -m scripts.mobile_perf ab-verdict ab_runs.jsonl --metric segments.ime_animation_elapsed_p50_ms
python3 -m scripts.mobile_perf ab-verdict ab_runs.jsonl --metric segments.nav_transition_push_longest_frame_max_ms
python3 -m scripts.mobile_perf ab-verdict ab_runs.jsonl --metric segments.nav_transition_push_jank_ratio

# Verify latency calibration (default 200ms synthetic stall)
python3 -m scripts.mobile_perf calibrate --base cal_base.jsonl --injected cal_200ms.jsonl --injected-ms 200

# Verify slow-frame calibration for thread_scroll_ime or thread_reply_ime_toggle (including fixed-budget ratios)
python3 -m scripts.mobile_perf calibrate --base scroll_base.jsonl --injected scroll_inj.jsonl \
  --mode slow_frames --injected-slow-frames 20
python3 -m scripts.mobile_perf calibrate --base ime_base.jsonl --injected ime_inj.jsonl \
  --metric segments.slow_frames_gt_8_3ms_ratio --injected-slow-frames 20

# Evaluate pre-release RC performance gate (scenario-aware suites: core, large-server, ds, all)
python3 -m scripts.mobile_perf rc-gate rc_runs.jsonl --baseline prev_release_runs.jsonl
python3 -m scripts.mobile_perf rc-gate rc_runs.jsonl --suite large-server --require-large-fixture --format json
python3 -m scripts.mobile_perf rc-gate ds_runs.jsonl --suite ds --strict-ds-recomp

# Instant triage of a real-device user feedback bundle (raft-diagnostics.zip / .jsonl / logcat)
python3 -m scripts.mobile_perf triage-bundle raft-diagnostics.zip --refresh-hz 120
```

## Paired A/B Verdict & Calibration Rules

- **Strict A/B cohort & structural gate:** Any mismatch in `cohort_key`, `scenario`, or `ab_session_id` (missing or multiple sessions), any non-`ab` `run_kind`, any `calibration_injected_ms > 0`, any unrecognized `ab_arm` (reported in `unrecognized_arm_count`/`unrecognized_arms`), or any duplicate `(ab_arm, iteration)` returns `verdict: "invalid_cohort"`.
- **Segment metric support:** `--metric` accepts any top-level numeric column, dotted `segments.<key>` (such as `segments.slow_frames_gt_8_3ms_ratio`, `segments.slow_frames_gt_16_7ms_ratio`, `segments.compose_recomp_count`, `segments.ime_animation_elapsed_p50_ms`), or shorthand segment keys absent from top-level columns.
- **Thermal guard & unverified telemetry:** Runs throttled at start or end (`severe`, `critical`, `emergency`, `shutdown`, `serious`, with optional `THERMAL_STATUS_` prefix stripped) or with thermal tier jump `>= 2` are flagged and excluded by default. Runs with missing or unrecognized `thermal_start`/`thermal_end` are explicitly counted in `thermal_unverified_count`/`thermal_unverified_runs` with a warning in `reasons`; pass `--strict-thermal` on `ab-verdict` or `calibrate` (CI gate mode) to fail closed as `invalid_cohort` whenever any evaluated run lacks verified thermal telemetry.
- **Noise-floor verdict rule:** Requires at least `min_pairs` (default `6`) valid paired iterations. Always uses the deterministic exact paired sign-flip test (`_exact_paired_sign_flip_p_value`, never discarding pairing) and `paired_median_delta` as the decision effect size (`abs_delta`, `relative_delta_pct`, and `improved`/`regressed` direction), while also reporting `median_delta = head_median - base_median`.
- **CLI exit codes (`ab-verdict`):** `0` for `improved` or `neutral`; `1` for `regressed`; `2` for `insufficient_samples`, `noisy`, or `invalid_cohort`.
- **Per-scenario calibration:** Enforces a strict metadata gate (`run_kind == "calibration"`, `base_rows` with `calibration_injected_ms` in `{null, 0}`, `injected_rows` with `calibration_injected_ms > 0`, matching `injected_ms` in `latency_ms` mode, and unique `iteration` per group) before running statistics. Supports both `latency_ms` (6 latency scenarios) and `slow_frames` (`thread_scroll_ime` and `thread_reply_ime_toggle`, on `slow_frame_ratio`, `segments.slow_frames_gt_8_3ms_ratio`, `segments.slow_frames_gt_16_7ms_ratio`, or `hitch_ms_per_s`), using paired median delta and exact paired sign-flip p-value when paired (`min_pairs = 6`).

## Running Tests

```bash
python3 -m unittest discover -s scripts/mobile_perf -v
```
