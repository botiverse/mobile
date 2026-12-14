"""Self-contained unit tests for scripts/mobile_perf."""

from __future__ import annotations

import copy
import hashlib
import io
import json
import re
import sys
import tempfile
import unittest
import zipfile
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path

# Ensure repo root is on sys.path under both `unittest discover -s scripts/mobile_perf`
# and direct script execution.
_REPO_ROOT = Path(__file__).resolve().parents[2]
if str(_REPO_ROOT) not in sys.path:
    sys.path.insert(0, str(_REPO_ROOT))

from scripts.mobile_perf import (  # noqa: E402
    DS_RECOMP_SEGMENT_KEYS,
    FIXED_BUDGET_60HZ_MS,
    FIXED_BUDGET_120HZ_MS,
    FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS,
    FROZEN_FRAME_SEGMENT_KEYS,
    HTTP_FANOUT_SEGMENT_KEYS,
    LARGE_SERVER_FIXTURE_TAG,
    MIN_HARDWARE_REFRESH_HZ,
    MOBILE_DIAGNOSE_RUNS_COLUMNS,
    MOBILE_RUNS_COLUMNS,
    RC_GATE_SUITES,
    SCENARIOS,
    SEGMENT_UNIT_SUFFIXES,
    STORE_THREADING_SEGMENT_KEYS,
    VALID_GATE_PROFILES,
    __main__ as cli,
    ab_verdict,
    android_perfetto,
    build_cohort_key,
    classify_thermal_status,
    evaluate_rc_gate,
    format_rc_gate_markdown,
    format_triage_markdown,
    ios_xctrace,
    make_diagnose_row,
    make_run_row,
    read_jsonl,
    scenarios,
    schema,
    thresholds_for_refresh_hz,
    triage_diagnostic_bundle,
    triage_diagnostic_lines,
    validate_diagnose_row,
    validate_jsonl_file,
    validate_run_row,
    write_jsonl,
)

# Inline verbatim copies of the authoritative ScopeDB sample rows.
SAMPLE_MOBILE_RUN_JSON = (
    '{"project":"raft-android","env":"staging","run_id":"selftest-0001",'
    '"tool_version":"mobile-perf/0.1.0","taken_at":"2026-11-28T04:20:00Z",'
    '"commit_sha":"0123456789abcdef0123456789abcdef01234567","app_version":"1.31.0",'
    '"app_build":"13100019","build_type":"release-profileable","scenario":"thread_open",'
    '"run_kind":"ab","ab_session_id":"ab-20261128-01","ab_arm":"base","iteration":1,'
    '"calibration_injected_ms":null,'
    '"cohort_key":"dev:3f9a1c22|os:android-14|build:release-profileable|fx:mobile-bench-v1|layout:phone|hz:90|warm:profile_warm",'
    '"device_id":"3f9a1c22","device_model":"Redmi Note 12","os_version":"android-14",'
    '"layout_mode":"phone","refresh_hz":90,"warm_state":"profile_warm",'
    '"fixture_tag":"mobile-bench-v1","thermal_start":"none","thermal_end":"light",'
    '"samples":412,"valid":true,"duration_ms":684,"ttfd_ms":null,'
    '"frame_p50_ms":8.9,"frame_p95_ms":18.2,"frame_p99_ms":34.5,'
    '"slow_frame_ratio":0.031,"hitch_ms_per_s":null,"mem_peak_mb":312.4,'
    '"segments":{"cache_rows_shown_ms":212,"network_applied_ms":455,'
    '"reading_anchor_attempt_count":3,"visible_shift_dp":36,"shift_count":1,"frame_count":412},'
    '"verdict":null,"extra":{}}'
)

SAMPLE_DIAGNOSE_RUN_JSON = (
    '{"project":"raft-ios","env":"staging","run_id":"selftest-d0001",'
    '"tool_version":"mobile-perf/0.1.0","taken_at":"2026-11-28T04:25:00Z",'
    '"commit_sha":"0123456789abcdef0123456789abcdef01234567","app_version":"1.31.0",'
    '"app_build":"13100006","build_type":"release-dsym","scenario":"thread_open",'
    '"run_kind":"baseline","ab_session_id":null,"ab_arm":null,"iteration":null,'
    '"calibration_injected_ms":null,'
    '"cohort_key":"dev:9b20e4d1|os:ios-17.6|build:release-dsym|fx:mobile-bench-v1|layout:phone|hz:60|warm:profile_warm",'
    '"device_id":"9b20e4d1","device_model":"iPhone 11","os_version":"ios-17.6",'
    '"layout_mode":"phone","refresh_hz":60,"warm_state":"profile_warm",'
    '"fixture_tag":"mobile-bench-v1","thermal_start":"nominal","thermal_end":"fair",'
    '"samples":388,"valid":true,"window_ms":5000,"ui_thread_ms":1420,'
    '"render_thread_ms":null,"metal_ms":610,"worst_frame_ms":96.4,'
    '"slow_frame_count":7,"compose_recomp_count":null,'
    '"top_hotspots":[{"symbol":"ThreadReadingAnchorKeeper.apply","thread":"main","self_ms":212.5,"total_ms":388.0}],'
    '"segments":{"cache_rows_shown_ms":198,"network_applied_ms":503},'
    '"trace_sha256":"<sha256 of the .trace bundle>","trace_link":"<where the raw trace is kept>",'
    '"verdict":null,"extra":{}}'
)


def _make_ab_row(
    *,
    arm: str | None = "base",
    iteration: int | None = 1,
    duration_ms: float | None = 680.0,
    ttfd_ms: float | None = None,
    slow_frame_ratio: float | None = None,
    hitch_ms_per_s: float | None = None,
    device_id: str = "3f9a1c22",
    scenario: str = "thread_open",
    project: str = "raft-android",
    os_version: str | None = None,
    build_type: str | None = None,
    refresh_hz: float | None = None,
    thermal_start: str | None = "none",
    thermal_end: str | None = "light",
    valid: bool = True,
    samples: int = 400,
    calibration_injected_ms: float | None = None,
    run_kind: str = "ab",
    ab_session_id: str | None = "ab-20261128-test",
    segments: dict | None = None,
    extra: dict | None = None,
) -> dict:
    is_ios = project == "raft-ios"
    eff_os = os_version or ("ios-17.6" if is_ios else "android-14")
    eff_build = build_type or ("release-dsym" if is_ios else "release-profileable")
    eff_hz = refresh_hz if refresh_hz is not None else (60 if is_ios else 90)
    eff_sfr = slow_frame_ratio if slow_frame_ratio is not None else (0.02 if (samples > 0 and not is_ios) else None)
    return make_run_row(
        project=project,
        env="staging",
        run_id=f"{arm}-{iteration}",
        taken_at="2026-11-28T04:30:00Z",
        commit_sha="0123456789abcdef0123456789abcdef01234567",
        app_version="1.31.0",
        app_build="13100019",
        build_type=eff_build,
        scenario=scenario,
        run_kind=run_kind,
        ab_session_id=ab_session_id if run_kind == "ab" else None,
        ab_arm=arm if run_kind == "ab" else None,
        iteration=iteration,
        calibration_injected_ms=calibration_injected_ms,
        device_id=device_id,
        device_model="iPhone 11" if is_ios else "Redmi Note 12",
        os_version=eff_os,
        layout_mode="phone",
        refresh_hz=eff_hz,
        warm_state="profile_warm",
        fixture_tag="mobile-bench-v1",
        thermal_start=thermal_start,
        thermal_end=thermal_end,
        samples=samples,
        valid=valid,
        duration_ms=duration_ms,
        ttfd_ms=ttfd_ms,
        frame_p50_ms=8.5 if samples > 0 else None,
        frame_p95_ms=16.0 if samples > 0 else None,
        frame_p99_ms=28.0 if samples > 0 else None,
        slow_frame_ratio=eff_sfr,
        hitch_ms_per_s=hitch_ms_per_s,
        mem_peak_mb=300.0,
        segments=(
            dict(segments)
            if segments is not None
            else {"cache_rows_shown_ms": 200, "network_applied_ms": 420}
        ),
        extra=extra or {},
    )


class TestSchemaContract(unittest.TestCase):
    def test_authoritative_sample_rows_pass_verbatim(self) -> None:
        run_row = json.loads(SAMPLE_MOBILE_RUN_JSON)
        diag_row = json.loads(SAMPLE_DIAGNOSE_RUN_JSON)

        self.assertEqual(len(MOBILE_RUNS_COLUMNS), 38)
        self.assertEqual(len(MOBILE_DIAGNOSE_RUNS_COLUMNS), 40)
        self.assertEqual(tuple(run_row.keys()), MOBILE_RUNS_COLUMNS)
        self.assertEqual(tuple(diag_row.keys()), MOBILE_DIAGNOSE_RUNS_COLUMNS)

        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])

        with tempfile.TemporaryDirectory() as tmp:
            run_path = Path(tmp) / "sample.jsonl"
            diag_path = Path(tmp) / "sample_diag.jsonl"
            write_jsonl(run_path, [run_row], kind="run")
            write_jsonl(diag_path, [diag_row], kind="diagnose")
            self.assertEqual(validate_jsonl_file(run_path, "run"), [])
            self.assertEqual(validate_jsonl_file(diag_path, "diagnose"), [])

    def test_build_cohort_key_formatting(self) -> None:
        key_int = build_cohort_key(
            "3f9a1c22", "android-14", "release-profileable", "mobile-bench-v1", "phone", 90.0, "profile_warm"
        )
        self.assertEqual(
            key_int,
            "dev:3f9a1c22|os:android-14|build:release-profileable|fx:mobile-bench-v1|layout:phone|hz:90|warm:profile_warm",
        )
        key_frac = build_cohort_key(
            "abc", "ios-18.0", "release-dsym", "mobile-bench-v1", "tablet", 59.94, "cold"
        )
        self.assertIn("|hz:59.94|", key_frac)
        for forbidden in ("app_version", "app_build", "commit_sha", "thermal_start", "thermal_end"):
            self.assertNotIn(forbidden, key_int)

    def test_rejects_wrong_cohort_key_and_forbidden_tokens(self) -> None:
        row = json.loads(SAMPLE_MOBILE_RUN_JSON)
        row["cohort_key"] = row["cohort_key"] + "|commit_sha:0123"
        errors = validate_run_row(row)
        self.assertTrue(any("commit_sha" in e for e in errors))
        self.assertTrue(any("cohort_key mismatch" in e for e in errors))

    def test_rejects_zero_placeholders_for_absent_metrics(self) -> None:
        row = json.loads(SAMPLE_MOBILE_RUN_JSON)
        row["ttfd_ms"] = 0
        errors = validate_run_row(row)
        self.assertTrue(any("ttfd_ms" in e and "never 0" in e for e in errors))

        diag = json.loads(SAMPLE_DIAGNOSE_RUN_JSON)
        diag["render_thread_ms"] = 0
        diag_errors = validate_diagnose_row(diag)
        self.assertTrue(any("render_thread_ms" in e for e in diag_errors))

    def test_zero_samples_requires_valid_false_and_null_frame_metrics(self) -> None:
        row = json.loads(SAMPLE_MOBILE_RUN_JSON)
        row["samples"] = 0
        row["valid"] = True
        errors = validate_run_row(row)
        self.assertTrue(any("samples == 0 requires valid=False" in e for e in errors))

        zero_row = make_run_row(
            project="raft-android",
            env="staging",
            run_id="zero-001",
            taken_at="2026-11-28T04:20:00Z",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            run_kind="baseline",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            layout_mode="phone",
            refresh_hz=90,
            warm_state="profile_warm",
            fixture_tag="mobile-bench-v1",
            samples=0,
            valid=True,  # Forced to False by make_run_row!
        )
        self.assertFalse(zero_row["valid"])
        self.assertEqual(validate_run_row(zero_row), [])

        bad_zero = copy.deepcopy(zero_row)
        bad_zero["slow_frame_ratio"] = 0.0
        self.assertTrue(any("slow_frame_ratio" in e for e in validate_run_row(bad_zero)))

    def test_rejects_missing_unit_suffix_in_segments(self) -> None:
        row = json.loads(SAMPLE_MOBILE_RUN_JSON)
        row["segments"]["cache_rows_shown"] = 212
        errors = validate_run_row(row)
        self.assertTrue(any("segments.cache_rows_shown" in e for e in errors))

    def test_rejects_missing_columns_and_bad_hotspots(self) -> None:
        row = json.loads(SAMPLE_MOBILE_RUN_JSON)
        del row["mem_peak_mb"]
        errors = validate_run_row(row)
        self.assertTrue(any("missing columns" in e and "mem_peak_mb" in e for e in errors))

        diag = json.loads(SAMPLE_DIAGNOSE_RUN_JSON)
        diag["top_hotspots"] = [{"symbol": "foo", "thread": "main", "self_ms": 50.0, "total_ms": 10.0}]
        diag_errors = validate_diagnose_row(diag)
        self.assertTrue(any("total_ms" in e for e in diag_errors))

        diag2 = json.loads(SAMPLE_DIAGNOSE_RUN_JSON)
        diag2["taken_at"] = "2026-11-28 04:25:00"
        self.assertTrue(any("taken_at" in e for e in validate_diagnose_row(diag2)))

    def test_hard_rejects_debug_build_type(self) -> None:
        for bad_bt in ("debug", "Debug", "debug-profileable", "release-DEBUG"):
            row = _make_ab_row(build_type=bad_bt)
            errors = validate_run_row(row)
            self.assertTrue(any("debug" in e.lower() for e in errors), f"expected reject for {bad_bt}")

        diag = json.loads(SAMPLE_DIAGNOSE_RUN_JSON)
        diag["build_type"] = "Debug-dSYM"
        diag["cohort_key"] = build_cohort_key(
            diag["device_id"],
            diag["os_version"],
            diag["build_type"],
            diag["fixture_tag"],
            diag["layout_mode"],
            diag["refresh_hz"],
            diag["warm_state"],
        )
        self.assertTrue(any("debug" in e.lower() for e in validate_diagnose_row(diag)))

    def test_rejects_calibration_injected_ms_on_non_calibration_run_kinds(self) -> None:
        for rk in ("baseline", "ab", "diagnose"):
            row = _make_ab_row(run_kind=rk, calibration_injected_ms=200.0)
            errors = validate_run_row(row)
            self.assertTrue(
                any("calibration_injected_ms" in e for e in errors),
                f"expected error for run_kind={rk} with calibration_injected_ms=200",
            )
            row_zero = _make_ab_row(run_kind=rk, calibration_injected_ms=0.0)
            self.assertEqual(validate_run_row(row_zero), [])

        cal_row = _make_ab_row(run_kind="calibration", calibration_injected_ms=200.0)
        self.assertEqual(validate_run_row(cal_row), [])

    def test_enforces_per_project_canonical_thermal_enums(self) -> None:
        # Android rejects iOS thermal state and raw prefixed/uppercase forms.
        for bad_android in ("nominal", "fair", "serious", "THERMAL_STATUS_SEVERE", "SEVERE", "warm"):
            row = _make_ab_row(project="raft-android", thermal_start="none", thermal_end=bad_android)
            errors = validate_run_row(row)
            self.assertTrue(
                any("thermal_end for raft-android" in e for e in errors),
                f"Android should reject thermal_end={bad_android!r}",
            )

        # iOS rejects Android thermal states and non-lowercase forms.
        for bad_ios in ("none", "light", "moderate", "severe", "Nominal", "Serious"):
            row = _make_ab_row(project="raft-ios", thermal_start="nominal", thermal_end=bad_ios)
            errors = validate_run_row(row)
            self.assertTrue(
                any("thermal_end for raft-ios" in e for e in errors),
                f"iOS should reject thermal_end={bad_ios!r}",
            )

        # Canonical states pass on each platform.
        self.assertEqual(
            validate_run_row(_make_ab_row(project="raft-android", thermal_start="none", thermal_end="moderate")),
            [],
        )
        self.assertEqual(
            validate_run_row(_make_ab_row(project="raft-ios", thermal_start="nominal", thermal_end="critical")),
            [],
        )

    def test_write_jsonl_append_mode(self) -> None:
        row1 = _make_ab_row(arm="base", iteration=1, duration_ms=680.0)
        row2 = _make_ab_row(arm="head", iteration=1, duration_ms=610.0)
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "runs.jsonl"
            self.assertEqual(write_jsonl(path, [row1], kind="run"), 1)
            self.assertEqual(write_jsonl(path, [row2], kind="run", append=True), 1)
            loaded = read_jsonl(path)
            self.assertEqual(len(loaded), 2)
            self.assertEqual([r["run_id"] for r in loaded], ["base-1", "head-1"])
            self.assertEqual(validate_jsonl_file(path, "run"), [])


    def test_validates_fixed_budget_slow_frame_segment_invariants(self) -> None:
        self.assertAlmostEqual(FIXED_BUDGET_120HZ_MS, 1000.0 / 120.0, places=9)
        self.assertAlmostEqual(FIXED_BUDGET_60HZ_MS, 1000.0 / 60.0, places=9)

        # Valid fixed-budget metrics pass on both run and diagnose rows.
        ok_row = _make_ab_row(
            samples=100,
            segments={
                "frame_count": 100,
                "slow_frames_gt_8_3ms_count": 40,
                "slow_frames_gt_8_3ms_ratio": 0.4,
                "slow_frames_gt_16_7ms_count": 15,
                "slow_frames_gt_16_7ms_ratio": 0.15,
            },
        )
        self.assertEqual(validate_run_row(ok_row), [])

        # Monotonicity violation (gt_16_7 > gt_8_3) rejected.
        bad_mono_count = _make_ab_row(
            samples=100,
            segments={
                "slow_frames_gt_8_3ms_count": 10,
                "slow_frames_gt_16_7ms_count": 12,
            },
        )
        self.assertTrue(any("slow_frames_gt_16_7ms_count" in e for e in validate_run_row(bad_mono_count)))

        bad_mono_ratio = _make_ab_row(
            samples=100,
            segments={
                "slow_frames_gt_8_3ms_ratio": 0.1,
                "slow_frames_gt_16_7ms_ratio": 0.2,
            },
        )
        self.assertTrue(any("slow_frames_gt_16_7ms_ratio" in e for e in validate_run_row(bad_mono_ratio)))

        # Out-of-bounds count (> samples, negative, bool) or ratio (> 1.0, < 0.0) rejected.
        bad_exceed = _make_ab_row(samples=50, segments={"slow_frames_gt_8_3ms_count": 51})
        self.assertTrue(any("must be <= samples" in e for e in validate_run_row(bad_exceed)))

        bad_ratio = _make_ab_row(samples=50, segments={"slow_frames_gt_8_3ms_ratio": 1.2})
        self.assertTrue(any("[0.0, 1.0]" in e for e in validate_run_row(bad_ratio)))

        bad_bool = _make_ab_row(samples=50, segments={"slow_frames_gt_8_3ms_count": True})
        self.assertTrue(any("non-negative integer" in e for e in validate_run_row(bad_bool)))

        # Zero-sample row MUST omit fixed-budget keys (never fabricate 0).
        bad_zero = _make_ab_row(
            samples=0,
            valid=False,
            segments={"slow_frames_gt_8_3ms_count": 0, "slow_frames_gt_8_3ms_ratio": 0.0},
        )
        zero_errs = validate_run_row(bad_zero)
        self.assertTrue(any("slow_frames_gt_8_3ms_count" in e and "samples == 0" in e for e in zero_errs))
        self.assertTrue(any("slow_frames_gt_8_3ms_ratio" in e and "samples == 0" in e for e in zero_errs))

    def test_validates_frozen_frame_and_http_fanout_segment_invariants(self) -> None:
        ok_row = _make_ab_row(
            samples=100,
            segments={
                "frame_count": 100,
                "slow_frames_gt_8_3ms_count": 40,
                "slow_frames_gt_8_3ms_ratio": 0.4,
                "slow_frames_gt_16_7ms_count": 15,
                "slow_frames_gt_16_7ms_ratio": 0.15,
                "slow_frames_gt_100ms_count": 3,
                "frozen_frames_gt_700ms_count": 1,
                "frozen_frames_gt_700ms_ratio": 0.01,
                "http_request_count": 11,
                "http_duplicate_request_count": 3,
            },
        )
        self.assertEqual(validate_run_row(ok_row), [])

        # Monotonicity: frozen > 100ms, 100ms > 16.7ms, frozen > 8.3ms (transitive), frozen_ratio > 16.7ms_ratio.
        self.assertTrue(
            any(
                "frozen_frames_gt_700ms_count" in e
                for e in validate_run_row(
                    _make_ab_row(
                        samples=100,
                        segments={"slow_frames_gt_100ms_count": 1, "frozen_frames_gt_700ms_count": 2},
                    )
                )
            )
        )
        self.assertTrue(
            any(
                "slow_frames_gt_100ms_count" in e
                for e in validate_run_row(
                    _make_ab_row(
                        samples=100,
                        segments={"slow_frames_gt_16_7ms_count": 2, "slow_frames_gt_100ms_count": 3},
                    )
                )
            )
        )
        self.assertTrue(
            any(
                "frozen_frames_gt_700ms_count" in e
                for e in validate_run_row(
                    _make_ab_row(
                        samples=100,
                        segments={"slow_frames_gt_8_3ms_count": 1, "frozen_frames_gt_700ms_count": 2},
                    )
                )
            )
        )
        self.assertTrue(
            any(
                "frozen_frames_gt_700ms_ratio" in e
                for e in validate_run_row(
                    _make_ab_row(
                        samples=100,
                        segments={"slow_frames_gt_16_7ms_ratio": 0.05, "frozen_frames_gt_700ms_ratio": 0.1},
                    )
                )
            )
        )
        # Zero-sample row must omit frozen frame keys.
        zero_frozen = _make_ab_row(
            samples=0,
            valid=False,
            segments={"frozen_frames_gt_700ms_count": 0, "frozen_frames_gt_700ms_ratio": 0.0},
        )
        zf_errs = validate_run_row(zero_frozen)
        self.assertTrue(any("frozen_frames_gt_700ms_count" in e and "samples == 0" in e for e in zf_errs))
        self.assertTrue(any("frozen_frames_gt_700ms_ratio" in e and "samples == 0" in e for e in zf_errs))

        # HTTP fan-out: dup > total or negative rejected.
        self.assertTrue(
            any(
                "http_duplicate_request_count" in e
                for e in validate_run_row(
                    _make_ab_row(
                        samples=50,
                        segments={"http_request_count": 4, "http_duplicate_request_count": 5},
                    )
                )
            )
        )
        self.assertTrue(
            any(
                "http_request_count" in e
                for e in validate_run_row(
                    _make_ab_row(samples=50, segments={"http_request_count": -1})
                )
            )
        )


class TestScenariosRegistry(unittest.TestCase):
    def test_fourteen_registered_scenarios_core_large_server_and_ds(self) -> None:
        expected_segments = {
            "cold_start": (
                "process_init_ms",
                "compose_first_frame_ms",
                "auth_bootstrap_ms",
                "first_feed_render_ms",
            ),
            "channel_switch": (
                "input_delay_ms",
                "network_ms",
                "recompose_layout_ms",
                "render_gpu_ms",
                "frame_count",
            ),
            "thread_scroll_ime": (
                "ui_thread_ms",
                "recompose_ms",
                "render_thread_or_metal_ms",
                "ime_settle_ms",
                "frame_count",
            ),
            "thread_reply_ime_toggle": (
                "ui_thread_ms",
                "recompose_ms",
                "render_thread_or_metal_ms",
                "ime_settle_ms",
                "frame_count",
            ),
            "composer_first_char": (
                "first_char_p50_ms",
                "first_char_p95_ms",
                "key_to_state_ms",
                "text_layout_ms",
                "recompose_ms",
                "draw_ms",
                "frame_count",
            ),
            "webview_open": (
                "container_init_ms",
                "prewarm_hit_count",
                "network_ms",
                "first_paint_ms",
            ),
            "thread_open": (
                "cache_rows_shown_ms",
                "network_applied_ms",
                "reading_anchor_attempt_count",
                "visible_shift_dp",
                "shift_count",
                "frame_count",
            ),
            "foreground_resume": (
                "resume_first_frame_ms",
                "mutex_wait_ms",
                "jitter_wait_ms",
                "network_fetch_ms",
                "rss_mb",
                "pss_mb",
                "frame_count",
            ),
            "tasks_tab_open_and_filter": (
                "ui_thread_ms",
                "recompose_ms",
                "render_thread_or_metal_ms",
                "frame_count",
            ),
            "server_drawer_swipe": (
                "ui_thread_ms",
                "recompose_ms",
                "render_thread_or_metal_ms",
                "frame_count",
            ),
            "activity_scroll_and_swipe": (
                "ui_thread_ms",
                "recompose_ms",
                "render_thread_or_metal_ms",
                "frame_count",
            ),
            "global_search_typeahead": (
                "network_ms",
                "recompose_layout_ms",
                "frame_count",
            ),
            "members_directory_and_detail_push": (
                "network_ms",
                "recompose_layout_ms",
                "frame_count",
            ),
            "ds_list_scroll": (
                "ui_thread_ms",
                "recompose_ms",
                "render_thread_or_metal_ms",
                "frame_count",
            ),
        }
        large_server_scenarios = {
            "tasks_tab_open_and_filter",
            "server_drawer_swipe",
            "activity_scroll_and_swipe",
            "global_search_typeahead",
            "members_directory_and_detail_push",
        }
        self.assertEqual(set(SCENARIOS.keys()), set(expected_segments.keys()))
        for spec in scenarios.list_scenarios():
            expected_fixture = LARGE_SERVER_FIXTURE_TAG if spec.name in large_server_scenarios else "mobile-bench-v1"
            self.assertEqual(spec.fixture_tag, expected_fixture)
            self.assertIn(spec.gate_profile, VALID_GATE_PROFILES)
            self.assertTrue(spec.online_events)
            self.assertIn(spec.primary_kpi, MOBILE_RUNS_COLUMNS)
            self.assertIn(spec.ios_primary_kpi, MOBILE_RUNS_COLUMNS)
            self.assertIn(spec.calibration_metric, MOBILE_RUNS_COLUMNS)
            self.assertIn(spec.ios_calibration_metric, MOBILE_RUNS_COLUMNS)
            self.assertEqual(spec.required_segments, expected_segments[spec.name])
            for opt_key in (
                FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS
                + FROZEN_FRAME_SEGMENT_KEYS
                + HTTP_FANOUT_SEGMENT_KEYS
                + STORE_THREADING_SEGMENT_KEYS
                + DS_RECOMP_SEGMENT_KEYS
            ):
                self.assertIn(opt_key, spec.optional_segments)
            for seg in spec.required_segments + spec.optional_segments:
                self.assertTrue(seg.endswith(SEGMENT_UNIT_SUFFIXES), f"{spec.name}: {seg}")

        # Verify suite presets cover registered scenarios cleanly.
        self.assertEqual(set(RC_GATE_SUITES.keys()), {"core", "large-server", "ds", "all"})
        self.assertEqual(set(RC_GATE_SUITES["all"]), set(SCENARIOS.keys()))
        self.assertEqual(RC_GATE_SUITES["ds"], ("ds_list_scroll",))

        # Per-scenario calibration configs: latency_ms vs slow_frames.
        self.assertEqual(scenarios.get_calibration_config("cold_start"), ("latency_ms", "ttfd_ms"))
        self.assertEqual(scenarios.get_calibration_config("cold_start", project="raft-ios"), ("latency_ms", "ttfd_ms"))
        for sc_name in (
            "channel_switch",
            "composer_first_char",
            "webview_open",
            "thread_open",
            "foreground_resume",
            "global_search_typeahead",
            "members_directory_and_detail_push",
        ):
            self.assertEqual(scenarios.get_calibration_config(sc_name), ("latency_ms", "duration_ms"))
        for sc_name in (
            "thread_scroll_ime",
            "thread_reply_ime_toggle",
            "tasks_tab_open_and_filter",
            "server_drawer_swipe",
            "activity_scroll_and_swipe",
            "ds_list_scroll",
        ):
            self.assertEqual(
                scenarios.get_calibration_config(sc_name, project="raft-android"),
                ("slow_frames", "slow_frame_ratio"),
            )
            self.assertEqual(
                scenarios.get_calibration_config(sc_name, project="raft-ios"),
                ("slow_frames", "hitch_ms_per_s"),
            )

        # Verify 2-layer stacked navigation metadata on thread_reply_ime_toggle.
        reply_ime = scenarios.get_scenario("thread_reply_ime_toggle")
        self.assertEqual(reply_ime.android_capture["stack_depth"], 2)
        self.assertEqual(reply_ime.android_capture["navigation_path"], ("AppShell", "Channel", "ThreadReply"))
        self.assertEqual(reply_ime.android_capture["ime_toggle_count"], 6)
        self.assertIn("ime_animation_end", reply_ime.android_capture["logcat_filter"])
        self.assertIn("ime_animation_elapsed_p50_ms", reply_ime.optional_segments)
        self.assertIn("compose_recomp_count", reply_ime.optional_segments)
        self.assertEqual(reply_ime.ios_capture["stack_depth"], 2)
        self.assertEqual(reply_ime.ios_capture["navigation_path"], ("AppShell", "Channel", "ThreadReply"))


class TestAndroidPerfettoAndFallback(unittest.TestCase):
    def test_build_perfetto_config_contents(self) -> None:
        cfg = android_perfetto.build_perfetto_config("build.raft.app", 12000)
        for needle in (
            "duration_ms: 12000",
            'ftrace_events: "sched/sched_switch"',
            'atrace_categories: "gfx"',
            'atrace_categories: "view"',
            'atrace_categories: "binder_driver"',
            'atrace_categories: "am"',
            'atrace_categories: "wm"',
            'atrace_apps: "build.raft.app"',
            'name: "android.surfaceflinger.frametimeline"',
            'name: "linux.process_stats"',
            'name: "android.log"',
        ):
            self.assertIn(needle, cfg)
        self.assertNotIn('name: "linux.perf"', cfg)

    def test_build_perfetto_config_with_optional_linux_perf(self) -> None:
        cfg = android_perfetto.build_perfetto_config(
            "build.raft.app",
            15000,
            include_perf=True,
            perf_frequency_hz=120,
            perf_ring_buffer_pages=256,
            perf_buffer_kb=16384,
        )
        for needle in (
            "duration_ms: 15000",
            "size_kb: 16384",
            'name: "linux.perf"',
            "target_buffer: 2",
            "perf_event_config {",
            "frequency: 120",
            "timestamp_clock: PERF_CLOCK_BOOTTIME",
            'target_cmdline: "build.raft.app"',
            "ring_buffer_pages: 256",
        ):
            self.assertIn(needle, cfg)

        with self.assertRaises(ValueError):
            android_perfetto.build_perfetto_config("build.raft.app", 10000, include_perf=True, perf_frequency_hz=0)
        with self.assertRaises(ValueError):
            android_perfetto.build_perfetto_config("build.raft.app", 10000, include_perf=True, perf_ring_buffer_pages=100)
        with self.assertRaises(ValueError):
            android_perfetto.build_perfetto_config("build.raft.app", 10000, include_perf=True, perf_buffer_kb=0)

        sql = android_perfetto.render_perfetto_sql(
            android_perfetto.PERFETTO_PERF_CALLSTACK_HOTSPOTS_SQL, "build.raft.app"
        )
        self.assertIn("FROM perf_sample ps", sql)
        self.assertIn("WHERE p.name = 'build.raft.app'", sql)

    def test_perfetto_sql_templates_use_slices_self_dur_and_sched_slice(self) -> None:
        for sql in (
            android_perfetto.PERFETTO_MAIN_THREAD_HOTSPOTS_SQL,
            android_perfetto.PERFETTO_RENDER_THREAD_HOTSPOTS_SQL,
        ):
            self.assertIn("INCLUDE PERFETTO MODULE slices.self_dur;", sql)
            self.assertIn("JOIN slice_self_dur sd ON s.id = sd.id", sql)
            self.assertIn("SUM(sd.self_dur) / 1e6 AS self_ms", sql)
            self.assertIn("SUM(s.dur) / 1e6 AS total_ms", sql)
            self.assertIsNone(re.search(r"\bs\.self_dur\b", sql))

        self.assertIn("FROM sched_slice ss", android_perfetto.PERFETTO_THREAD_CPU_SQL)
        self.assertIn("t.is_main_thread = 1", android_perfetto.PERFETTO_THREAD_CPU_SQL)
        self.assertIn("t.name = 'RenderThread'", android_perfetto.PERFETTO_THREAD_CPU_SQL)
        self.assertIn("SUM(ss.dur) / 1e6 AS cpu_ms", android_perfetto.PERFETTO_THREAD_CPU_SQL)

        self.assertIn("FROM trace_bounds", android_perfetto.PERFETTO_TRACE_BOUNDS_SQL)
        self.assertIn("(end_ts - start_ts) / 1e6 AS window_ms", android_perfetto.PERFETTO_TRACE_BOUNDS_SQL)

    def test_android_fallback_dumpsys_and_logcat_parse(self) -> None:
        # 10 framestats rows at 90Hz (budget = 11.111ms), including Flags=4 (kept) and one invalid timestamp row (dropped).
        framestats_rows = [
            "Flags,IntendedVsync,Vsync,OldestInputEvent,NewestInputEvent,HandleInputStart,AnimationStart,PerformTraversalsStart,DrawStart,SyncQueued,SyncStart,IssueDrawCommandsStart,SwapBuffers,FrameCompleted",
        ]
        durs_ms = [6.0, 7.2, 8.0, 8.5, 9.0, 9.2, 9.8, 10.5, 18.4, 34.2]
        base_ns = 1_000_000_000_000
        for idx, dur in enumerate(durs_ms):
            iv = base_ns + idx * 11_111_111
            fc = iv + int(dur * 1_000_000)
            flag = 4 if idx == 8 else 0
            framestats_rows.append(f"{flag},{iv},{iv},0,0,0,0,0,0,0,0,0,0,{fc}")
        # Add invalid timestamp rows (IntendedVsync=0 and FrameCompleted <= IntendedVsync) that must be dropped.
        framestats_rows.append(f"0,0,0,0,0,0,0,0,0,0,0,0,0,{base_ns + 50_000_000}")
        framestats_rows.append(f"0,{base_ns},{base_ns},0,0,0,0,0,0,0,0,0,0,{base_ns}")
        gfxinfo_text = "Graphics info for build.raft.app\n---PROFILEDATA---\n" + "\n".join(framestats_rows) + "\n---PROFILEDATA---\n"

        meminfo_text = "App Summary\n  TOTAL PSS:   319897            TOTAL RSS:   420000\n"
        thermal_start_text = "Thermal Status:\n  Current status: 0\n"
        thermal_end_text = "Thermal Status:\n  Current status: 1\n"
        display_text = (
            "mActiveModeId=2\n"
            "DisplayModeRecord{mMode={id=1, width=1080, height=2400, fps=60.000004}}\n"
            "DisplayModeRecord{mMode={id=2, width=1080, height=2400, fps=90.00001}}\n"
        )
        logcat_text = "\n".join(
            [
                "11-28 04:20:01.100 D/SlockPerf: open_trace_summary trace_id=abc duration_ms=684 cache_rows_shown_ms=212 network_applied_ms=455 shift_count=2 shift_sum_dp=36.0 shift_max_dp=24.0 shifts_after_positioned=1 uploaded=false",
                "11-28 04:20:01.101 D/SlockPerf: open_trace_shift trace_id=abc seq=1 t_ms=240 delta_dp=12.0 phase=cache_rows_shown cause=reading_anchor owner_attempt=1",
                "11-28 04:20:01.102 D/SlockPerf: open_trace_shift trace_id=abc seq=2 t_ms=460 delta_dp=24.0 phase=network_applied cause=reading_anchor owner_attempt=3",
            ]
        )
        raw_trace = b"fake-perfetto-trace-payload"

        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-fallback-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            window_ms=6000.0,
            gfxinfo_text=gfxinfo_text,
            meminfo_text=meminfo_text,
            thermal_start_text=thermal_start_text,
            thermal_end_text=thermal_end_text,
            display_text=display_text,
            logcat_text=logcat_text,
            trace_bytes=raw_trace,
            trace_link="s3://perf-traces/and-fallback-01.perfetto-trace",
            taken_at="2026-11-28T04:20:00Z",
        )

        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(run_row["refresh_hz"], 90.0)
        self.assertEqual(run_row["thermal_start"], "none")
        self.assertEqual(run_row["thermal_end"], "light")
        self.assertEqual(run_row["samples"], 10)
        self.assertTrue(run_row["valid"])
        self.assertEqual(run_row["duration_ms"], 684.0)
        self.assertIsNone(run_row["ttfd_ms"])
        self.assertIsNone(run_row["hitch_ms_per_s"])
        self.assertAlmostEqual(run_row["slow_frame_ratio"], 0.2, places=3)
        self.assertAlmostEqual(run_row["mem_peak_mb"], 312.4, places=1)
        self.assertEqual(run_row["extra"]["capture_mode"], "dumpsys_fallback")
        self.assertEqual(diag_row["extra"]["capture_mode"], "dumpsys_fallback")
        self.assertEqual(run_row["segments"]["cache_rows_shown_ms"], 212)
        self.assertEqual(run_row["segments"]["network_applied_ms"], 455)
        self.assertEqual(run_row["segments"]["reading_anchor_attempt_count"], 3)
        self.assertEqual(run_row["segments"]["visible_shift_dp"], 36.0)
        self.assertEqual(run_row["segments"]["shift_count"], 2)
        self.assertEqual(diag_row["slow_frame_count"], 2)
        self.assertAlmostEqual(diag_row["worst_frame_ms"], 34.2, places=1)
        self.assertIsNone(diag_row["metal_ms"])
        self.assertEqual(diag_row["trace_sha256"], hashlib.sha256(raw_trace).hexdigest())

    def test_gfxinfo_profiledata_flags_opt_in_and_truncation_and_summary_worst_none(self) -> None:
        header = "Flags,IntendedVsync,Vsync,FrameCompleted"
        base_ns = 1_000_000_000_000
        # 3 frames: Flags=0 (8ms), Flags=1 (50ms window layout), Flags=4 (20ms surface view).
        rows = [
            f"0,{base_ns},{base_ns},{base_ns + 8_000_000}",
            f"1,{base_ns + 16_000_000},{base_ns + 16_000_000},{base_ns + 66_000_000}",
            f"4,{base_ns + 80_000_000},{base_ns + 80_000_000},{base_ns + 100_000_000}",
        ]
        gfx_only_pd = "---PROFILEDATA---\n" + header + "\n" + "\n".join(rows) + "\n---PROFILEDATA---\n"

        # Default keeps Flags=1 and Flags=4.
        parsed_default = android_perfetto.parse_dumpsys_gfxinfo_framestats(gfx_only_pd, refresh_hz=60.0)
        self.assertEqual(parsed_default["samples"], 3)
        self.assertAlmostEqual(parsed_default["worst_frame_ms"], 50.0, places=2)
        self.assertEqual(parsed_default["slow_frame_count"], 2)

        # Opt-in drops only (Flags & 1) != 0, keeping Flags=4.
        parsed_excl = android_perfetto.parse_dumpsys_gfxinfo_framestats(
            gfx_only_pd, refresh_hz=60.0, exclude_window_layout_frames=True
        )
        self.assertEqual(parsed_excl["samples"], 2)
        self.assertAlmostEqual(parsed_excl["worst_frame_ms"], 20.0, places=2)
        self.assertEqual(parsed_excl["slow_frame_count"], 1)

        # Truncated ring buffer: summary says 350 frames, PROFILEDATA only has 3 frames -> use summary + flag truncated.
        gfx_truncated = (
            "Total frames rendered: 350\n"
            "Janky frames: 28 (8.00%)\n"
            "50th percentile: 9ms\n"
            "95th percentile: 21ms\n"
            "99th percentile: 39ms\n"
            + gfx_only_pd
        )
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-trunc-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_scroll_ime",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            gfxinfo_text=gfx_truncated,
            taken_at="2026-11-28T04:20:00Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(run_row["samples"], 350)
        self.assertEqual(diag_row["slow_frame_count"], 28)
        self.assertAlmostEqual(run_row["slow_frame_ratio"], 28 / 350, places=5)
        self.assertEqual(run_row["frame_p50_ms"], 9.0)
        self.assertEqual(run_row["frame_p95_ms"], 21.0)
        self.assertEqual(run_row["frame_p99_ms"], 39.0)
        self.assertIsNone(diag_row["worst_frame_ms"])
        self.assertTrue(run_row["extra"]["gfxinfo_profiledata_truncated"])
        self.assertEqual(run_row["extra"]["gfxinfo_profiledata_frame_count"], 3)
        self.assertTrue(diag_row["extra"]["gfxinfo_profiledata_truncated"])

        # Summary-only fallback NEVER substitutes p99 for worst_frame_ms.
        gfx_summary_only = (
            "Total frames rendered: 80\n"
            "Janky frames: 4 (5.00%)\n"
            "50th percentile: 7ms\n"
            "95th percentile: 15ms\n"
            "99th percentile: 29ms\n"
        )
        summary_parsed = android_perfetto.parse_dumpsys_gfxinfo_framestats(gfx_summary_only, refresh_hz=60.0)
        self.assertEqual(summary_parsed["samples"], 80)
        self.assertEqual(summary_parsed["frame_p99_ms"], 29.0)
        self.assertIsNone(summary_parsed["worst_frame_ms"])
        self.assertFalse(summary_parsed["gfxinfo_profiledata_truncated"])

    def test_gfxinfo_virtual_display_zero_jank_uses_histogram_and_legacy_fallbacks(self) -> None:
        # Real Android 12 redroid/Wuying channel_switch capture where GpuCompleted=-1 yields
        # `Janky frames: 0 (0.00%)` despite p95=129ms at 30Hz (budget 33.33ms) and legacy=105.
        redroid_gfx = (
            "Total frames rendered: 183\n"
            "Janky frames: 0 (0.00%)\n"
            "Janky frames (legacy): 105 (57.38%)\n"
            "50th percentile: 19ms\n"
            "90th percentile: 73ms\n"
            "95th percentile: 129ms\n"
            "99th percentile: 250ms\n"
            "HISTOGRAM: 5ms=10 6ms=23 7ms=15 8ms=8 10ms=4 11ms=4 12ms=2 13ms=5 14ms=3 15ms=4 16ms=2 "
            "17ms=1 18ms=6 19ms=17 20ms=5 21ms=4 22ms=2 23ms=4 24ms=3 25ms=1 26ms=3 27ms=1 30ms=4 32ms=1 "
            "34ms=7 38ms=1 40ms=1 44ms=2 46ms=1 48ms=5 53ms=1 57ms=3 61ms=4 65ms=2 69ms=5 73ms=1 "
            "85ms=1 89ms=1 93ms=1 101ms=2 109ms=1 121ms=1 129ms=2 150ms=6 250ms=2 300ms=1 4950ms=0\n"
            "50th gpu percentile: 4950ms\n"
            "GPU HISTOGRAM: 1ms=0 25ms=0 4950ms=0\n"
        )
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-redroid-hist-01",
            commit_sha="cadafabab94a198a5b3a6bac5d2ff5365253accf",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release",
            scenario="channel_switch",
            device_id="04a70761",
            device_model="wuying android12",
            os_version="android-12",
            refresh_hz=30.0,
            gfxinfo_text=redroid_gfx,
            taken_at="2026-11-28T06:06:10Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        # At 30Hz (33.33ms budget), buckets >= 34ms sum to 51 of 183 frames (not 0 and not legacy 105).
        self.assertEqual(diag_row["slow_frame_count"], 51)
        self.assertAlmostEqual(run_row["slow_frame_ratio"], 51 / 183, places=6)
        self.assertEqual(run_row["extra"]["gfxinfo_janky_source"], "histogram_fallback")
        self.assertEqual(run_row["extra"]["gfxinfo_janky_legacy_count"], 105)
        self.assertEqual(diag_row["extra"]["gfxinfo_janky_source"], "histogram_fallback")

        # Smooth 30Hz run where every frame is 20ms (legacy counts >16.67ms, but HISTOGRAM proves 0 > 33.33ms).
        smooth_30hz_gfx = (
            "Total frames rendered: 50\n"
            "Janky frames: 0 (0.00%)\n"
            "Janky frames (legacy): 50 (100.00%)\n"
            "50th percentile: 20ms\n"
            "95th percentile: 22ms\n"
            "99th percentile: 24ms\n"
            "HISTOGRAM: 19ms=10 20ms=30 22ms=8 24ms=2\n"
        )
        smooth_parsed = android_perfetto.parse_dumpsys_gfxinfo_framestats(smooth_30hz_gfx, refresh_hz=30.0)
        self.assertEqual(smooth_parsed["slow_frame_count"], 0)
        self.assertEqual(smooth_parsed["slow_frame_ratio"], 0.0)
        self.assertIsNone(smooth_parsed.get("gfxinfo_janky_source"))

        # Without HISTOGRAM, falls back to legacy when percentiles exceed the frame budget.
        no_hist_gfx = (
            "Total frames rendered: 100\n"
            "Janky frames: 0 (0.00%)\n"
            "Janky frames (legacy): 25 (25.00%)\n"
            "50th percentile: 14ms\n"
            "95th percentile: 42ms\n"
            "99th percentile: 80ms\n"
        )
        legacy_parsed = android_perfetto.parse_dumpsys_gfxinfo_framestats(no_hist_gfx, refresh_hz=30.0)
        self.assertEqual(legacy_parsed["slow_frame_count"], 25)
        self.assertAlmostEqual(legacy_parsed["slow_frame_ratio"], 0.25, places=6)
        self.assertEqual(legacy_parsed["gfxinfo_janky_source"], "legacy_fallback")
        self.assertEqual(legacy_parsed["gfxinfo_janky_legacy_count"], 25)

    def test_perfetto_sql_csv_and_json_parsing_and_full_window_cpu(self) -> None:
        frame_csv = (
            "frame_token,dur_ms,expected_dur_ms,jank_type,is_jank\n"
            "1,7.5,11.11,None,0\n"
            "2,9.0,11.11,None,0\n"
            "3,10.2,11.11,None,0\n"
            "4,24.8,11.11,App Deadline Missed,1\n"
        )
        main_json = json.dumps(
            [
                {
                    "symbol": "ThreadReadingAnchorKeeper.apply",
                    "thread": "main",
                    "self_ms": 185.4,
                    "total_ms": 310.0,
                    "call_count": 3,
                },
                {
                    "symbol": "Choreographer#doFrame",
                    "thread": "main",
                    "self_ms": 42.1,
                    "total_ms": 420.5,
                    "call_count": 4,
                },
            ]
        )
        render_csv = (
            "symbol,thread,self_ms,total_ms,call_count\n"
            "DrawFrame,RenderThread,95.2,110.4,4\n"
        )
        recomp_csv = "recomp_count,total_ms\n14,68.2\n"
        mem_csv = "mem_peak_mb\n298.75\n"

        # 1. Without perfetto_thread_cpu: ui_thread_ms & render_thread_ms stay None (never summed from hotspots!).
        run_no_cpu, diag_no_cpu = android_perfetto.parse_android_capture(
            run_id="and-perfetto-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            duration_ms=610.0,
            perfetto_frame_timeline=frame_csv,
            perfetto_main_thread=main_json,
            perfetto_render_thread=render_csv,
            perfetto_compose_recomp=recomp_csv,
            perfetto_memory=mem_csv,
            taken_at="2026-11-28T04:21:00Z",
        )
        self.assertEqual(validate_run_row(run_no_cpu), [])
        self.assertEqual(validate_diagnose_row(diag_no_cpu), [])
        self.assertEqual(run_no_cpu["samples"], 4)
        self.assertEqual(run_no_cpu["mem_peak_mb"], 298.75)
        self.assertIsNone(diag_no_cpu["ui_thread_ms"])
        self.assertIsNone(diag_no_cpu["render_thread_ms"])
        self.assertIsNone(diag_no_cpu["window_ms"])
        self.assertEqual(diag_no_cpu["compose_recomp_count"], 14)
        self.assertEqual(diag_no_cpu["slow_frame_count"], 1)
        self.assertEqual(diag_no_cpu["top_hotspots"][0]["symbol"], "ThreadReadingAnchorKeeper.apply")
        self.assertEqual(run_no_cpu["extra"]["capture_mode"], "perfetto")

        # 2. With perfetto_thread_cpu + perfetto_trace_bounds (+ dumpsys meminfo -> capture_mode="perfetto+dumpsys").
        thread_cpu_csv = "thread_role,cpu_ms\nmain,812.45\nRenderThread,304.12\n"
        trace_bounds_csv = "window_ms\n6012.5\n"
        run_full, diag_full = android_perfetto.parse_android_capture(
            run_id="and-perfetto-02",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            duration_ms=610.0,
            perfetto_frame_timeline=frame_csv,
            perfetto_main_thread=main_json,
            perfetto_render_thread=render_csv,
            perfetto_thread_cpu=thread_cpu_csv,
            perfetto_trace_bounds=trace_bounds_csv,
            thermal_start_text="Current status: 0\n",
            taken_at="2026-11-28T04:21:00Z",
        )
        self.assertEqual(validate_run_row(run_full), [])
        self.assertEqual(validate_diagnose_row(diag_full), [])
        self.assertAlmostEqual(diag_full["ui_thread_ms"], 812.45, places=2)
        self.assertAlmostEqual(diag_full["render_thread_ms"], 304.12, places=2)
        self.assertAlmostEqual(diag_full["window_ms"], 6012.5, places=1)
        self.assertEqual(run_full["extra"]["capture_mode"], "perfetto+dumpsys")

    def test_perfetto_unknown_jank_falls_back_to_duration_over_expected(self) -> None:
        # Virtual displays (e.g. redroid/Wuying) emit jank_type="Unknown Jank" on every frame.
        # Even when an older SQL CSV set is_jank=1, the parser must evaluate dur_ms > expected_dur_ms.
        self.assertIn("'Unknown Jank'", android_perfetto.PERFETTO_FRAME_TIMELINE_SQL)
        frame_csv = (
            "frame_token,dur_ms,expected_dur_ms,jank_type,is_jank\n"
            "10,12.5,33.333333,Unknown Jank,1\n"
            "11,26.7,33.333333,Unknown Jank,1\n"
            "12,40.0,33.333333,Unknown Jank,1\n"
            "13,8.1,33.333333,Unknown Jank,1\n"
        )
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-perfetto-unknown-jank",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0-alpha5",
            app_build="13200005",
            build_type="release-profileable",
            scenario="channel_switch",
            device_id="5007597a",
            device_model="wuying android12",
            os_version="android-12",
            refresh_hz=30.0,
            duration_ms=416.7,
            perfetto_frame_timeline=frame_csv,
            taken_at="2026-11-28T09:46:00Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(diag_row["slow_frame_count"], 1)
        self.assertAlmostEqual(run_row["slow_frame_ratio"], 0.25, places=6)
        self.assertEqual(
            run_row["extra"]["perfetto_jank_source"],
            "duration_over_expected_unknown_jank_fallback",
        )

    def test_android_requires_refresh_hz_without_silent_60hz_default(self) -> None:
        with self.assertRaises(ValueError):
            android_perfetto.parse_dumpsys_gfxinfo_framestats("Total frames rendered: 10\n")

        with self.assertRaises(ValueError):
            android_perfetto.parse_android_capture(
                run_id="and-no-hz",
                commit_sha="0123456789abcdef0123456789abcdef01234567",
                app_version="1.31.0",
                app_build="13100019",
                build_type="release-profileable",
                scenario="thread_open",
                device_id="3f9a1c22",
                device_model="Redmi Note 12",
                os_version="android-14",
                taken_at="2026-11-28T04:22:00Z",
            )

    def test_zero_sample_android_capture_is_valid_schema_with_valid_false(self) -> None:
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-empty-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            taken_at="2026-11-28T04:22:00Z",
        )
        self.assertEqual(run_row["samples"], 0)
        self.assertFalse(run_row["valid"])
        self.assertIsNone(run_row["frame_p95_ms"])
        self.assertIsNone(run_row["slow_frame_ratio"])
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])

    def test_android_logcat_package_filter_and_ttid_vs_ttfd(self) -> None:
        # 1. Displayed alone populates segments.ttid_ms and compose_first_frame_ms, NEVER ttfd_ms;
        #    other packages are ignored.
        log_displayed_only = "\n".join(
            [
                "11-28 04:23:00.900 I/ActivityTaskManager: Displayed com.other.app/.Launcher: +400ms",
                "11-28 04:23:01.000 I/ActivityTaskManager: Fully drawn com.other.app/.Launcher: +900ms",
                "11-28 04:23:01.200 I/ActivityTaskManager: Displayed build.raft.app/.MainActivity for user 0: +1s245ms",
            ]
        )
        p1 = android_perfetto.parse_android_logcat(log_displayed_only)
        self.assertIsNone(p1["ttfd_ms"])
        self.assertEqual(p1["segments"]["ttid_ms"], 1245.0)
        self.assertEqual(p1["segments"]["compose_first_frame_ms"], 1245.0)

        # 2. Fully drawn for target package populates ttfd_ms.
        log_with_fd = log_displayed_only + "\n11-28 04:23:01.850 I/ActivityTaskManager: Fully drawn build.raft.app/.MainActivity: +1s850ms\n"
        p2 = android_perfetto.parse_android_logcat(log_with_fd)
        self.assertEqual(p2["ttfd_ms"], 1850.0)
        self.assertEqual(p2["segments"]["ttid_ms"], 1245.0)

        # 3. SlockPerf first_feed_render_ms populates ttfd_ms when Fully drawn is absent.
        gfx_summary = (
            "Total frames rendered: 120\n"
            "Janky frames: 6 (5.00%)\n"
            "50th percentile: 7ms\n"
            "95th percentile: 15ms\n"
            "99th percentile: 29ms\n"
        )
        logcat = (
            "11-28 04:23:01.200 I/ActivityTaskManager: Displayed build.raft.app/.MainActivity: +1s245ms\n"
            "11-28 04:23:01.210 D/SlockPerf: marker route=home phase=cold_start process_init_ms=412 auth_bootstrap_ms=180 first_feed_render_ms=1120\n"
        )
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-cold-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="cold_start",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            warm_state="cold",
            gfxinfo_text=gfx_summary,
            logcat_text=logcat,
            taken_at="2026-11-28T04:23:00Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(run_row["ttfd_ms"], 1120.0)
        self.assertEqual(run_row["segments"]["ttid_ms"], 1245.0)
        self.assertEqual(run_row["segments"]["process_init_ms"], 412)
        self.assertEqual(run_row["segments"]["compose_first_frame_ms"], 1245.0)
        self.assertEqual(run_row["segments"]["auth_bootstrap_ms"], 180)
        self.assertEqual(run_row["segments"]["first_feed_render_ms"], 1120)
        self.assertEqual(run_row["samples"], 120)
        self.assertAlmostEqual(run_row["slow_frame_ratio"], 0.05, places=4)
        self.assertIsNone(diag_row["worst_frame_ms"])

    def test_parse_dumpsys_thermalservice_whole_device_and_max_sensor_tier(self) -> None:
        # Whole-device Current status must win over early cold sensor mStatus=0.
        hal_plus_current = (
            "Current temperatures from HAL:\n"
            "  Temperature{mValue=29.0, mType=0, mName=cpu0, mStatus=0}\n"
            "  Temperature{mValue=44.5, mType=3, mName=SKIN, mStatus=3}\n"
            "Thermal Status:\n"
            "  Current status: THERMAL_STATUS_SEVERE\n"
        )
        self.assertEqual(android_perfetto.parse_dumpsys_thermalservice(hal_plus_current), "severe")

        # When Current status / Thermal status is absent, take MAX tier across all mStatus lines.
        sensors_only = (
            "Temperature{mValue=29.0, mType=0, mName=cpu0, mStatus=0}\n"
            "Temperature{mValue=36.0, mType=1, mName=gpu, mStatus=1}\n"
            "Temperature{mValue=45.0, mType=3, mName=SKIN, mStatus=THERMAL_STATUS_CRITICAL}\n"
            "Temperature{mValue=30.0, mType=2, mName=battery, mStatus=0}\n"
        )
        self.assertEqual(android_perfetto.parse_dumpsys_thermalservice(sensors_only), "critical")

    def test_android_capture_thermal_throttling_sets_valid_false(self) -> None:
        gfx_summary = (
            "Total frames rendered: 100\n"
            "Janky frames: 12 (12.00%)\n"
            "50th percentile: 9ms\n"
            "95th percentile: 22ms\n"
            "99th percentile: 40ms\n"
        )
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-hot-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            gfxinfo_text=gfx_summary,
            thermal_start_text="Thermal Status:\n  Current status: 1\n",
            thermal_end_text="Thermal Status:\n  Current status: 3\n",
            taken_at="2026-11-28T04:24:00Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(run_row["samples"], 100)
        self.assertFalse(run_row["valid"])
        self.assertFalse(diag_row["valid"])
        self.assertEqual(run_row["thermal_end"], "severe")
        self.assertEqual(run_row["extra"]["thermal_invalid_reason"], "thermal_end=severe")

        # Tier jump >= 2 (none -> moderate) and hot start (severe -> light) also mark valid=False.
        run_jump, diag_jump = android_perfetto.parse_android_capture(
            run_id="and-jump-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            gfxinfo_text=gfx_summary,
            thermal_start="none",
            thermal_end="moderate",
            taken_at="2026-11-28T04:24:10Z",
        )
        self.assertFalse(run_jump["valid"])
        self.assertFalse(diag_jump["valid"])
        self.assertIn("thermal_tier_jump=none->moderate", run_jump["extra"]["thermal_invalid_reason"])

        run_hot_start, _ = android_perfetto.parse_android_capture(
            run_id="and-hot-start-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100019",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="3f9a1c22",
            device_model="Redmi Note 12",
            os_version="android-14",
            refresh_hz=90.0,
            gfxinfo_text=gfx_summary,
            thermal_start="severe",
            thermal_end="light",
            taken_at="2026-11-28T04:24:20Z",
        )
        self.assertFalse(run_hot_start["valid"])
        self.assertEqual(run_hot_start["extra"]["thermal_invalid_reason"], "thermal_start=severe")

    def test_fixed_budget_slow_frames_perfetto_profiledata_histogram_and_omission(self) -> None:
        # 1. Exact PROFILEDATA boundary checks at 90Hz:
        #    8.333ms (<= 8.3333ms), 8.334ms (> 8.3333ms), 16.666ms (<= 16.6667ms),
        #    16.667ms (> 16.6667ms), 30.0ms (> 16.6667ms).
        base_ns = 1_000_000_000_000
        durs_ns = [8_333_000, 8_334_000, 16_666_000, 16_667_000, 30_000_000]
        pd_rows = ["Flags,IntendedVsync,Vsync,FrameCompleted"]
        for i, dur_ns in enumerate(durs_ns):
            iv = base_ns + i * 20_000_000
            pd_rows.append(f"0,{iv},{iv},{iv + dur_ns}")
        gfx_pd = "---PROFILEDATA---\n" + "\n".join(pd_rows) + "\n---PROFILEDATA---\n"
        run_pd, diag_pd = android_perfetto.parse_android_capture(
            run_id="and-fb-pd",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200010",
            build_type="release-profileable",
            scenario="thread_reply_ime_toggle",
            device_id="xiaomi-120",
            device_model="Xiaomi 14",
            os_version="android-14",
            refresh_hz=90.0,
            gfxinfo_text=gfx_pd,
            taken_at="2026-11-29T06:00:00Z",
        )
        self.assertEqual(validate_run_row(run_pd), [])
        self.assertEqual(validate_diagnose_row(diag_pd), [])
        self.assertEqual(run_pd["segments"]["slow_frames_gt_8_3ms_count"], 4)
        self.assertAlmostEqual(run_pd["segments"]["slow_frames_gt_8_3ms_ratio"], 0.8, places=6)
        self.assertEqual(run_pd["segments"]["slow_frames_gt_16_7ms_count"], 2)
        self.assertAlmostEqual(run_pd["segments"]["slow_frames_gt_16_7ms_ratio"], 0.4, places=6)
        self.assertEqual(run_pd["extra"]["fixed_budget_slow_frames_source"], "gfxinfo_profiledata")
        self.assertEqual(diag_pd["segments"]["slow_frames_gt_8_3ms_count"], 4)

        # 2. Perfetto on 15Hz virtual display (budget 66.67ms): refresh-rate-aware slow_frame_ratio is 0.0,
        #    while fixed-budget metrics still catch 12ms/18ms/25ms frames and compose_recomp propagates to segments.
        frame_csv_15hz = (
            "frame_token,dur_ms,expected_dur_ms,jank_type,is_jank\n"
            "1,6.0,66.666667,Unknown Jank,1\n"
            "2,12.0,66.666667,Unknown Jank,1\n"
            "3,18.0,66.666667,Unknown Jank,1\n"
            "4,25.0,66.666667,Unknown Jank,1\n"
        )
        recomp_csv = "recomp_count,total_ms\n590,512.4\n"
        cpu_csv = "thread_role,cpu_ms\nmain,1030.5\nRenderThread,210.25\n"
        run_15hz, diag_15hz = android_perfetto.parse_android_capture(
            run_id="and-fb-15hz",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200010",
            build_type="release-profileable",
            scenario="thread_reply_ime_toggle",
            device_id="instabox-15",
            device_model="InstaBox Android 14",
            os_version="android-14",
            refresh_hz=15.0,
            perfetto_frame_timeline=frame_csv_15hz,
            perfetto_compose_recomp=recomp_csv,
            perfetto_thread_cpu=cpu_csv,
            taken_at="2026-11-29T06:01:00Z",
        )
        self.assertEqual(validate_run_row(run_15hz), [])
        self.assertEqual(validate_diagnose_row(diag_15hz), [])
        self.assertEqual(run_15hz["slow_frame_ratio"], 0.0)
        self.assertEqual(diag_15hz["slow_frame_count"], 0)
        self.assertEqual(run_15hz["segments"]["slow_frames_gt_8_3ms_count"], 3)
        self.assertAlmostEqual(run_15hz["segments"]["slow_frames_gt_8_3ms_ratio"], 0.75, places=6)
        self.assertEqual(run_15hz["segments"]["slow_frames_gt_16_7ms_count"], 2)
        self.assertAlmostEqual(run_15hz["segments"]["slow_frames_gt_16_7ms_ratio"], 0.5, places=6)
        self.assertEqual(run_15hz["extra"]["fixed_budget_slow_frames_source"], "perfetto")
        self.assertEqual(run_15hz["segments"]["compose_recomp_count"], 590)
        self.assertAlmostEqual(run_15hz["segments"]["recompose_ms"], 512.4, places=2)
        self.assertAlmostEqual(run_15hz["segments"]["ui_thread_ms"], 1030.5, places=2)
        self.assertAlmostEqual(run_15hz["segments"]["render_thread_or_metal_ms"], 210.25, places=2)
        self.assertEqual(diag_15hz["compose_recomp_count"], 590)

        # 3. Truncated PROFILEDATA WITH HISTOGRAM uses full-window HISTOGRAM for fixed budgets.
        gfx_trunc_hist = (
            "Total frames rendered: 200\n"
            "Janky frames: 12 (6.00%)\n"
            "50th percentile: 10ms\n"
            "95th percentile: 24ms\n"
            "99th percentile: 38ms\n"
            "HISTOGRAM: 5ms=40 7ms=40 10ms=50 15ms=30 18ms=25 25ms=15\n"
            + gfx_pd
        )
        run_hist, diag_hist = android_perfetto.parse_android_capture(
            run_id="and-fb-hist",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200010",
            build_type="release-profileable",
            scenario="thread_reply_ime_toggle",
            device_id="xiaomi-120",
            device_model="Xiaomi 14",
            os_version="android-14",
            refresh_hz=120.0,
            gfxinfo_text=gfx_trunc_hist,
            taken_at="2026-11-29T06:02:00Z",
        )
        self.assertEqual(validate_run_row(run_hist), [])
        self.assertTrue(run_hist["extra"]["gfxinfo_profiledata_truncated"])
        self.assertEqual(run_hist["segments"]["slow_frames_gt_8_3ms_count"], 120)
        self.assertAlmostEqual(run_hist["segments"]["slow_frames_gt_8_3ms_ratio"], 0.6, places=6)
        self.assertEqual(run_hist["segments"]["slow_frames_gt_16_7ms_count"], 40)
        self.assertAlmostEqual(run_hist["segments"]["slow_frames_gt_16_7ms_ratio"], 0.2, places=6)
        self.assertEqual(run_hist["extra"]["fixed_budget_slow_frames_source"], "gfxinfo_histogram")
        self.assertIsNone(diag_hist["worst_frame_ms"])

        # Smooth fast HISTOGRAM observes 0 slow frames truthfully (not fabricated).
        gfx_fast_hist = (
            "Total frames rendered: 50\n"
            "Janky frames: 0 (0.00%)\n"
            "50th percentile: 5ms\n"
            "95th percentile: 7ms\n"
            "99th percentile: 7ms\n"
            "HISTOGRAM: 5ms=30 6ms=15 7ms=5\n"
        )
        run_fast, _ = android_perfetto.parse_android_capture(
            run_id="and-fb-fast",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200010",
            build_type="release-profileable",
            scenario="thread_reply_ime_toggle",
            device_id="xiaomi-120",
            device_model="Xiaomi 14",
            os_version="android-14",
            refresh_hz=120.0,
            gfxinfo_text=gfx_fast_hist,
            taken_at="2026-11-29T06:02:30Z",
        )
        self.assertEqual(run_fast["segments"]["slow_frames_gt_8_3ms_count"], 0)
        self.assertEqual(run_fast["segments"]["slow_frames_gt_8_3ms_ratio"], 0.0)
        self.assertEqual(run_fast["segments"]["slow_frames_gt_16_7ms_count"], 0)
        self.assertEqual(run_fast["segments"]["slow_frames_gt_16_7ms_ratio"], 0.0)
        self.assertEqual(run_fast["extra"]["fixed_budget_slow_frames_source"], "gfxinfo_histogram")

        # 4. Summary-only WITHOUT HISTOGRAM and truncated PROFILEDATA WITHOUT HISTOGRAM MUST OMIT all 4 keys!
        gfx_summary_no_hist = (
            "Total frames rendered: 200\n"
            "Janky frames: 12 (6.00%)\n"
            "50th percentile: 10ms\n"
            "95th percentile: 24ms\n"
            "99th percentile: 38ms\n"
        )
        for label, gfx_in in (
            ("summary", gfx_summary_no_hist),
            ("trunc_no_hist", gfx_summary_no_hist + gfx_pd),
        ):
            r_no, d_no = android_perfetto.parse_android_capture(
                run_id=f"and-fb-{label}",
                commit_sha="0123456789abcdef0123456789abcdef01234567",
                app_version="1.32.0",
                app_build="13200010",
                build_type="release-profileable",
                scenario="thread_reply_ime_toggle",
                device_id="xiaomi-120",
                device_model="Xiaomi 14",
                os_version="android-14",
                refresh_hz=120.0,
                gfxinfo_text=gfx_in,
                taken_at="2026-11-29T06:03:00Z",
            )
            self.assertEqual(validate_run_row(r_no), [])
            self.assertEqual(validate_diagnose_row(d_no), [])
            for key in FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS:
                self.assertNotIn(key, r_no["segments"], f"{label} should omit {key}")
                self.assertNotIn(key, d_no["segments"], f"{label} diag should omit {key}")
            self.assertNotIn("fixed_budget_slow_frames_source", r_no["extra"])

    def test_ime_animation_end_logcat_and_thread_reply_ime_toggle_capture(self) -> None:
        # Mix raw logcat SlockIme lines and raft-diagnostics.jsonl JSON lines.
        logcat = "\n".join(
            [
                "11-29 06:12:34.567 W/SlockIme: ime_animation_end durationMs=285 elapsedMs=1991 progressFrames=54 maxProgressImePx=1158 windowImePx=1158 timedOut=false",
                "11-29 06:12:37.123 W/SlockIme: ime_animation_end durationMs=285 elapsedMs=1110 progressFrames=35 maxProgressImePx=1158 windowImePx=0 timedOut=false",
                '{"ts":"2026-11-29T06:12:40.000Z","tag":"SlockIme","message":"ime_animation_end durationMs=285 elapsedMs=1868 progressFrames=53 maxProgressImePx=1158 windowImePx=1158 timedOut=true"}',
                '{"ts":"2026-11-29T06:12:42.500Z","tag":"SlockIme","message":"ime_animation_end durationMs=285 elapsedMs=1050 progressFrames=34 maxProgressImePx=1158 windowImePx=0 timedOut=false"}',
            ]
        )
        gfx_hist = (
            "Total frames rendered: 180\n"
            "Janky frames: 120 (66.67%)\n"
            "50th percentile: 28ms\n"
            "95th percentile: 45ms\n"
            "99th percentile: 95ms\n"
            "HISTOGRAM: 7ms=10 12ms=20 20ms=80 35ms=50 95ms=20\n"
        )
        run_row, diag_row = android_perfetto.parse_android_capture(
            run_id="and-reply-ime-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200010",
            build_type="release-profileable",
            scenario="thread_reply_ime_toggle",
            device_id="xiaomi-120",
            device_model="Xiaomi 14",
            os_version="android-14",
            refresh_hz=120.0,
            gfxinfo_text=gfx_hist,
            logcat_text=logcat,
            taken_at="2026-11-29T06:13:00Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        segs = run_row["segments"]
        # Sorted elapsedMs: [1050, 1110, 1868, 1991] -> p50 = 1489.0, max = 1991.0.
        self.assertEqual(segs["ime_animation_count"], 4)
        self.assertAlmostEqual(segs["ime_animation_elapsed_p50_ms"], 1489.0, places=2)
        self.assertAlmostEqual(segs["ime_animation_elapsed_max_ms"], 1991.0, places=2)
        self.assertGreater(segs["ime_animation_elapsed_p95_ms"], 1868.0)
        # Open median([1868, 1991]) = 1929.5; close median([1050, 1110]) = 1080.0.
        self.assertAlmostEqual(segs["ime_open_elapsed_p50_ms"], 1929.5, places=2)
        self.assertAlmostEqual(segs["ime_close_elapsed_p50_ms"], 1080.0, places=2)
        self.assertEqual(segs["ime_progress_frame_count"], 54 + 35 + 53 + 34)
        self.assertEqual(segs["ime_animation_timeout_count"], 1)
        self.assertAlmostEqual(segs["ime_settle_ms"], 1489.0, places=2)
        # Auto-populates duration_ms on thread_reply_ime_toggle when omitted.
        self.assertAlmostEqual(run_row["duration_ms"], 1489.0, places=2)
        # Fixed-budget counts from HISTOGRAM (170 > 8.3ms, 150 > 16.7ms).
        self.assertEqual(segs["slow_frames_gt_8_3ms_count"], 170)
        self.assertEqual(segs["slow_frames_gt_16_7ms_count"], 150)

        # Must NOT hijack duration_ms on unrelated scenarios (e.g. thread_open).
        run_other, _ = android_perfetto.parse_android_capture(
            run_id="and-other-ime-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200010",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="xiaomi-120",
            device_model="Xiaomi 14",
            os_version="android-14",
            refresh_hz=120.0,
            gfxinfo_text=gfx_hist,
            logcat_text=logcat,
            taken_at="2026-11-29T06:13:10Z",
        )
        self.assertIsNone(run_other["duration_ms"])
        self.assertEqual(run_other["segments"]["ime_animation_count"], 4)

    def test_nav_transition_frames_android_logcat_and_jsonl_push_isolation(self) -> None:
        logcat = "\n".join(
            [
                "12-03 22:24:57.680 W/SlockNavTransitionFrames: nav_transition_frames kind=pop outcome=completed from=compose_thread to=compose_slock_app_shell firstFrameMs=30 durationMs=340 frames=25 jankFrames=4 longestFrameMs=49 p95FrameMs=34 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3",
                '{"ts":"2026-12-03T22:25:06.290+08:00","tag":"SlockNavTransitionFrames","message":"nav_transition_frames kind=push outcome=completed from=compose_thread to=compose_thread firstFrameMs=6 durationMs=492 frames=23 jankFrames=9 longestFrameMs=116 p95FrameMs=42 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3"}',
                '{"ts":"2026-12-03T22:25:17.559+08:00","tag":"SlockNavTransitionFrames","message":"nav_transition_frames kind=push outcome=completed from=compose_thread to=compose_thread firstFrameMs=16 durationMs=547 frames=15 jankFrames=8 longestFrameMs=149 p95FrameMs=128 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3"}',
                "12-03 22:25:09.827 W/SlockNavTransitionFrames: nav_transition_frames kind=predictive_back outcome=completed from=compose_thread to=compose_thread firstFrameMs=0 durationMs=322 frames=33 jankFrames=2 longestFrameMs=49 p95FrameMs=17 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3",
                "12-03 22:25:10.000 W/SlockNavTransitionFrames: nav_transition_frames kind=pop outcome=cancelled from=compose_thread to=compose_thread firstFrameMs=-1 durationMs=40 frames=0 jankFrames=0 longestFrameMs=0 p95FrameMs=0 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3",
                '{"ts":"2026-12-03T22:25:18.000+08:00","tag":"SlockPerf","message":"open_trace_summary duration_ms=612 first_frame_ms=112 shift_count=0 shift_sum_dp=0.0"}',
            ]
        )
        gfx_hist = (
            "Total frames rendered: 100\n"
            "Janky frames: 25 (25.00%)\n"
            "50th percentile: 8ms\n"
            "95th percentile: 42ms\n"
            "99th percentile: 149ms\n"
            "HISTOGRAM: 7ms=75 12ms=10 30ms=10 149ms=5\n"
        )
        run_open, diag_open = android_perfetto.parse_android_capture(
            run_id="and-nav-open-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="xiaomi-23117rk66c",
            device_model="23117RK66C",
            os_version="android-15",
            refresh_hz=120.0,
            gfxinfo_text=gfx_hist,
            logcat_text=logcat,
            taken_at="2026-12-03T15:20:00Z",
        )
        self.assertEqual(validate_run_row(run_open), [])
        self.assertEqual(validate_diagnose_row(diag_open), [])
        # thread_open keeps open_trace_summary duration_ms (never hijacked by nav_transition_frames).
        self.assertAlmostEqual(run_open["duration_ms"], 612.0, places=2)
        segs = run_open["segments"]
        self.assertEqual(segs["nav_transition_count"], 5)
        # Sorted durations: [40, 322, 340, 492, 547] -> p50 = 340.0, p95 = 536.0, max = 547.0.
        self.assertAlmostEqual(segs["nav_transition_duration_p50_ms"], 340.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_duration_p95_ms"], 536.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_duration_max_ms"], 547.0, places=2)
        # firstFrameMs=-1 skipped; valid sorted [0, 6, 16, 30] -> p50 = 11.0, max = 30.0.
        self.assertAlmostEqual(segs["nav_transition_first_frame_p50_ms"], 11.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_first_frame_max_ms"], 30.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_longest_frame_max_ms"], 149.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_frame_p95_max_ms"], 128.0, places=2)
        self.assertEqual(segs["nav_transition_frame_count"], 25 + 23 + 15 + 33 + 0)
        self.assertEqual(segs["nav_transition_jank_frame_count"], 4 + 9 + 8 + 2 + 0)
        self.assertAlmostEqual(segs["nav_transition_jank_ratio"], round(23 / 96, 6), places=6)
        # Push-only metrics isolate the 2 push transitions (492ms, 547ms; 17 jank / 38 frames).
        self.assertEqual(segs["nav_transition_push_count"], 2)
        self.assertAlmostEqual(segs["nav_transition_push_duration_p50_ms"], 519.5, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_duration_max_ms"], 547.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_longest_frame_max_ms"], 149.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_frame_p95_max_ms"], 128.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_jank_ratio"], round(17 / 38, 6), places=6)

        # On thread_open without open_trace_summary, nav_transition_frames must NOT hijack duration_ms.
        nav_only_log = "\n".join(logcat.splitlines()[:-1])
        run_open_no_summary, _ = android_perfetto.parse_android_capture(
            run_id="and-nav-open-nosummary-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="xiaomi-23117rk66c",
            device_model="23117RK66C",
            os_version="android-15",
            refresh_hz=120.0,
            gfxinfo_text=gfx_hist,
            logcat_text=nav_only_log,
            taken_at="2026-12-03T15:20:03Z",
        )
        self.assertEqual(validate_run_row(run_open_no_summary), [])
        self.assertIsNone(run_open_no_summary["duration_ms"])

        # On channel_switch without open_trace_summary, duration_ms falls back to nav_transition_duration_p50_ms.
        run_sw, _ = android_perfetto.parse_android_capture(
            run_id="and-nav-switch-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable",
            scenario="channel_switch",
            device_id="xiaomi-23117rk66c",
            device_model="23117RK66C",
            os_version="android-15",
            refresh_hz=120.0,
            gfxinfo_text=gfx_hist,
            logcat_text=nav_only_log,
            taken_at="2026-12-03T15:20:05Z",
        )
        self.assertEqual(validate_run_row(run_sw), [])
        self.assertAlmostEqual(run_sw["duration_ms"], 340.0, places=2)

        # Isolated frames=0 transition (sentinel longestFrameMs=0 p95FrameMs=0 firstFrameMs=-1)
        # MUST omit frame-duration max/p95, first_frame, and jank_ratio keys (never fabricate 0.0).
        zero_frame_log = (
            "12-03 22:25:10.000 W/SlockNavTransitionFrames: nav_transition_frames kind=PUSH outcome=cancelled "
            "from=compose_thread to=compose_thread firstFrameMs=-1 durationMs=45 frames=0 jankFrames=0 "
            "longestFrameMs=0 p95FrameMs=0 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3\n"
        )
        parsed_zero = android_perfetto.parse_android_logcat(zero_frame_log)
        zsegs = parsed_zero["segments"]
        self.assertEqual(zsegs["nav_transition_count"], 1)
        self.assertEqual(zsegs["nav_transition_push_count"], 1)
        self.assertAlmostEqual(zsegs["nav_transition_push_duration_p50_ms"], 45.0, places=2)
        for omitted in (
            "nav_transition_first_frame_p50_ms",
            "nav_transition_first_frame_max_ms",
            "nav_transition_longest_frame_max_ms",
            "nav_transition_frame_p95_max_ms",
            "nav_transition_jank_ratio",
            "nav_transition_push_longest_frame_max_ms",
            "nav_transition_push_frame_p95_max_ms",
            "nav_transition_push_jank_ratio",
        ):
            self.assertNotIn(omitted, zsegs, f"frames=0 must omit {omitted}")

        # Substring/prose mentions must NOT hijack SlockPerf events or fabricate nav_transition_count,
        # and malformed jankFrames > frames must be clamped to frames.
        tricky_log = "\n".join(
            [
                "12-03 22:25:11.000 I/SlockPerf: operation_finish operation=dump_nav_transition_frames durationMs=12",
                "12-03 22:25:11.100 I/SlockPerf: thread_open duration_ms=500 note=nav_transition_frames_enabled",
            ]
        )
        parsed_tricky = android_perfetto.parse_android_logcat(tricky_log)
        self.assertAlmostEqual(parsed_tricky["duration_ms"], 12.0, places=2)
        for key in parsed_tricky["segments"]:
            self.assertFalse(key.startswith("nav_transition_"), f"Substring hijacked into {key}")

        clamped_log = (
            "12-03 22:25:12.000 W/SlockNavTransitionFrames: nav_transition_frames kind=PUSH outcome=completed "
            "from=a to=b firstFrameMs=4 durationMs=120 frames=5 jankFrames=12 longestFrameMs=32 p95FrameMs=20\n"
        )
        parsed_clamped = android_perfetto.parse_android_logcat(clamped_log)
        self.assertEqual(parsed_clamped["segments"]["nav_transition_jank_frame_count"], 5)
        self.assertEqual(parsed_clamped["segments"]["nav_transition_jank_ratio"], 1.0)
        self.assertEqual(parsed_clamped["segments"]["nav_transition_push_jank_ratio"], 1.0)

        # Without nav_transition_frames lines, all nav_transition_* keys are strictly omitted.
        run_empty, _ = android_perfetto.parse_android_capture(
            run_id="and-nav-empty-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable",
            scenario="thread_open",
            device_id="xiaomi-23117rk66c",
            device_model="23117RK66C",
            os_version="android-15",
            refresh_hz=120.0,
            gfxinfo_text=gfx_hist,
            logcat_text="12-03 22:25:18.000 I/SlockPerf: open_trace_summary duration_ms=180\n",
            taken_at="2026-12-03T15:20:10Z",
        )
        self.assertEqual(validate_run_row(run_empty), [])
        for key in run_empty["segments"]:
            self.assertFalse(key.startswith("nav_transition_"), f"Unexpected absent key {key}")


class TestIosXctrace(unittest.TestCase):
    def test_command_builders(self) -> None:
        rec = ios_xctrace.build_xctrace_record_command(
            "Animation Hitches",
            "/tmp/out.trace",
            device="00008030-001122334455",
            launch_app="build.raft.app",
            time_limit_s=8,
        )
        self.assertEqual(
            rec,
            [
                "xcrun",
                "xctrace",
                "record",
                "--template",
                "Animation Hitches",
                "--output",
                "/tmp/out.trace",
                "--device",
                "00008030-001122334455",
                "--time-limit",
                "8s",
                "--launch",
                "--",
                "build.raft.app",
            ],
        )
        self.assertIn("--toc", ios_xctrace.build_xctrace_toc_command("/tmp/out.trace"))
        exp = ios_xctrace.build_xctrace_export_command("/tmp/out.trace", ios_xctrace.XPATH_HITCHES)
        self.assertIn(ios_xctrace.XPATH_HITCHES, exp)

    def test_xctrace_xml_exports_and_trace_bundle_sha256(self) -> None:
        hitches_xml = """\
<trace-query-result>
  <node xpath="hitches">
    <row><frame-duration fmt="12.0 ms">12000000</frame-duration></row>
    <row><frame-duration fmt="15.0 ms">15000000</frame-duration></row>
    <row><frame-duration fmt="16.0 ms">16000000</frame-duration></row>
    <row><frame-duration fmt="48.5 ms">48500000</frame-duration><hitch-duration fmt="31.8 ms">31800000</hitch-duration></row>
    <row><frame-duration fmt="96.4 ms">96400000</frame-duration><hitch-duration fmt="79.7 ms">79700000</hitch-duration></row>
  </node>
</trace-query-result>
"""
        time_profile_xml = """\
<trace-query-result>
  <node xpath="time-profile">
    <row>
      <weight fmt="120.5 ms">120500000</weight>
      <thread id="1" fmt="Main Thread 0x101 (Raft)"/>
      <backtrace id="10">
        <frame id="100" name="ThreadReadingAnchorKeeper.apply"/>
        <frame id="101" name="ThreadMessagesList.layout"/>
      </backtrace>
    </row>
    <row>
      <weight fmt="92.0 ms">92000000</weight>
      <thread ref="1"/>
      <backtrace ref="10"/>
    </row>
    <row>
      <weight fmt="175.5 ms">175500000</weight>
      <thread ref="1"/>
      <backtrace>
        <frame id="102" name="SkikoCanvas.draw"/>
        <frame ref="100"/>
      </backtrace>
    </row>
  </node>
</trace-query-result>
"""
        thermal_xml = """\
<trace-query-result>
  <node xpath="thermal-state">
    <row><thermal-state fmt="Nominal">0</thermal-state></row>
    <row><thermal-state fmt="Fair">1</thermal-state></row>
  </node>
</trace-query-result>
"""
        metal_xml = """\
<trace-query-result>
  <node xpath="metal">
    <row><duration fmt="250.0 ms">250000000</duration></row>
    <row><duration fmt="360.0 ms">360000000</duration></row>
  </node>
</trace-query-result>
"""
        signpost_xml = """\
<trace-query-result>
  <node xpath="signposts">
    <row>
      <signpost-name>cache_rows_shown</signpost-name>
      <duration fmt="198.0 ms">198000000</duration>
    </row>
    <row>
      <signpost-name>network_applied</signpost-name>
      <duration fmt="503.0 ms">503000000</duration>
    </row>
  </node>
</trace-query-result>
"""
        app_log = (
            '{"tag":"SlockPerf","message":"open_trace_summary duration_ms=640 shift_count=1 shift_sum_dp=18.5"}\n'
            '{"tag":"SlockPerf","message":"open_trace_shift seq=1 delta_dp=18.5 cause=reading_anchor owner_attempt=2"}\n'
        )

        with tempfile.TemporaryDirectory() as tmp:
            trace_bundle = Path(tmp) / "thread_open.trace"
            (trace_bundle / "corespace").mkdir(parents=True)
            (trace_bundle / "toc.xml").write_text("<toc/>", encoding="utf-8")
            (trace_bundle / "corespace" / "run1.bin").write_bytes(b"\x01\x02\x03\x04")

            run_row, diag_row = ios_xctrace.parse_xctrace_exports(
                run_id="ios-diag-01",
                commit_sha="0123456789abcdef0123456789abcdef01234567",
                app_version="1.31.0",
                app_build="13100006",
                build_type="release-dsym",
                scenario="thread_open",
                device_id="9b20e4d1",
                device_model="iPhone 11",
                os_version="ios-17.6",
                refresh_hz=60.0,
                window_ms=5000.0,
                hitches_xml=hitches_xml,
                time_profile_xml=time_profile_xml,
                thermal_xml=thermal_xml,
                metal_xml=metal_xml,
                signpost_xml=signpost_xml,
                app_log_text=app_log,
                trace_path=trace_bundle,
                trace_link="s3://perf-traces/ios-diag-01.trace.tgz",
                taken_at="2026-11-28T04:25:00Z",
            )

        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(run_row["thermal_start"], "nominal")
        self.assertEqual(run_row["thermal_end"], "fair")
        self.assertEqual(run_row["duration_ms"], 640.0)
        self.assertAlmostEqual(run_row["hitch_ms_per_s"], 22.3, places=1)
        self.assertEqual(run_row["extra"]["capture_mode"], "xctrace")
        self.assertEqual(run_row["extra"]["time_profile_sample_count"], 3)
        self.assertEqual(run_row["segments"]["cache_rows_shown_ms"], 198.0)
        self.assertEqual(run_row["segments"]["network_applied_ms"], 503.0)
        self.assertEqual(run_row["segments"]["reading_anchor_attempt_count"], 2)
        self.assertEqual(run_row["segments"]["visible_shift_dp"], 18.5)
        self.assertEqual(run_row["segments"]["shift_count"], 1)

        self.assertIsNone(diag_row["render_thread_ms"])
        self.assertAlmostEqual(diag_row["metal_ms"], 610.0, places=1)
        self.assertAlmostEqual(diag_row["ui_thread_ms"], 388.0, places=1)
        self.assertAlmostEqual(diag_row["worst_frame_ms"], 96.4, places=1)
        self.assertEqual(diag_row["slow_frame_count"], 2)
        self.assertEqual(len(diag_row["trace_sha256"]), 64)
        top = diag_row["top_hotspots"][0]
        self.assertEqual(top["symbol"], "ThreadReadingAnchorKeeper.apply")
        self.assertEqual(top["thread"], "main")
        self.assertAlmostEqual(top["self_ms"], 212.5, places=1)
        self.assertAlmostEqual(top["total_ms"], 388.0, places=1)

    def test_ios_zero_hitch_valid_run_and_strict_sample_separation(self) -> None:
        empty_hitches = "<trace-query-result><node xpath='hitches'></node></trace-query-result>"
        time_profile_xml = (
            "<trace-query-result><node>"
            '<row><start-time>1000000000</start-time><weight fmt="10.0 ms">10000000</weight>'
            '<thread fmt="Main Thread (Raft)"/><backtrace><frame name="Foo.bar"/></backtrace></row>'
            '<row><start-time>5990000000</start-time><weight fmt="10.0 ms">10000000</weight>'
            '<thread fmt="Main Thread (Raft)"/><backtrace><frame name="Foo.bar"/></backtrace></row>'
            "</node></trace-query-result>"
        )

        # 1. Zero hitches + explicit frame_count + inferred window_ms (5000ms from XML timestamps) -> valid=True, hitch_ms_per_s=0.0!
        run_ok, diag_ok = ios_xctrace.parse_xctrace_exports(
            run_id="ios-0hitch-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100006",
            build_type="release-dsym",
            scenario="thread_scroll_ime",
            device_id="9b20e4d1",
            device_model="iPhone 11",
            os_version="ios-17.6",
            refresh_hz=60.0,
            frame_count=300,
            thermal_start="nominal",
            thermal_end="nominal",
            hitches_xml=empty_hitches,
            time_profile_xml=time_profile_xml,
            taken_at="2026-11-28T04:26:00Z",
        )
        self.assertEqual(validate_run_row(run_ok), [])
        self.assertEqual(validate_diagnose_row(diag_ok), [])
        self.assertEqual(run_ok["samples"], 300)
        self.assertTrue(run_ok["valid"])
        self.assertEqual(run_ok["hitch_ms_per_s"], 0.0)
        self.assertEqual(diag_ok["slow_frame_count"], 0)
        self.assertAlmostEqual(diag_ok["window_ms"], 5000.0, places=1)
        self.assertEqual(run_ok["extra"]["time_profile_sample_count"], 2)

        # 2. Zero hitches + app_log frame_count + NO window_ms & NO timestamps -> window_ms=None, hitch_ms_per_s=None, valid=True.
        run_no_win, diag_no_win = ios_xctrace.parse_xctrace_exports(
            run_id="ios-0hitch-nowin",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100006",
            build_type="release-dsym",
            scenario="thread_scroll_ime",
            device_id="9b20e4d1",
            device_model="iPhone 11",
            os_version="ios-17.6",
            refresh_hz=60.0,
            thermal_start="nominal",
            thermal_end="nominal",
            hitches_xml=empty_hitches,
            app_log_text="SlockPerf frame_count=240\n",
            taken_at="2026-11-28T04:26:00Z",
        )
        self.assertEqual(validate_run_row(run_no_win), [])
        self.assertEqual(validate_diagnose_row(diag_no_win), [])
        self.assertEqual(run_no_win["samples"], 240)
        self.assertTrue(run_no_win["valid"])
        self.assertIsNone(diag_no_win["window_ms"])
        self.assertIsNone(run_no_win["hitch_ms_per_s"])
        self.assertEqual(diag_no_win["slow_frame_count"], 0)

        # 3. Time Profiler + hitch-only rows WITHOUT frame_count -> samples MUST be 0 (never CPU/hitch count!).
        hitch_only_xml = (
            "<trace-query-result><node>"
            '<row><hitch-duration fmt="30.0 ms">30000000</hitch-duration></row>'
            "</node></trace-query-result>"
        )
        run_no_frames, diag_no_frames = ios_xctrace.parse_xctrace_exports(
            run_id="ios-noframes",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100006",
            build_type="release-dsym",
            scenario="thread_scroll_ime",
            device_id="9b20e4d1",
            device_model="iPhone 11",
            os_version="ios-17.6",
            refresh_hz=60.0,
            window_ms=5000.0,
            hitches_xml=hitch_only_xml,
            time_profile_xml=time_profile_xml,
            taken_at="2026-11-28T04:26:00Z",
        )
        self.assertEqual(validate_run_row(run_no_frames), [])
        self.assertEqual(validate_diagnose_row(diag_no_frames), [])
        self.assertEqual(run_no_frames["samples"], 0)
        self.assertFalse(run_no_frames["valid"])
        self.assertEqual(run_no_frames["extra"]["time_profile_sample_count"], 2)
        self.assertIsNone(run_no_frames["hitch_ms_per_s"])
        self.assertIsNone(diag_no_frames["slow_frame_count"])

    def test_ios_requires_refresh_hz_and_process_name_filter(self) -> None:
        with self.assertRaises(ValueError):
            ios_xctrace.parse_xctrace_hitches_xml("<trace-query-result/>")
        with self.assertRaises(ValueError):
            ios_xctrace.parse_xctrace_exports(
                run_id="ios-nohz",
                commit_sha="0123456789abcdef0123456789abcdef01234567",
                app_version="1.31.0",
                app_build="13100006",
                build_type="release-dsym",
                scenario="thread_open",
                device_id="9b20e4d1",
                device_model="iPhone 11",
                os_version="ios-17.6",
            )

        # Cross-process XML filtering by <process> and <thread fmt="... (OtherApp)">.
        hitches_xml = """\
<trace-query-result><node>
  <row><process fmt="Raft (421)"/><frame-duration fmt="14.0 ms">14000000</frame-duration></row>
  <row><process fmt="SpringBoard (55)"/><frame-duration fmt="95.0 ms">95000000</frame-duration><hitch-duration fmt="78.0 ms">78000000</hitch-duration></row>
  <row><process fmt="Raft (421)"/><frame-duration fmt="32.0 ms">32000000</frame-duration><hitch-duration fmt="15.3 ms">15300000</hitch-duration></row>
</node></trace-query-result>
"""
        time_profile_xml = """\
<trace-query-result><node>
  <row><weight fmt="50.0 ms">50000000</weight><thread fmt="Main Thread 0x1 (Raft)"/><backtrace><frame name="RaftWork"/></backtrace></row>
  <row><weight fmt="400.0 ms">400000000</weight><thread fmt="Main Thread 0x2 (SpringBoard)"/><backtrace><frame name="SBWork"/></backtrace></row>
</node></trace-query-result>
"""
        metal_xml = """\
<trace-query-result><node>
  <row><process fmt="Raft (421)"/><duration fmt="120.0 ms">120000000</duration></row>
  <row><process fmt="backboardd (99)"/><duration fmt="900.0 ms">900000000</duration></row>
</node></trace-query-result>
"""
        signpost_xml = """\
<trace-query-result><node>
  <row><process fmt="Raft (421)"/><signpost-name>cache_rows_shown</signpost-name><duration fmt="150.0 ms">150000000</duration></row>
  <row><process fmt="OtherApp (77)"/><signpost-name>network_applied</signpost-name><duration fmt="999.0 ms">999000000</duration></row>
</node></trace-query-result>
"""
        run_row, diag_row = ios_xctrace.parse_xctrace_exports(
            run_id="ios-proc-filter",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100006",
            build_type="release-dsym",
            scenario="thread_open",
            device_id="9b20e4d1",
            device_model="iPhone 11",
            os_version="ios-17.6",
            refresh_hz=60.0,
            window_ms=5000.0,
            process_name="raft",
            hitches_xml=hitches_xml,
            time_profile_xml=time_profile_xml,
            metal_xml=metal_xml,
            signpost_xml=signpost_xml,
            taken_at="2026-11-28T04:26:00Z",
        )
        self.assertEqual(run_row["samples"], 2)
        self.assertAlmostEqual(diag_row["worst_frame_ms"], 32.0, places=1)
        self.assertEqual(diag_row["slow_frame_count"], 1)
        self.assertAlmostEqual(diag_row["ui_thread_ms"], 50.0, places=1)
        self.assertEqual([h["symbol"] for h in diag_row["top_hotspots"]], ["RaftWork"])
        self.assertAlmostEqual(diag_row["metal_ms"], 120.0, places=1)
        self.assertEqual(run_row["segments"]["cache_rows_shown_ms"], 150.0)
        self.assertNotIn("network_applied_ms", run_row["segments"])

    def test_ios_capture_thermal_throttling_sets_valid_false(self) -> None:
        hitches_xml = (
            "<trace-query-result><node>"
            '<row><frame-duration fmt="12.0 ms">12000000</frame-duration></row>'
            '<row><frame-duration fmt="45.0 ms">45000000</frame-duration>'
            '<hitch-duration fmt="28.3 ms">28300000</hitch-duration></row>'
            "</node></trace-query-result>"
        )
        thermal_xml = (
            "<trace-query-result><node>"
            '<row><thermal-state fmt="Nominal">0</thermal-state></row>'
            '<row><thermal-state fmt="Serious">2</thermal-state></row>'
            "</node></trace-query-result>"
        )
        run_row, diag_row = ios_xctrace.parse_xctrace_exports(
            run_id="ios-hot-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.31.0",
            app_build="13100006",
            build_type="release-dsym",
            scenario="thread_scroll_ime",
            device_id="9b20e4d1",
            device_model="iPhone 11",
            os_version="ios-17.6",
            refresh_hz=60.0,
            window_ms=5000.0,
            hitches_xml=hitches_xml,
            thermal_xml=thermal_xml,
            taken_at="2026-11-28T04:26:00Z",
        )
        self.assertEqual(validate_run_row(run_row), [])
        self.assertEqual(validate_diagnose_row(diag_row), [])
        self.assertEqual(run_row["samples"], 2)
        self.assertFalse(run_row["valid"])
        self.assertFalse(diag_row["valid"])
        self.assertIsNotNone(run_row["hitch_ms_per_s"])
        self.assertEqual(run_row["extra"]["thermal_invalid_reason"], "thermal_end=serious")
        self.assertEqual(diag_row["extra"]["thermal_invalid_reason"], "thermal_end=serious")

    def test_ios_fixed_budget_slow_frames_and_hitch_only_omission(self) -> None:
        # Full frame-duration rows populate fixed-budget slow frames (>8.3ms and >16.7ms).
        frames_xml = (
            "<trace-query-result><node>"
            '<row><frame-duration fmt="7.0 ms">7000000</frame-duration></row>'
            '<row><frame-duration fmt="12.0 ms">12000000</frame-duration></row>'
            '<row><frame-duration fmt="16.0 ms">16000000</frame-duration></row>'
            '<row><frame-duration fmt="22.0 ms">22000000</frame-duration><hitch-duration fmt="5.3 ms">5300000</hitch-duration></row>'
            '<row><frame-duration fmt="48.0 ms">48000000</frame-duration><hitch-duration fmt="31.3 ms">31300000</hitch-duration></row>'
            "</node></trace-query-result>"
        )
        run_fd, diag_fd = ios_xctrace.parse_xctrace_exports(
            run_id="ios-fb-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200006",
            build_type="release-dsym",
            scenario="thread_reply_ime_toggle",
            device_id="9b20e4d1",
            device_model="iPhone 15 Pro",
            os_version="ios-18.0",
            refresh_hz=60.0,
            window_ms=5000.0,
            hitches_xml=frames_xml,
            app_log_text="SlockIme ime_animation_end durationMs=250 elapsedMs=310 progressFrames=18 windowImePx=340 timedOut=false\n",
            taken_at="2026-11-29T06:15:00Z",
        )
        self.assertEqual(validate_run_row(run_fd), [])
        self.assertEqual(validate_diagnose_row(diag_fd), [])
        self.assertEqual(run_fd["segments"]["slow_frames_gt_8_3ms_count"], 4)
        self.assertAlmostEqual(run_fd["segments"]["slow_frames_gt_8_3ms_ratio"], 0.8, places=6)
        self.assertEqual(run_fd["segments"]["slow_frames_gt_16_7ms_count"], 2)
        self.assertAlmostEqual(run_fd["segments"]["slow_frames_gt_16_7ms_ratio"], 0.4, places=6)
        self.assertEqual(run_fd["extra"]["fixed_budget_slow_frames_source"], "xctrace_frame_duration")
        self.assertAlmostEqual(run_fd["duration_ms"], 310.0, places=2)
        self.assertEqual(run_fd["segments"]["ime_animation_count"], 1)

        # Hitch-only XML without <frame-duration> MUST omit fixed-budget keys (never fabricate 0).
        hitch_only = (
            "<trace-query-result><node>"
            '<row><hitch-duration fmt="25.0 ms">25000000</hitch-duration></row>'
            "</node></trace-query-result>"
        )
        run_ho, _ = ios_xctrace.parse_xctrace_exports(
            run_id="ios-fb-hitch-only",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.32.0",
            app_build="13200006",
            build_type="release-dsym",
            scenario="thread_reply_ime_toggle",
            device_id="9b20e4d1",
            device_model="iPhone 15 Pro",
            os_version="ios-18.0",
            refresh_hz=60.0,
            window_ms=5000.0,
            frame_count=300,
            hitches_xml=hitch_only,
            taken_at="2026-11-29T06:15:30Z",
        )
        self.assertEqual(validate_run_row(run_ho), [])
        for key in FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS:
            self.assertNotIn(key, run_ho["segments"])
        self.assertNotIn("fixed_budget_slow_frames_source", run_ho["extra"])

    def test_ios_nav_transition_frames_app_log_parsing(self) -> None:
        app_log = "\n".join(
            [
                '{"tag":"SlockPerf","message":"nav_transition_frames kind=push outcome=completed from=compose_thread to=compose_thread firstFrameMs=8 durationMs=410 frames=40 jankFrames=4 longestFrameMs=42 p95FrameMs=25 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3"}',
                "SlockPerf nav_transition_frames kind=pop outcome=completed from=compose_thread to=compose_thread firstFrameMs=0 durationMs=310 frames=36 jankFrames=1 longestFrameMs=17 p95FrameMs=9 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3",
                '{"tag":"SlockPerf","message":"nav_transition_frames kind=pop outcome=cancelled from=compose_thread to=compose_thread firstFrameMs=-1 durationMs=30 frames=0 jankFrames=0 longestFrameMs=0 p95FrameMs=0 minFrameMs=8.3 vsyncMs=8.3 vsyncEndMs=8.3"}',
            ]
        )
        empty_hitches = "<trace-query-result><node xpath='hitches'></node></trace-query-result>"
        run_sw, diag_sw = ios_xctrace.parse_xctrace_exports(
            run_id="ios-nav-sw-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-dsym",
            scenario="channel_switch",
            device_id="iphone-15pro",
            device_model="iPhone 15 Pro",
            os_version="ios-18.1",
            refresh_hz=120.0,
            window_ms=4000.0,
            frame_count=76,
            hitches_xml=empty_hitches,
            app_log_text=app_log,
            taken_at="2026-12-03T15:21:00Z",
        )
        self.assertEqual(validate_run_row(run_sw), [])
        self.assertEqual(validate_diagnose_row(diag_sw), [])
        segs = run_sw["segments"]
        self.assertEqual(segs["nav_transition_count"], 3)
        # Sorted durations: [30, 310, 410] -> p50 = 310.0.
        self.assertAlmostEqual(segs["nav_transition_duration_p50_ms"], 310.0, places=2)
        self.assertAlmostEqual(run_sw["duration_ms"], 310.0, places=2)
        # firstFrameMs=-1 skipped; valid [0, 8] -> p50 = 4.0, max = 8.0.
        self.assertAlmostEqual(segs["nav_transition_first_frame_p50_ms"], 4.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_first_frame_max_ms"], 8.0, places=2)
        self.assertEqual(segs["nav_transition_push_count"], 1)
        self.assertAlmostEqual(segs["nav_transition_push_duration_p50_ms"], 410.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_longest_frame_max_ms"], 42.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_frame_p95_max_ms"], 25.0, places=2)
        self.assertAlmostEqual(segs["nav_transition_push_jank_ratio"], 0.1, places=6)

        # Must NOT hijack duration_ms on thread_open when open_trace_summary is absent.
        run_open, _ = ios_xctrace.parse_xctrace_exports(
            run_id="ios-nav-open-01",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-dsym",
            scenario="thread_open",
            device_id="iphone-15pro",
            device_model="iPhone 15 Pro",
            os_version="ios-18.1",
            refresh_hz=120.0,
            window_ms=4000.0,
            frame_count=76,
            hitches_xml=empty_hitches,
            app_log_text=app_log,
            taken_at="2026-12-03T15:21:05Z",
        )
        self.assertEqual(validate_run_row(run_open), [])
        self.assertIsNone(run_open["duration_ms"])
        self.assertEqual(run_open["segments"]["nav_transition_push_count"], 1)

        # Isolated frames=0 on iOS omits frame-duration max/p95, first_frame, and jank_ratio keys,
        # and substring mention does not hijack unrelated events.
        ios_zero_and_prose = (
            '{"tag":"SlockPerf","message":"nav_transition_frames kind=PUSH outcome=interrupted from=a to=b firstFrameMs=-1 durationMs=50 frames=0 jankFrames=0 longestFrameMs=0 p95FrameMs=0"}\n'
            '{"tag":"SlockPerf","message":"thread_open duration_ms=250 note=nav_transition_frames_enabled"}\n'
        )
        ios_parsed = ios_xctrace.parse_ios_signpost_or_log_markers(app_log_text=ios_zero_and_prose)
        self.assertAlmostEqual(ios_parsed["duration_ms"], 250.0, places=2)
        self.assertEqual(ios_parsed["segments"]["nav_transition_push_count"], 1)
        for omitted in (
            "nav_transition_first_frame_p50_ms",
            "nav_transition_longest_frame_max_ms",
            "nav_transition_frame_p95_max_ms",
            "nav_transition_jank_ratio",
            "nav_transition_push_longest_frame_max_ms",
            "nav_transition_push_frame_p95_max_ms",
            "nav_transition_push_jank_ratio",
        ):
            self.assertNotIn(omitted, ios_parsed["segments"])


class TestAbVerdictAndCalibration(unittest.TestCase):
    def _build_pairs(
        self,
        base_vals: list[float],
        head_vals: list[float],
        **kwargs,
    ) -> list[dict]:
        rows = []
        for idx, (b, h) in enumerate(zip(base_vals, head_vals), start=1):
            rows.append(_make_ab_row(arm="base", iteration=idx, duration_ms=b, **kwargs))
            rows.append(_make_ab_row(arm="head", iteration=idx, duration_ms=h, **kwargs))
        return rows

    def test_improved_and_deterministic(self) -> None:
        rows = self._build_pairs(
            [682, 686, 680, 684, 679, 685, 681, 683],
            [560, 564, 558, 562, 557, 563, 559, 561],
        )
        r1 = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        r2 = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(r1, r2)
        self.assertEqual(r1["verdict"], "improved")
        self.assertEqual(r1["p_value_method"], "exact_paired_sign_flip")
        self.assertLessEqual(r1["p_value"], 0.05)
        self.assertLess(r1["paired_median_delta"], -100.0)
        self.assertEqual(r1["thermal_unverified_count"], 0)
        self.assertEqual(r1["thermal_unverified_runs"], [])

    def test_default_min_pairs_six_and_no_unpaired_fallback(self) -> None:
        five_pairs = self._build_pairs(
            [680, 685, 682, 678, 684],
            [520, 525, 522, 518, 524],
        )
        # Default min_pairs=6 rejects 5 pairs as insufficient_samples.
        res_default = ab_verdict.evaluate_ab(five_pairs, primary_metric="duration_ms")
        self.assertEqual(res_default["verdict"], "insufficient_samples")
        self.assertEqual(res_default["min_pairs"], 6)
        self.assertEqual(res_default["paired_count"], 5)

        # Even with explicit min_pairs=5, NEVER falls back to unpaired two-sample permutation:
        # exact_paired_sign_flip yields p = 2 / 32 = 0.0625 > 0.05 -> noisy, not improved!
        res_five = ab_verdict.evaluate_ab(five_pairs, primary_metric="duration_ms", min_pairs=5)
        self.assertEqual(res_five["p_value_method"], "exact_paired_sign_flip")
        self.assertAlmostEqual(res_five["p_value"], 0.0625, places=6)
        self.assertEqual(res_five["verdict"], "noisy")

        # 6 pairs reaches exact paired sign-flip p = 2 / 64 = 0.03125 <= 0.05 -> improved!
        six_pairs = self._build_pairs(
            [680, 685, 682, 678, 684, 681],
            [520, 525, 522, 518, 524, 521],
        )
        res_six = ab_verdict.evaluate_ab(six_pairs, primary_metric="duration_ms")
        self.assertEqual(res_six["verdict"], "improved")
        self.assertEqual(res_six["p_value_method"], "exact_paired_sign_flip")
        self.assertAlmostEqual(res_six["p_value"], 0.03125, places=6)

    def test_paired_median_delta_drives_decision_effect_size(self) -> None:
        # Construct pairs where head_med - base_med has opposite sign to paired_median_delta:
        # base = [100, 100, 100, 1000, 1000, 1000] (med=550)
        # head = [120, 120, 120, 1020, 1020, 1020] -> both +20; instead make step shift:
        # base = [200, 200, 200, 1000, 1000, 1000] -> med = 600
        # head = [1050, 100, 100, 900, 900, 900] -> sorted: [100, 100, 900, 900, 900, 1050], med = 900
        # median_delta = +300, whereas deltas = [+850, -100, -100, -100, -100, -100] -> paired_median_delta = -100!
        # Even cleaner: all 6 deltas negative while median_delta != paired_median_delta:
        # base = [600, 600, 600, 700, 700, 700] (med=650, MAD=50)
        # head = [520, 520, 520, 480, 480, 480] (med=500, MAD=20)
        # median_delta = 500 - 650 = -150; deltas = [-80, -80, -80, -220, -220, -220] -> paired_median_delta = -150.
        # Now asymmetric:
        # base = [600, 601, 602, 650, 651, 652] (med=626)
        # head = [400, 401, 402, 620, 621, 622] (med=511 -> median_delta=-115)
        # deltas = [-200, -200, -200, -30, -30, -30] -> paired_median_delta = -115.
        # Make 4 small negative deltas (-30) and 2 huge negative deltas (-300):
        # base = [600, 600, 600, 600, 600, 600] (med=600) -> wait, base=[500, 500, 600, 600, 600, 600] (med=600)
        # head = [200, 200, 570, 570, 570, 570] (med=570 -> median_delta=-30, paired_median_delta=-30).
        # To make median_delta != paired_median_delta:
        # base = [500, 500, 500, 620, 620, 620] (med = 560, MAD = 60)
        # head = [460, 460, 460, 470, 470, 470] (med = 465, MAD = 5)
        # median_delta = 465 - 560 = -95.0
        # deltas = [-40, -40, -40, -150, -150, -150] -> paired_median_delta = -95.0.
        # Make 4 pairs with delta=-140 and 2 pairs with delta=-10:
        # base = [500, 500, 550, 550, 550, 550] -> med = 550
        # head = [490, 490, 410, 410, 410, 410] -> sorted: [410, 410, 410, 410, 490, 490], med = 410 -> median_delta = -140, deltas = [-10, -10, -140, -140, -140, -140] -> paired_med = -140.
        # Make base = [500, 510, 520, 600, 610, 620] (med=560)
        # head = [400, 410, 420, 590, 500, 510] -> deltas = [-100, -100, -100, -10, -110, -110]
        # sorted head = [400, 410, 420, 500, 510, 590] -> head_med = 460 -> median_delta = -100.
        # Shift head[3] to 595, head[0..2] to [490, 500, 510], head[4..5] to [500, 510]:
        # Let's compute directly:
        base = [500.0, 500.0, 600.0, 600.0, 700.0, 700.0]  # med = 600.0
        head = [490.0, 490.0, 490.0, 490.0, 690.0, 690.0]  # sorted med = 490.0 -> median_delta = -110.0
        # deltas = [-10, -10, -110, -110, -10, -10] -> sorted: [-110, -110, -10, -10, -10, -10] -> paired_median_delta = -10.0!
        rows = self._build_pairs(base, head)
        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms", max_noise_ratio=0.5)
        self.assertEqual(res["median_delta"], -110.0)
        self.assertEqual(res["paired_median_delta"], -10.0)
        self.assertAlmostEqual(res["relative_delta_pct"], -10.0 / 600.0 * 100.0, places=3)
        # Since |paired_median_delta| = 10.0 <= practical_floor (30.0), verdict is neutral (NOT improved as -110 would claim!).
        self.assertEqual(res["verdict"], "neutral")

    def test_regressed(self) -> None:
        rows = self._build_pairs(
            [610, 615, 608, 612, 614, 611],
            [740, 745, 738, 742, 744, 741],
        )
        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(res["verdict"], "regressed")
        self.assertGreater(res["paired_median_delta"], 100.0)

    def test_neutral(self) -> None:
        rows = self._build_pairs(
            [680, 684, 678, 682, 685, 681],
            [683, 681, 682, 679, 686, 684],
        )
        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(res["verdict"], "neutral")

    def test_noisy_high_variance(self) -> None:
        rows = self._build_pairs(
            [420, 910, 510, 960, 480, 880],
            [450, 940, 490, 990, 460, 920],
        )
        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(res["verdict"], "noisy")

    def test_cross_cohort_and_session_and_duplicate_and_run_kind_and_arm_gates(self) -> None:
        # 1. Cross-cohort rejected.
        cross = [
            _make_ab_row(arm="base", iteration=1, duration_ms=680, device_id="dev-A"),
            _make_ab_row(arm="head", iteration=1, duration_ms=520, device_id="dev-B"),
        ]
        self.assertEqual(ab_verdict.evaluate_ab(cross)["verdict"], "invalid_cohort")

        # 2. Missing ab_session_id rejected.
        missing_sess = self._build_pairs([680] * 6, [560] * 6)
        missing_sess[0]["ab_session_id"] = None
        res_ms = ab_verdict.evaluate_ab(missing_sess)
        self.assertEqual(res_ms["verdict"], "invalid_cohort")
        self.assertTrue(any("ab_session_id" in r for r in res_ms["reasons"]))

        # 3. Multiple ab_session_id values rejected.
        multi_sess = self._build_pairs([680] * 6, [560] * 6)
        multi_sess[-1]["ab_session_id"] = "ab-other-session"
        res_multi = ab_verdict.evaluate_ab(multi_sess)
        self.assertEqual(res_multi["verdict"], "invalid_cohort")
        self.assertTrue(any("ab_session_id mismatch" in r for r in res_multi["reasons"]))

        # 4. Duplicate (ab_arm, iteration) across valid rows AND across valid+invalid rows rejected.
        dup_valid = self._build_pairs([680] * 6, [560] * 6)
        dup_valid.append(_make_ab_row(arm="base", iteration=2, duration_ms=690))
        res_dup = ab_verdict.evaluate_ab(dup_valid)
        self.assertEqual(res_dup["verdict"], "invalid_cohort")
        self.assertTrue(any("base#2" in r for r in res_dup["reasons"]))

        dup_mixed = self._build_pairs([680] * 6, [560] * 6)
        dup_mixed.append(_make_ab_row(arm="head", iteration=3, duration_ms=560, valid=False, samples=0))
        res_dup_mixed = ab_verdict.evaluate_ab(dup_mixed)
        self.assertEqual(res_dup_mixed["verdict"], "invalid_cohort")
        self.assertTrue(any("head#3" in r for r in res_dup_mixed["reasons"]))

        # 5. Non-'ab' run_kind rejected.
        bad_rk = self._build_pairs([680] * 6, [560] * 6)
        bad_rk[0]["run_kind"] = "baseline"
        res_rk = ab_verdict.evaluate_ab(bad_rk)
        self.assertEqual(res_rk["verdict"], "invalid_cohort")
        self.assertTrue(any("run_kind" in r for r in res_rk["reasons"]))

        # 6. calibration_injected_ms > 0 rejected in evaluate_ab.
        bad_cal = self._build_pairs([680] * 6, [560] * 6)
        bad_cal[1]["calibration_injected_ms"] = 200.0
        res_cal = ab_verdict.evaluate_ab(bad_cal)
        self.assertEqual(res_cal["verdict"], "invalid_cohort")
        self.assertTrue(any("calibration_injected_ms" in r for r in res_cal["reasons"]))

        # 7. Unrecognized ab_arm (e.g. "pr") never silently skipped -> invalid_cohort with count & values.
        bad_arm = self._build_pairs([680] * 6, [560] * 6)
        extra_pr = _make_ab_row(arm="head", iteration=7, duration_ms=550)
        extra_pr["ab_arm"] = "pr"
        bad_arm.append(extra_pr)
        res_arm = ab_verdict.evaluate_ab(bad_arm)
        self.assertEqual(res_arm["verdict"], "invalid_cohort")
        self.assertEqual(res_arm["unrecognized_arm_count"], 1)
        self.assertEqual(res_arm["unrecognized_arms"], ["pr"])
        self.assertTrue(any("unrecognized ab_arm" in r and "pr" in r for r in res_arm["reasons"]))

    def test_thermal_classification_prefix_start_end_and_unverified_reporting(self) -> None:
        # Prefix stripping & both start and end checks.
        self.assertEqual(
            ab_verdict.is_thermal_throttled("THERMAL_STATUS_NONE", "THERMAL_STATUS_SEVERE"),
            (True, "thermal_end=severe"),
        )
        self.assertEqual(
            ab_verdict.is_thermal_throttled("severe", "light"),
            (True, "thermal_start=severe"),
        )
        self.assertEqual(
            ab_verdict.is_thermal_throttled("THERMAL_STATUS_CRITICAL", "light"),
            (True, "thermal_start=critical"),
        )
        throttled_jump, jump_reason = ab_verdict.is_thermal_throttled(
            "THERMAL_STATUS_NONE", "THERMAL_STATUS_MODERATE"
        )
        self.assertTrue(throttled_jump)
        self.assertIn("none->moderate", jump_reason or "")

        # classify_thermal_status tri-state checks.
        self.assertEqual(classify_thermal_status("none", "light"), ("ok", None))
        self.assertEqual(classify_thermal_status("nominal", "fair"), ("ok", None))
        self.assertEqual(classify_thermal_status(None, "THERMAL_STATUS_SEVERE"), ("throttled", "thermal_end=severe"))
        self.assertEqual(classify_thermal_status("severe", None), ("throttled", "thermal_start=severe"))
        st_missing, r_missing = classify_thermal_status(None, "light")
        self.assertEqual(st_missing, "unverified")
        self.assertIn("thermal_start=missing", r_missing or "")
        st_unknown, r_unknown = classify_thermal_status("none", "toasty")
        self.assertEqual(st_unknown, "unverified")
        self.assertIn("thermal_end=unknown", r_unknown or "")

        # evaluate_ab exposes thermal_unverified_count + warning in reasons.
        rows = self._build_pairs(
            [680, 684, 679, 682, 685, 681],
            [560, 564, 559, 562, 565, 561],
            thermal_start=None,
            thermal_end=None,
        )
        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(res["verdict"], "improved")
        self.assertEqual(res["thermal_unverified_count"], 12)
        self.assertEqual(len(res["thermal_unverified_runs"]), 12)
        self.assertTrue(any("unverified thermal" in r.lower() for r in res["reasons"]))

    def test_thermal_throttling_filtered_and_flagged(self) -> None:
        rows = self._build_pairs(
            [680, 684, 679, 682, 685, 681],
            [560, 564, 559, 562, 565, 561],
        )
        rows.append(_make_ab_row(arm="base", iteration=7, duration_ms=680, thermal_start="none", thermal_end="light"))
        rows.append(_make_ab_row(arm="head", iteration=7, duration_ms=1400, thermal_start="light", thermal_end="severe"))
        rows.append(_make_ab_row(arm="base", iteration=8, duration_ms=680, thermal_start="none", thermal_end="moderate"))
        rows.append(_make_ab_row(arm="head", iteration=8, duration_ms=560, thermal_start="none", thermal_end="light"))
        rows.append(_make_ab_row(arm="base", iteration=9, duration_ms=680, thermal_start="severe", thermal_end="light"))
        rows.append(_make_ab_row(arm="head", iteration=9, duration_ms=560, thermal_start="none", thermal_end="light"))

        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(res["verdict"], "improved")
        self.assertEqual(res["paired_count"], 6)
        self.assertEqual(res["thermal_excluded_count"], 3)
        self.assertEqual(len(res["thermal_flags"]), 3)
        self.assertTrue(any("thermally throttled" in r for r in res["reasons"]))

    def test_insufficient_samples_after_thermal_and_invalid_filter(self) -> None:
        rows = self._build_pairs([680, 684, 679], [560, 564, 559])
        rows.append(_make_ab_row(arm="base", iteration=4, duration_ms=680, samples=0, valid=False))
        rows.append(_make_ab_row(arm="head", iteration=4, duration_ms=560))
        res = ab_verdict.evaluate_ab(rows, primary_metric="duration_ms")
        self.assertEqual(res["verdict"], "insufficient_samples")
        self.assertEqual(res["paired_count"], 3)
        self.assertEqual(res["invalid_excluded_count"], 1)

    def test_calibration_metadata_gate_duplicates_and_modes(self) -> None:
        # 1. Passing ordinary baseline/ab datasets MUST fail with invalid_cohort.
        ordinary_base = [_make_ab_row(arm="base", iteration=i, duration_ms=680.0, run_kind="baseline") for i in range(1, 7)]
        ordinary_ab = [_make_ab_row(arm="head", iteration=i, duration_ms=880.0, run_kind="ab") for i in range(1, 7)]
        res_bad_kind = ab_verdict.evaluate_calibration(ordinary_base, ordinary_ab, injected_ms=200.0)
        self.assertFalse(res_bad_kind["passed"])
        self.assertEqual(res_bad_kind["verdict"], "invalid_cohort")

        # 2. Valid latency_ms calibration (thread_open -> duration_ms) pass & fail.
        base_rows = [
            _make_ab_row(arm="base", iteration=i, duration_ms=v, run_kind="calibration")
            for i, v in enumerate([680, 684, 679, 682, 685, 681], start=1)
        ]
        good_injected = [
            _make_ab_row(arm="head", iteration=i, duration_ms=v, run_kind="calibration", calibration_injected_ms=200.0)
            for i, v in enumerate([878, 886, 881, 880, 884, 882], start=1)
        ]
        cal_ok = ab_verdict.evaluate_calibration(base_rows, good_injected, injected_ms=200.0)
        self.assertTrue(cal_ok["passed"])
        self.assertEqual(cal_ok["verdict"], "pass")
        self.assertEqual(cal_ok["calibration_mode"], "latency_ms")
        self.assertEqual(cal_ok["primary_metric"], "duration_ms")
        self.assertEqual(cal_ok["p_value_method"], "exact_paired_sign_flip")
        self.assertGreaterEqual(cal_ok["observed_delta_ms"], 150.0)
        self.assertLessEqual(cal_ok["observed_delta_ms"], 250.0)

        # Mismatched calibration_injected_ms in latency_ms mode -> invalid_cohort.
        wrong_inj_meta = copy.deepcopy(good_injected)
        wrong_inj_meta[0]["calibration_injected_ms"] = 100.0
        res_mismatch = ab_verdict.evaluate_calibration(base_rows, wrong_inj_meta, injected_ms=200.0)
        self.assertFalse(res_mismatch["passed"])
        self.assertEqual(res_mismatch["verdict"], "invalid_cohort")

        # Non-zero calibration_injected_ms in base_rows -> invalid_cohort.
        bad_base_meta = copy.deepcopy(base_rows)
        bad_base_meta[0]["calibration_injected_ms"] = 50.0
        res_bad_base = ab_verdict.evaluate_calibration(bad_base_meta, good_injected, injected_ms=200.0)
        self.assertFalse(res_bad_base["passed"])
        self.assertEqual(res_bad_base["verdict"], "invalid_cohort")

        # Duplicate iteration inside base_rows or injected_rows -> invalid_cohort.
        dup_base = base_rows + [_make_ab_row(arm="base", iteration=1, duration_ms=680, run_kind="calibration")]
        res_dup_cal = ab_verdict.evaluate_calibration(dup_base, good_injected, injected_ms=200.0)
        self.assertFalse(res_dup_cal["passed"])
        self.assertEqual(res_dup_cal["verdict"], "invalid_cohort")
        self.assertTrue(any("duplicate iteration in base_rows" in r for r in res_dup_cal["reasons"]))

        dup_inj = good_injected + [
            _make_ab_row(arm="head", iteration=2, duration_ms=880, run_kind="calibration", calibration_injected_ms=200.0)
        ]
        res_dup_inj = ab_verdict.evaluate_calibration(base_rows, dup_inj, injected_ms=200.0)
        self.assertFalse(res_dup_inj["passed"])
        self.assertEqual(res_dup_inj["verdict"], "invalid_cohort")
        self.assertTrue(any("duplicate iteration in injected_rows" in r for r in res_dup_inj["reasons"]))

        # cold_start auto-selects latency_ms mode and ttfd_ms metric when primary_metric is omitted.
        cs_base = [
            _make_ab_row(scenario="cold_start", iteration=i, duration_ms=None, ttfd_ms=1100.0 + i, run_kind="calibration")
            for i in range(1, 7)
        ]
        cs_inj = [
            _make_ab_row(
                scenario="cold_start",
                iteration=i,
                duration_ms=None,
                ttfd_ms=1300.0 + i,
                run_kind="calibration",
                calibration_injected_ms=200.0,
            )
            for i in range(1, 7)
        ]
        cal_cs = ab_verdict.evaluate_calibration(cs_base, cs_inj, injected_ms=200.0)
        self.assertTrue(cal_cs["passed"])
        self.assertEqual(cal_cs["calibration_mode"], "latency_ms")
        self.assertEqual(cal_cs["primary_metric"], "ttfd_ms")

        # Under-detected stall (+95ms vs 200ms) -> fail.
        bad_injected = [
            _make_ab_row(arm="head", iteration=i, duration_ms=v, run_kind="calibration", calibration_injected_ms=200.0)
            for i, v in enumerate([775, 779, 774, 777, 780, 776], start=1)
        ]
        cal_fail = ab_verdict.evaluate_calibration(base_rows, bad_injected, injected_ms=200.0)
        self.assertFalse(cal_fail["passed"])
        self.assertEqual(cal_fail["verdict"], "fail")

        # Unverified thermal telemetry in calibration is explicitly reported.
        unver_base = [
            _make_ab_row(arm="base", iteration=i, duration_ms=680 + i, run_kind="calibration", thermal_start=None, thermal_end=None)
            for i in range(1, 7)
        ]
        unver_inj = [
            _make_ab_row(arm="head", iteration=i, duration_ms=880 + i, run_kind="calibration", calibration_injected_ms=200.0, thermal_start=None, thermal_end=None)
            for i in range(1, 7)
        ]
        cal_unver = ab_verdict.evaluate_calibration(unver_base, unver_inj, injected_ms=200.0)
        self.assertTrue(cal_unver["passed"])
        self.assertEqual(cal_unver["thermal_unverified_count"], 12)
        self.assertTrue(any("unverified thermal" in r.lower() for r in cal_unver["reasons"]))

        # 3. slow_frames mode on thread_scroll_ime Android (slow_frame_ratio).
        and_scroll_base = [
            _make_ab_row(
                scenario="thread_scroll_ime",
                iteration=i,
                samples=400,
                slow_frame_ratio=0.02 + i * 0.0005,
                run_kind="calibration",
            )
            for i in range(1, 7)
        ]
        and_scroll_inj = [
            _make_ab_row(
                scenario="thread_scroll_ime",
                iteration=i,
                samples=400,
                slow_frame_ratio=0.07 + i * 0.0005,
                run_kind="calibration",
                calibration_injected_ms=40.0,
            )
            for i in range(1, 7)
        ]
        cal_and_sf = ab_verdict.evaluate_calibration(
            and_scroll_base, and_scroll_inj, injected_slow_frames=20
        )
        self.assertTrue(cal_and_sf["passed"])
        self.assertEqual(cal_and_sf["calibration_mode"], "slow_frames")
        self.assertEqual(cal_and_sf["primary_metric"], "slow_frame_ratio")
        self.assertAlmostEqual(cal_and_sf["expected_delta"], 0.05, places=4)
        self.assertAlmostEqual(cal_and_sf["observed_delta"], 0.05, places=4)

        # 4. slow_frames mode on thread_scroll_ime iOS (hitch_ms_per_s via injected_slow_frames & via expected_delta).
        ios_scroll_base = [
            _make_ab_row(
                project="raft-ios",
                scenario="thread_scroll_ime",
                iteration=i,
                samples=300,
                thermal_start="nominal",
                thermal_end="fair",
                hitch_ms_per_s=2.0 + i * 0.1,
                run_kind="calibration",
            )
            for i in range(1, 7)
        ]
        ios_scroll_inj = [
            _make_ab_row(
                project="raft-ios",
                scenario="thread_scroll_ime",
                iteration=i,
                samples=300,
                thermal_start="nominal",
                thermal_end="fair",
                hitch_ms_per_s=42.0 + i * 0.1,
                run_kind="calibration",
                calibration_injected_ms=40.0,
            )
            for i in range(1, 7)
        ]
        # 5 frames * 40ms / 5.0s = 40.0 ms/s expected delta.
        cal_ios_sf = ab_verdict.evaluate_calibration(
            ios_scroll_base,
            ios_scroll_inj,
            injected_ms=40.0,
            injected_slow_frames=5,
            window_ms=5000.0,
        )
        self.assertTrue(cal_ios_sf["passed"])
        self.assertEqual(cal_ios_sf["calibration_mode"], "slow_frames")
        self.assertEqual(cal_ios_sf["primary_metric"], "hitch_ms_per_s")
        self.assertAlmostEqual(cal_ios_sf["expected_delta"], 40.0, places=3)
        self.assertAlmostEqual(cal_ios_sf["observed_delta"], 40.0, places=3)

        # Explicit expected_delta override works too.
        cal_ios_exp = ab_verdict.evaluate_calibration(
            ios_scroll_base, ios_scroll_inj, expected_delta=40.0
        )
        self.assertTrue(cal_ios_exp["passed"])

        # 5. Paired median delta is used in evaluate_calibration when paired.
        cal_base_asym = [
            _make_ab_row(iteration=i, duration_ms=v, run_kind="calibration")
            for i, v in enumerate([500.0, 500.0, 600.0, 600.0, 700.0, 700.0], start=1)
        ]
        # deltas = [200, 200, 200, 200, 200, 200] -> paired_median_delta = 200.0; make 2 outliers in head:
        # Actually make base=[500, 500, 600, 600, 700, 700] (med=600)
        # head=[700, 700, 800, 800, 720, 720] -> sorted head=[700,700,720,720,800,800] (med=720 -> median_delta=120)
        # deltas = [200, 200, 200, 200, 20, 20] -> paired_median_delta = 200.0 -> PASSES because paired median is 200ms!
        cal_inj_asym = [
            _make_ab_row(iteration=i, duration_ms=v, run_kind="calibration", calibration_injected_ms=200.0)
            for i, v in enumerate([700.0, 700.0, 800.0, 800.0, 720.0, 720.0], start=1)
        ]
        cal_asym = ab_verdict.evaluate_calibration(cal_base_asym, cal_inj_asym, injected_ms=200.0)
        self.assertEqual(cal_asym["median_delta"], 120.0)
        self.assertEqual(cal_asym["paired_median_delta"], 200.0)
        self.assertEqual(cal_asym["observed_delta_ms"], 200.0)
        self.assertTrue(cal_asym["passed"])

    def test_segment_metrics_and_fixed_budget_ab_verdict_and_calibration(self) -> None:
        # 15Hz virtual display A/B on thread_reply_ime_toggle: refresh-rate-aware slow_frame_ratio is
        # 0.0 on BOTH arms (blind spot!), while fixed-budget ratios & ime_animation_elapsed_p50_ms catch the fix.
        rows = []
        for idx in range(1, 7):
            rows.append(
                _make_ab_row(
                    arm="base",
                    iteration=idx,
                    scenario="thread_reply_ime_toggle",
                    refresh_hz=15.0,
                    samples=200,
                    slow_frame_ratio=0.0,
                    duration_ms=1900.0 + idx * 5,
                    segments={
                        "frame_count": 200,
                        "slow_frames_gt_8_3ms_count": 150,
                        "slow_frames_gt_8_3ms_ratio": 0.75 + idx * 0.002,
                        "slow_frames_gt_16_7ms_count": 100,
                        "slow_frames_gt_16_7ms_ratio": 0.50 + idx * 0.002,
                        "compose_recomp_count": 590 + idx,
                        "ime_animation_elapsed_p50_ms": 1900.0 + idx * 5,
                    },
                )
            )
            rows.append(
                _make_ab_row(
                    arm="head",
                    iteration=idx,
                    scenario="thread_reply_ime_toggle",
                    refresh_hz=15.0,
                    samples=200,
                    slow_frame_ratio=0.0,
                    duration_ms=340.0 + idx * 5,
                    segments={
                        "frame_count": 200,
                        "slow_frames_gt_8_3ms_count": 16,
                        "slow_frames_gt_8_3ms_ratio": 0.08 + idx * 0.002,
                        "slow_frames_gt_16_7ms_count": 4,
                        "slow_frames_gt_16_7ms_ratio": 0.02 + idx * 0.002,
                        "compose_recomp_count": 12 + idx,
                        "ime_animation_elapsed_p50_ms": 340.0 + idx * 5,
                    },
                )
            )

        res_sfr = ab_verdict.evaluate_ab(rows, primary_metric="slow_frame_ratio")
        self.assertEqual(res_sfr["verdict"], "neutral")

        for metric_name, expected_delta_max in (
            ("segments.slow_frames_gt_8_3ms_ratio", -0.60),
            ("slow_frames_gt_8_3ms_ratio", -0.60),
            ("segments.slow_frames_gt_16_7ms_ratio", -0.40),
            ("segments.compose_recomp_count", -500.0),
            ("segments.ime_animation_elapsed_p50_ms", -1500.0),
        ):
            res = ab_verdict.evaluate_ab(rows, primary_metric=metric_name)
            self.assertEqual(res["verdict"], "improved", f"failed for {metric_name}: {res}")
            self.assertEqual(res["primary_metric"], metric_name)
            self.assertLess(res["paired_median_delta"], expected_delta_max)

        # Missing segment key across rows yields insufficient_samples (never 0).
        res_missing = ab_verdict.evaluate_ab(rows, primary_metric="segments.nonexistent_ms")
        self.assertEqual(res_missing["verdict"], "insufficient_samples")
        self.assertEqual(res_missing["paired_count"], 0)

        # Malformed metric specifiers fail fast with ValueError.
        for bad_metric in ("", "segments.", "segments.a.b", "extra.capture_mode"):
            with self.assertRaises(ValueError):
                ab_verdict.evaluate_ab(rows, primary_metric=bad_metric)

        # Calibration on thread_reply_ime_toggle with fixed-budget ratio auto-selects slow_frames mode.
        cal_base = [
            _make_ab_row(
                arm="base",
                iteration=i,
                scenario="thread_reply_ime_toggle",
                refresh_hz=15.0,
                samples=400,
                slow_frame_ratio=0.0,
                run_kind="calibration",
                segments={
                    "slow_frames_gt_8_3ms_ratio": 0.05 + i * 0.0005,
                    "slow_frames_gt_16_7ms_ratio": 0.02 + i * 0.0005,
                },
            )
            for i in range(1, 7)
        ]
        cal_inj = [
            _make_ab_row(
                arm="head",
                iteration=i,
                scenario="thread_reply_ime_toggle",
                refresh_hz=15.0,
                samples=400,
                slow_frame_ratio=0.0,
                run_kind="calibration",
                calibration_injected_ms=25.0,
                segments={
                    "slow_frames_gt_8_3ms_ratio": 0.10 + i * 0.0005,
                    "slow_frames_gt_16_7ms_ratio": 0.07 + i * 0.0005,
                },
            )
            for i in range(1, 7)
        ]
        cal_8_3 = ab_verdict.evaluate_calibration(
            cal_base,
            cal_inj,
            primary_metric="segments.slow_frames_gt_8_3ms_ratio",
            injected_slow_frames=20,
        )
        self.assertTrue(cal_8_3["passed"])
        self.assertEqual(cal_8_3["calibration_mode"], "slow_frames")
        self.assertAlmostEqual(cal_8_3["expected_delta"], 0.05, places=4)
        self.assertAlmostEqual(cal_8_3["observed_delta"], 0.05, places=4)

        cal_16_7 = ab_verdict.evaluate_calibration(
            cal_base,
            cal_inj,
            primary_metric="segments.slow_frames_gt_16_7ms_ratio",
            injected_slow_frames=20,
        )
        self.assertTrue(cal_16_7["passed"])
        self.assertEqual(cal_16_7["calibration_mode"], "slow_frames")


class TestCliEndToEnd(unittest.TestCase):
    def _run_cli(self, argv: list[str]) -> tuple[int, str, str]:
        out, err = io.StringIO(), io.StringIO()
        with redirect_stdout(out), redirect_stderr(err):
            code = cli.main(argv)
        return code, out.getvalue(), err.getvalue()

    def test_cli_ab_verdict_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)

            def _eval_cli(rows: list[dict], name: str) -> tuple[int, dict]:
                p = tmp_dir / f"{name}.jsonl"
                write_jsonl(p, rows, kind="run", validate=False)
                code, stdout, _ = self._run_cli(["ab-verdict", str(p)])
                return code, json.loads(stdout)

            def _pairs(b_vals: list[float], h_vals: list[float]) -> list[dict]:
                out = []
                for idx, (b, h) in enumerate(zip(b_vals, h_vals), start=1):
                    out.append(_make_ab_row(arm="base", iteration=idx, duration_ms=b))
                    out.append(_make_ab_row(arm="head", iteration=idx, duration_ms=h))
                return out

            # improved -> 0
            c_imp, r_imp = _eval_cli(_pairs([680, 684, 678, 682, 685, 681], [570, 574, 568, 572, 575, 571]), "imp")
            self.assertEqual(c_imp, 0)
            self.assertEqual(r_imp["verdict"], "improved")

            # neutral -> 0
            c_neu, r_neu = _eval_cli(_pairs([680, 684, 678, 682, 685, 681], [683, 681, 682, 679, 686, 684]), "neu")
            self.assertEqual(c_neu, 0)
            self.assertEqual(r_neu["verdict"], "neutral")

            # regressed -> 1
            c_reg, r_reg = _eval_cli(_pairs([610, 615, 608, 612, 614, 611], [740, 745, 738, 742, 744, 741]), "reg")
            self.assertEqual(c_reg, 1)
            self.assertEqual(r_reg["verdict"], "regressed")

            # insufficient_samples -> 2
            c_ins, r_ins = _eval_cli(_pairs([680, 684, 679], [560, 564, 559]), "ins")
            self.assertEqual(c_ins, 2)
            self.assertEqual(r_ins["verdict"], "insufficient_samples")

            # noisy -> 2
            c_noi, r_noi = _eval_cli(_pairs([420, 910, 510, 960, 480, 880], [450, 940, 490, 990, 460, 920]), "noi")
            self.assertEqual(c_noi, 2)
            self.assertEqual(r_noi["verdict"], "noisy")

            # invalid_cohort -> 2
            bad_rows = [
                _make_ab_row(arm="base", iteration=1, duration_ms=680, device_id="dev-A"),
                _make_ab_row(arm="head", iteration=1, duration_ms=520, device_id="dev-B"),
            ]
            c_inv, r_inv = _eval_cli(bad_rows, "inv")
            self.assertEqual(c_inv, 2)
            self.assertEqual(r_inv["verdict"], "invalid_cohort")

    def test_cli_scenarios_validate_parse_append_and_calibrate(self) -> None:
        code, stdout, _ = self._run_cli(["scenarios", "--json"])
        self.assertEqual(code, 0)
        parsed = json.loads(stdout)
        self.assertEqual(len(parsed), 14)
        names = [item["name"] for item in parsed]
        self.assertIn("thread_reply_ime_toggle", names)
        self.assertIn("tasks_tab_open_and_filter", names)
        self.assertIn("server_drawer_swipe", names)
        self.assertIn("ds_list_scroll", names)

        code, cfg_out, _ = self._run_cli(["parse-android", "--emit-perfetto-config"])
        self.assertEqual(code, 0)
        self.assertIn("android.surfaceflinger.frametimeline", cfg_out)

        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            run_file = tmp_dir / "sample.jsonl"
            diag_file = tmp_dir / "sample_diag.jsonl"
            run_file.write_text(SAMPLE_MOBILE_RUN_JSON + "\n", encoding="utf-8")
            diag_file.write_text(SAMPLE_DIAGNOSE_RUN_JSON + "\n", encoding="utf-8")

            c1, _, _ = self._run_cli(["validate", "--kind", "run", str(run_file)])
            c2, _, _ = self._run_cli(["validate", "--kind", "diagnose", str(diag_file)])
            self.assertEqual(c1, 0)
            self.assertEqual(c2, 0)

            # Calibrate CLI with combined input (latency_ms) and slow_frames mode.
            cal_rows = [
                _make_ab_row(arm="base", iteration=i, duration_ms=680 + i, run_kind="calibration")
                for i in range(1, 7)
            ] + [
                _make_ab_row(
                    arm="head",
                    iteration=i,
                    duration_ms=880 + i,
                    run_kind="calibration",
                    calibration_injected_ms=200.0,
                )
                for i in range(1, 7)
            ]
            cal_file = tmp_dir / "cal.jsonl"
            write_jsonl(cal_file, cal_rows, kind="run")
            c4, cal_out, _ = self._run_cli(["calibrate", "--input", str(cal_file)])
            self.assertEqual(c4, 0)
            self.assertTrue(json.loads(cal_out)["passed"])

            sf_rows = [
                _make_ab_row(
                    scenario="thread_scroll_ime",
                    iteration=i,
                    samples=400,
                    slow_frame_ratio=0.02 + i * 0.0002,
                    run_kind="calibration",
                )
                for i in range(1, 7)
            ] + [
                _make_ab_row(
                    scenario="thread_scroll_ime",
                    iteration=i,
                    samples=400,
                    slow_frame_ratio=0.07 + i * 0.0002,
                    run_kind="calibration",
                    calibration_injected_ms=40.0,
                )
                for i in range(1, 7)
            ]
            sf_file = tmp_dir / "cal_sf.jsonl"
            write_jsonl(sf_file, sf_rows, kind="run")
            c_sf, sf_out, _ = self._run_cli(
                ["calibrate", "--input", str(sf_file), "--mode", "slow_frames", "--injected-slow-frames", "20"]
            )
            self.assertEqual(c_sf, 0)
            sf_res = json.loads(sf_out)
            self.assertTrue(sf_res["passed"])
            self.assertEqual(sf_res["primary_metric"], "slow_frame_ratio")

            # parse-android missing --refresh-hz and --display -> exit 2 with stderr message.
            gfx_file = tmp_dir / "gfx.txt"
            gfx_file.write_text(
                "Total frames rendered: 50\nJanky frames: 2 (4.00%)\n"
                "50th percentile: 8ms\n95th percentile: 16ms\n99th percentile: 24ms\n",
                encoding="utf-8",
            )
            c_nohz_and, _, err_and = self._run_cli(
                [
                    "parse-android",
                    "--run-id", "cli-and-nohz",
                    "--commit-sha", "0123456789abcdef0123456789abcdef01234567",
                    "--app-version", "1.31.0",
                    "--app-build", "13100019",
                    "--scenario", "thread_open",
                    "--device-id", "3f9a1c22",
                    "--device-model", "Redmi Note 12",
                    "--os-version", "android-14",
                    "--gfxinfo", str(gfx_file),
                ]
            )
            self.assertEqual(c_nohz_and, 2)
            self.assertIn("refresh_hz", err_and)

            # parse-android with --refresh-hz, --perfetto-thread-cpu, --perfetto-trace-bounds, and --append.
            cpu_file = tmp_dir / "cpu.csv"
            cpu_file.write_text("thread_role,cpu_ms\nmain,510.5\nRenderThread,180.2\n", encoding="utf-8")
            bounds_file = tmp_dir / "bounds.csv"
            bounds_file.write_text("window_ms\n5000.0\n", encoding="utf-8")
            and_run_out = tmp_dir / "and_run.jsonl"
            and_diag_out = tmp_dir / "and_diag.jsonl"
            for rid in ("cli-and-01", "cli-and-02"):
                c5, _, _ = self._run_cli(
                    [
                        "parse-android",
                        "--run-id", rid,
                        "--commit-sha", "0123456789abcdef0123456789abcdef01234567",
                        "--app-version", "1.31.0",
                        "--app-build", "13100019",
                        "--scenario", "thread_open",
                        "--device-id", "3f9a1c22",
                        "--device-model", "Redmi Note 12",
                        "--os-version", "android-14",
                        "--refresh-hz", "90",
                        "--duration-ms", "650",
                        "--gfxinfo", str(gfx_file),
                        "--perfetto-thread-cpu", str(cpu_file),
                        "--perfetto-trace-bounds", str(bounds_file),
                        "--out-run", str(and_run_out),
                        "--out-diagnose", str(and_diag_out),
                        "--append",
                    ]
                )
                self.assertEqual(c5, 0)
            self.assertEqual(validate_jsonl_file(and_run_out, "run"), [])
            self.assertEqual(validate_jsonl_file(and_diag_out, "diagnose"), [])
            self.assertEqual(len(read_jsonl(and_run_out)), 2)
            diag_loaded = read_jsonl(and_diag_out)[0]
            self.assertAlmostEqual(diag_loaded["ui_thread_ms"], 510.5, places=1)
            self.assertAlmostEqual(diag_loaded["render_thread_ms"], 180.2, places=1)
            self.assertAlmostEqual(diag_loaded["window_ms"], 5000.0, places=1)

            # parse-ios missing --refresh-hz -> exit 2 with stderr message.
            hitch_xml_file = tmp_dir / "hitches.xml"
            hitch_xml_file.write_text(
                "<trace-query-result><node/></trace-query-result>",
                encoding="utf-8",
            )
            c_nohz_ios, _, err_ios = self._run_cli(
                [
                    "parse-ios",
                    "--run-id", "cli-ios-nohz",
                    "--commit-sha", "0123456789abcdef0123456789abcdef01234567",
                    "--app-version", "1.31.0",
                    "--app-build", "13100006",
                    "--scenario", "thread_open",
                    "--device-id", "9b20e4d1",
                    "--device-model", "iPhone 11",
                    "--os-version", "ios-17.6",
                    "--hitches-xml", str(hitch_xml_file),
                ]
            )
            self.assertEqual(c_nohz_ios, 2)
            self.assertIn("refresh-hz", err_ios)

            # parse-ios with --refresh-hz, --frame-count, --process-name, --window-ms, --append.
            ios_run_out = tmp_dir / "ios_run.jsonl"
            ios_diag_out = tmp_dir / "ios_diag.jsonl"
            for rid in ("cli-ios-01", "cli-ios-02"):
                c6, _, _ = self._run_cli(
                    [
                        "parse-ios",
                        "--run-id", rid,
                        "--commit-sha", "0123456789abcdef0123456789abcdef01234567",
                        "--app-version", "1.31.0",
                        "--app-build", "13100006",
                        "--scenario", "thread_scroll_ime",
                        "--device-id", "9b20e4d1",
                        "--device-model", "iPhone 11",
                        "--os-version", "ios-17.6",
                        "--refresh-hz", "60",
                        "--window-ms", "5000",
                        "--frame-count", "300",
                        "--process-name", "Raft",
                        "--hitches-xml", str(hitch_xml_file),
                        "--out-run", str(ios_run_out),
                        "--out-diagnose", str(ios_diag_out),
                        "--append",
                    ]
                )
                self.assertEqual(c6, 0)
            self.assertEqual(validate_jsonl_file(ios_run_out, "run"), [])
            self.assertEqual(validate_jsonl_file(ios_diag_out, "diagnose"), [])
            ios_runs = read_jsonl(ios_run_out)
            self.assertEqual(len(ios_runs), 2)
            self.assertEqual(ios_runs[0]["hitch_ms_per_s"], 0.0)
            self.assertTrue(ios_runs[0]["valid"])

    def test_strict_thermal_gate_ab_and_calibration(self) -> None:
        base_vals = [1000.0, 1005.0, 998.0, 1002.0, 1004.0, 999.0]
        head_vals = [800.0, 804.0, 799.0, 801.0, 803.0, 798.0]
        ab_rows: list[dict] = []
        for idx, (bv, hv) in enumerate(zip(base_vals, head_vals), start=1):
            ab_rows.append(
                _make_ab_row(
                    arm="base",
                    iteration=idx,
                    duration_ms=bv,
                    thermal_start=None if idx == 2 else "none",
                    thermal_end="none",
                )
            )
            ab_rows.append(
                _make_ab_row(
                    arm="head",
                    iteration=idx,
                    duration_ms=hv,
                    thermal_start="none",
                    thermal_end="none",
                )
            )

        # Default (strict_thermal=False): warns but still emits verdict.
        default_res = ab_verdict.evaluate_ab(ab_rows, primary_metric="duration_ms")
        self.assertEqual(default_res["verdict"], "improved")
        self.assertEqual(default_res["thermal_unverified_count"], 1)

        # Strict mode: fails closed as invalid_cohort.
        strict_res = ab_verdict.evaluate_ab(ab_rows, primary_metric="duration_ms", strict_thermal=True)
        self.assertEqual(strict_res["verdict"], "invalid_cohort")
        self.assertTrue(strict_res["strict_thermal"])
        self.assertEqual(strict_res["thermal_unverified_count"], 1)
        self.assertTrue(any("strict_thermal" in r for r in strict_res["reasons"]))

        # Verified rows pass strict_thermal=True cleanly.
        ab_rows[2]["thermal_start"] = "none"
        verified_res = ab_verdict.evaluate_ab(ab_rows, primary_metric="duration_ms", strict_thermal=True)
        self.assertEqual(verified_res["verdict"], "improved")
        self.assertEqual(verified_res["thermal_unverified_count"], 0)

        # CLI ab-verdict --strict-thermal exits 2 on missing or unrecognized thermal, 0 when verified.
        ab_rows[2]["thermal_start"] = None
        with tempfile.TemporaryDirectory() as tmp:
            ab_path = Path(tmp) / "ab.jsonl"
            write_jsonl(ab_path, ab_rows)
            code_fail, out_fail, _ = self._run_cli(
                ["ab-verdict", str(ab_path), "--metric", "duration_ms", "--strict-thermal"]
            )
            self.assertEqual(code_fail, 2)
            self.assertEqual(json.loads(out_fail)["verdict"], "invalid_cohort")

            ab_rows[2]["thermal_start"] = "mystery_state"
            ab_path.write_text("\n".join(json.dumps(r) for r in ab_rows) + "\n", encoding="utf-8")
            code_bad, out_bad, _ = self._run_cli(
                ["ab-verdict", str(ab_path), "--metric", "duration_ms", "--strict-thermal"]
            )
            self.assertEqual(code_bad, 2)
            self.assertEqual(json.loads(out_bad)["verdict"], "invalid_cohort")

            ab_rows[2]["thermal_start"] = "none"
            write_jsonl(ab_path, ab_rows)
            code_ok, out_ok, _ = self._run_cli(
                ["ab-verdict", str(ab_path), "--metric", "duration_ms", "--strict-thermal"]
            )
            self.assertEqual(code_ok, 0)
            self.assertEqual(json.loads(out_ok)["verdict"], "improved")

            # Calibration strict_thermal gate via API and CLI.
            cal_base = [
                _make_ab_row(
                    arm="base",
                    iteration=i,
                    run_kind="calibration",
                    calibration_injected_ms=0.0,
                    duration_ms=500.0 + i,
                    thermal_start="none",
                    thermal_end="none",
                )
                for i in range(1, 7)
            ]
            cal_inj = [
                _make_ab_row(
                    arm="head",
                    iteration=i,
                    run_kind="calibration",
                    calibration_injected_ms=200.0,
                    duration_ms=700.0 + i,
                    thermal_start=None if i == 3 else "none",
                    thermal_end="none",
                )
                for i in range(1, 7)
            ]
            cal_default = ab_verdict.evaluate_calibration(cal_base, cal_inj, injected_ms=200.0)
            self.assertTrue(cal_default["passed"])
            self.assertEqual(cal_default["thermal_unverified_count"], 1)

            cal_strict = ab_verdict.evaluate_calibration(
                cal_base, cal_inj, injected_ms=200.0, strict_thermal=True
            )
            self.assertFalse(cal_strict["passed"])
            self.assertEqual(cal_strict["verdict"], "invalid_cohort")
            self.assertTrue(cal_strict["strict_thermal"])
            self.assertEqual(cal_strict["thermal_unverified_count"], 1)

            cal_b_path = Path(tmp) / "cal_b.jsonl"
            cal_i_path = Path(tmp) / "cal_i.jsonl"
            write_jsonl(cal_b_path, cal_base)
            write_jsonl(cal_i_path, cal_inj)
            c_cal_fail, out_cal_fail, _ = self._run_cli(
                ["calibrate", "--base", str(cal_b_path), "--injected", str(cal_i_path), "--injected-ms", "200", "--strict-thermal"]
            )
            self.assertEqual(c_cal_fail, 1)
            self.assertEqual(json.loads(out_cal_fail)["verdict"], "invalid_cohort")

            cal_inj[2]["thermal_start"] = "none"
            write_jsonl(cal_i_path, cal_inj)
            c_cal_ok, out_cal_ok, _ = self._run_cli(
                ["calibrate", "--base", str(cal_b_path), "--injected", str(cal_i_path), "--injected-ms", "200", "--strict-thermal"]
            )
            self.assertEqual(c_cal_ok, 0)
            self.assertEqual(json.loads(out_cal_ok)["verdict"], "pass")

    def test_cli_fixed_budget_segment_ab_verdict_and_calibrate(self) -> None:
        ab_rows = []
        for idx in range(1, 7):
            ab_rows.append(
                _make_ab_row(
                    arm="base",
                    iteration=idx,
                    scenario="thread_reply_ime_toggle",
                    refresh_hz=15.0,
                    samples=200,
                    slow_frame_ratio=0.0,
                    segments={
                        "slow_frames_gt_8_3ms_ratio": 0.70 + idx * 0.002,
                        "slow_frames_gt_16_7ms_ratio": 0.45 + idx * 0.002,
                    },
                )
            )
            ab_rows.append(
                _make_ab_row(
                    arm="head",
                    iteration=idx,
                    scenario="thread_reply_ime_toggle",
                    refresh_hz=15.0,
                    samples=200,
                    slow_frame_ratio=0.0,
                    segments={
                        "slow_frames_gt_8_3ms_ratio": 0.10 + idx * 0.002,
                        "slow_frames_gt_16_7ms_ratio": 0.03 + idx * 0.002,
                    },
                )
            )

        with tempfile.TemporaryDirectory() as tmp:
            ab_path = Path(tmp) / "ime_ab.jsonl"
            write_jsonl(ab_path, ab_rows, kind="run")

            c_ok, out_ok, _ = self._run_cli(
                ["ab-verdict", str(ab_path), "--metric", "segments.slow_frames_gt_8_3ms_ratio"]
            )
            self.assertEqual(c_ok, 0)
            self.assertEqual(json.loads(out_ok)["verdict"], "improved")

            c_bad, _, err_bad = self._run_cli(["ab-verdict", str(ab_path), "--metric", "segments."])
            self.assertEqual(c_bad, 2)
            self.assertIn("Invalid segment metric", err_bad)

            cal_rows = [
                _make_ab_row(
                    arm="base",
                    iteration=i,
                    scenario="thread_reply_ime_toggle",
                    refresh_hz=15.0,
                    samples=400,
                    slow_frame_ratio=0.0,
                    run_kind="calibration",
                    segments={"slow_frames_gt_16_7ms_ratio": 0.02 + i * 0.0004},
                )
                for i in range(1, 7)
            ] + [
                _make_ab_row(
                    arm="head",
                    iteration=i,
                    scenario="thread_reply_ime_toggle",
                    refresh_hz=15.0,
                    samples=400,
                    slow_frame_ratio=0.0,
                    run_kind="calibration",
                    calibration_injected_ms=30.0,
                    segments={"slow_frames_gt_16_7ms_ratio": 0.07 + i * 0.0004},
                )
                for i in range(1, 7)
            ]
            cal_path = Path(tmp) / "ime_cal.jsonl"
            write_jsonl(cal_path, cal_rows, kind="run")
            c_cal, out_cal, _ = self._run_cli(
                [
                    "calibrate",
                    "--input",
                    str(cal_path),
                    "--metric",
                    "segments.slow_frames_gt_16_7ms_ratio",
                    "--injected-slow-frames",
                    "20",
                ]
            )
            self.assertEqual(c_cal, 0)
            self.assertTrue(json.loads(out_cal)["passed"])

            nav_ab_rows = []
            for idx in range(1, 7):
                nav_ab_rows.append(
                    _make_ab_row(
                        arm="base",
                        iteration=idx,
                        scenario="thread_open",
                        refresh_hz=120.0,
                        samples=100,
                        duration_ms=490.0 + idx,
                        segments={
                            "nav_transition_push_longest_frame_max_ms": 124.0 + idx * 2.0,
                            "nav_transition_push_jank_ratio": 0.35 + idx * 0.005,
                        },
                    )
                )
                nav_ab_rows.append(
                    _make_ab_row(
                        arm="head",
                        iteration=idx,
                        scenario="thread_open",
                        refresh_hz=120.0,
                        samples=100,
                        duration_ms=320.0 + idx,
                        segments={
                            "nav_transition_push_longest_frame_max_ms": 24.0 + idx * 1.0,
                            "nav_transition_push_jank_ratio": 0.04 + idx * 0.002,
                        },
                    )
                )
            nav_ab_path = Path(tmp) / "nav_push_ab.jsonl"
            write_jsonl(nav_ab_path, nav_ab_rows, kind="run")
            c_nav1, out_nav1, _ = self._run_cli(
                ["ab-verdict", str(nav_ab_path), "--metric", "segments.nav_transition_push_longest_frame_max_ms"]
            )
            self.assertEqual(c_nav1, 0)
            self.assertEqual(json.loads(out_nav1)["verdict"], "improved")
            c_nav2, out_nav2, _ = self._run_cli(
                ["ab-verdict", str(nav_ab_path), "--metric", "segments.nav_transition_push_jank_ratio"]
            )
            self.assertEqual(c_nav2, 0)
            self.assertEqual(json.loads(out_nav2)["verdict"], "improved")


class TestRcGate(unittest.TestCase):
    def _make_rc_row(
        self,
        *,
        run_id: str = "rc-1",
        project: str = "raft-android",
        scenario: str = "thread_open",
        refresh_hz: float = 120.0,
        fixture_tag: str = LARGE_SERVER_FIXTURE_TAG,
        thermal_start: str | None = "none",
        thermal_end: str | None = "light",
        valid: bool = True,
        longest_ms: float | None = 24.0,
        jank_ratio: float | None = 0.08,
        slow_8_3: float | None = 0.05,
        slow_16_7: float | None = 0.02,
    ) -> dict[str, object]:
        segments: dict[str, object] = {}
        if longest_ms is not None:
            segments["nav_transition_push_longest_frame_max_ms"] = longest_ms
        if jank_ratio is not None:
            segments["nav_transition_push_jank_ratio"] = jank_ratio
        if slow_8_3 is not None:
            segments["slow_frames_gt_8_3ms_ratio"] = slow_8_3
        if slow_16_7 is not None:
            segments["slow_frames_gt_16_7ms_ratio"] = slow_16_7
        if project == "raft-ios" and thermal_start == "none":
            thermal_start = "nominal"
            thermal_end = "fair"
        return make_run_row(
            project=project,
            env="staging",
            run_id=run_id,
            taken_at="2026-12-03T20:00:00Z",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable" if project == "raft-android" else "release-dsym",
            scenario=scenario,
            run_kind="baseline",
            device_id="dev-120" if refresh_hz >= 90 else "dev-60",
            device_model="Xiaomi 14" if project == "raft-android" else "iPhone 16 Pro",
            os_version="android-15" if project == "raft-android" else "ios-18.1",
            layout_mode="phone",
            refresh_hz=refresh_hz,
            warm_state="profile_warm",
            fixture_tag=fixture_tag,
            thermal_start=thermal_start,
            thermal_end=thermal_end,
            samples=120,
            valid=valid,
            duration_ms=260.0,
            segments=segments,
        )

    def _run_cli(self, argv: list[str]) -> tuple[int, str, str]:
        out_buf = io.StringIO()
        err_buf = io.StringIO()
        with redirect_stdout(out_buf), redirect_stderr(err_buf):
            code = cli.main(argv)
        return code, out_buf.getvalue(), err_buf.getvalue()

    def test_thresholds_split_high_hz_vs_60hz(self) -> None:
        self.assertEqual(thresholds_for_refresh_hz(120.0).tier, "high_hz")
        self.assertEqual(thresholds_for_refresh_hz(90.0).tier, "high_hz")
        self.assertEqual(thresholds_for_refresh_hz(60.0).tier, "60hz")
        self.assertEqual(thresholds_for_refresh_hz(120.0).longest_frame_fail_ms, 50.0)
        self.assertEqual(thresholds_for_refresh_hz(120.0).longest_frame_warn_ms, 33.0)
        self.assertEqual(thresholds_for_refresh_hz(60.0).longest_frame_fail_ms, 66.0)
        self.assertEqual(thresholds_for_refresh_hz(60.0).longest_frame_warn_ms, 50.0)
        with self.assertRaises(ValueError):
            thresholds_for_refresh_hz(0.0)

    def test_pass_warn_and_fail_boundaries_for_120hz_and_60hz(self) -> None:
        # Clean 120Hz Android + 60Hz iOS pass.
        clean = evaluate_rc_gate(
            [
                self._make_rc_row(run_id="a1", refresh_hz=120.0, longest_ms=28.0, jank_ratio=0.10),
                self._make_rc_row(
                    run_id="i1",
                    project="raft-ios",
                    scenario="channel_switch",
                    refresh_hz=60.0,
                    longest_ms=42.0,
                    jank_ratio=0.12,
                ),
            ]
        )
        self.assertEqual(clean["status"], "PASS")
        self.assertEqual(len(clean["groups"]), 2)

        # 120Hz > 33ms -> WARN; > 50ms -> FAIL.
        warn_120 = evaluate_rc_gate([self._make_rc_row(refresh_hz=120.0, longest_ms=38.0, jank_ratio=0.10)])
        self.assertEqual(warn_120["status"], "WARN")
        fail_120 = evaluate_rc_gate([self._make_rc_row(refresh_hz=120.0, longest_ms=116.0, jank_ratio=0.10)])
        self.assertEqual(fail_120["status"], "FAIL")

        # 60Hz 55ms -> WARN (<=66ms), 70ms -> FAIL.
        warn_60 = evaluate_rc_gate([self._make_rc_row(refresh_hz=60.0, longest_ms=55.0, jank_ratio=0.10)])
        self.assertEqual(warn_60["status"], "WARN")
        fail_60 = evaluate_rc_gate([self._make_rc_row(refresh_hz=60.0, longest_ms=70.0, jank_ratio=0.10)])
        self.assertEqual(fail_60["status"], "FAIL")

        # Jank ratio >0.15 WARN, >0.25 FAIL.
        warn_jank = evaluate_rc_gate([self._make_rc_row(longest_ms=20.0, jank_ratio=0.18)])
        self.assertEqual(warn_jank["status"], "WARN")
        fail_jank = evaluate_rc_gate([self._make_rc_row(longest_ms=20.0, jank_ratio=0.30)])
        self.assertEqual(fail_jank["status"], "FAIL")

    def test_missing_push_metrics_fails_closed(self) -> None:
        report = evaluate_rc_gate([self._make_rc_row(longest_ms=None, jank_ratio=None)])
        self.assertEqual(report["status"], "FAIL")
        self.assertEqual(report["groups"][0]["checks"]["nav_transition_push_longest_frame_max_ms"], "FAIL")
        self.assertEqual(report["groups"][0]["checks"]["nav_transition_push_jank_ratio"], "FAIL")

    def test_baseline_slow_frame_regression_warns(self) -> None:
        base = [self._make_rc_row(run_id="prev-1", refresh_hz=120.0, slow_8_3=0.04)]
        head = [self._make_rc_row(run_id="rc-1", refresh_hz=120.0, longest_ms=22.0, jank_ratio=0.05, slow_8_3=0.12)]
        report = evaluate_rc_gate(head, baseline_rows=base)
        self.assertEqual(report["status"], "WARN")
        g = report["groups"][0]
        self.assertEqual(g["checks"]["slow_frames_gt_8_3ms_ratio"], "WARN")
        self.assertAlmostEqual(g["metrics"]["delta_slow_frames_gt_8_3ms_ratio"], 0.08, places=4)
        md = format_rc_gate_markdown(report)
        self.assertIn("+8.0pp", md)
        self.assertIn("### Mobile RC Performance Gate: **WARN**", md)

    def test_fixture_thermal_and_required_scenario_gates(self) -> None:
        # Transitional fixture allowed by default, fails when require_large_fixture=True.
        row = self._make_rc_row(fixture_tag="staging-large-transitional")
        relaxed = evaluate_rc_gate([row])
        self.assertEqual(relaxed["status"], "PASS")
        strict_fx = evaluate_rc_gate([row], require_large_fixture=True)
        self.assertEqual(strict_fx["status"], "FAIL")

        # Missing required scenario fails.
        missing_sc = evaluate_rc_gate([row], require_scenarios=("thread_open", "channel_switch"))
        self.assertEqual(missing_sc["status"], "FAIL")
        self.assertEqual(missing_sc["missing_required_scenarios"], ["channel_switch"])

        # Thermal throttling excluded; strict_thermal fails on unverified thermal.
        throttled = self._make_rc_row(run_id="hot", thermal_end="severe", longest_ms=140.0)
        cool = self._make_rc_row(run_id="cool", longest_ms=22.0)
        res = evaluate_rc_gate([throttled, cool])
        self.assertEqual(res["status"], "PASS")
        self.assertEqual(res["hygiene"]["thermal_excluded_count"], 1)

        unverified = self._make_rc_row(run_id="unv", thermal_start=None, thermal_end=None)
        self.assertEqual(evaluate_rc_gate([unverified], strict_thermal=True)["status"], "FAIL")

    def test_cli_rc_gate_markdown_json_and_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            rc_path = Path(tmp) / "rc.jsonl"
            write_jsonl(
                rc_path,
                [
                    self._make_rc_row(run_id="r1", longest_ms=36.0, jank_ratio=0.09),
                ],
                kind="run",
            )
            c_md, out_md, _ = self._run_cli(["rc-gate", str(rc_path)])
            self.assertEqual(c_md, 0)
            self.assertIn("| Platform | Scenario |", out_md)
            self.assertIn("**WARN**", out_md)

            c_warn_fail, _, _ = self._run_cli(["rc-gate", str(rc_path), "--fail-on-warn"])
            self.assertEqual(c_warn_fail, 1)

            c_json, out_json, _ = self._run_cli(["rc-gate", str(rc_path), "--format", "json"])
            self.assertEqual(c_json, 0)
            self.assertEqual(json.loads(out_json)["status"], "WARN")

            fail_path = Path(tmp) / "fail.jsonl"
            write_jsonl(
                fail_path,
                [self._make_rc_row(run_id="f1", longest_ms=149.0, jank_ratio=0.45)],
                kind="run",
            )
            c_fail, out_fail, _ = self._run_cli(["rc-gate", str(fail_path)])
            self.assertEqual(c_fail, 1)
            self.assertIn("**FAIL**", out_fail)

            # Missing file & malformed JSONL exit cleanly with code 2 (no uncaught traceback).
            c_missing, _, err_missing = self._run_cli(["rc-gate", str(Path(tmp) / "does_not_exist.jsonl")])
            self.assertEqual(c_missing, 2)
            self.assertIn("Error:", err_missing)

            bad_jsonl = Path(tmp) / "bad.jsonl"
            bad_jsonl.write_text("{not valid json\n", encoding="utf-8")
            c_bad, _, err_bad = self._run_cli(["rc-gate", str(bad_jsonl)])
            self.assertEqual(c_bad, 2)
            self.assertIn("Error:", err_bad)

            # --out creates parent directories automatically.
            nested_out = Path(tmp) / "nested" / "dir" / "gate.md"
            c_out, _, _ = self._run_cli(["rc-gate", str(rc_path), "--out", str(nested_out)])
            self.assertEqual(c_out, 0)
            self.assertTrue(nested_out.exists())

    def test_domain_hygiene_bool_rejection_per_platform_required_and_markdown_escape(self) -> None:
        # Bool rejection on refresh_hz / min_runs / delta.
        with self.assertRaises(ValueError):
            thresholds_for_refresh_hz(True)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            evaluate_rc_gate([], min_runs=True)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            evaluate_rc_gate([], slow_frame_regression_warn_delta=True)  # type: ignore[arg-type]

        # Negative / zero / out-of-range candidate metrics fail closed.
        neg_ms = self._make_rc_row(longest_ms=20.0)
        neg_ms["segments"]["nav_transition_push_longest_frame_max_ms"] = -5.0  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([neg_ms])["status"], "FAIL")

        zero_ms = self._make_rc_row(longest_ms=20.0)
        zero_ms["segments"]["nav_transition_push_longest_frame_max_ms"] = 0.0  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([zero_ms])["status"], "FAIL")

        bad_jank = self._make_rc_row(jank_ratio=0.05)
        bad_jank["segments"]["nav_transition_push_jank_ratio"] = -0.1  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([bad_jank])["status"], "FAIL")

        over_jank = self._make_rc_row(jank_ratio=0.05)
        over_jank["segments"]["nav_transition_push_jank_ratio"] = 1.2  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([over_jank])["status"], "FAIL")

        bad_slow = self._make_rc_row(slow_8_3=0.05)
        bad_slow["segments"]["slow_frames_gt_8_3ms_ratio"] = -0.2  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([bad_slow])["status"], "FAIL")

        # Real parser-emitted throttled row has valid=False -> still classified as thermal_excluded.
        throttled_invalid = self._make_rc_row(run_id="t-inv", valid=False, thermal_end="severe")
        cool = self._make_rc_row(run_id="cool-1")
        th_res = evaluate_rc_gate([throttled_invalid, cool])
        self.assertEqual(th_res["status"], "PASS")
        self.assertEqual(th_res["hygiene"]["thermal_excluded_count"], 1)
        self.assertEqual(th_res["hygiene"]["invalid_run_count"], 0)

        # valid=None rejected as invalid.
        none_valid = self._make_rc_row(run_id="nv")
        none_valid["valid"] = None
        nv_res = evaluate_rc_gate([none_valid])
        self.assertEqual(nv_res["status"], "FAIL")
        self.assertEqual(nv_res["hygiene"]["invalid_run_count"], 1)

        # min_runs=2 must fail when only 1 of 2 valid runs actually has push metrics.
        partial = evaluate_rc_gate(
            [
                self._make_rc_row(run_id="p1", longest_ms=20.0, jank_ratio=0.05),
                self._make_rc_row(run_id="p2", longest_ms=None, jank_ratio=None),
            ],
            min_runs=2,
        )
        self.assertEqual(partial["status"], "FAIL")
        self.assertEqual(partial["groups"][0]["checks"]["nav_transition_push_longest_frame_max_ms"], "FAIL")

        # Per-platform require_scenarios: Android has both, iOS misses channel_switch -> FAIL.
        per_plat = evaluate_rc_gate(
            [
                self._make_rc_row(run_id="a1", project="raft-android", scenario="thread_open"),
                self._make_rc_row(run_id="a2", project="raft-android", scenario="channel_switch"),
                self._make_rc_row(run_id="i1", project="raft-ios", scenario="thread_open"),
            ],
            require_scenarios=("thread_open", "channel_switch"),
        )
        self.assertEqual(per_plat["status"], "FAIL")
        self.assertEqual(per_plat["missing_required_by_project"], {"raft-ios": ["channel_switch"]})

        # Float boundary: exact +0.05 (0.17 - 0.12 = 0.05000000000000002) must NOT spuriously WARN.
        exact_boundary = evaluate_rc_gate(
            [self._make_rc_row(slow_8_3=0.17)],
            baseline_rows=[self._make_rc_row(slow_8_3=0.12)],
        )
        self.assertEqual(exact_boundary["status"], "PASS")

        # Corrupt baseline ratio ignored (cannot mask a real regression) & unmatched baseline noted.
        corrupt_base = self._make_rc_row(slow_8_3=0.04)
        corrupt_base["segments"]["slow_frames_gt_8_3ms_ratio"] = 5.0  # type: ignore[index]
        corrupt_res = evaluate_rc_gate([self._make_rc_row(slow_8_3=0.08)], baseline_rows=[corrupt_base])
        self.assertEqual(corrupt_res["hygiene"]["baseline_corrupt_ratio_count"], 1)
        self.assertTrue(any("no matching valid baseline rows" in r for r in corrupt_res["groups"][0]["reasons"]))

        # Markdown cell escaping neutralizes pipes, newlines, and backticks.
        dirty = self._make_rc_row()
        dirty["fixture_tag"] = "a|b\n`c`"
        md = format_rc_gate_markdown(evaluate_rc_gate([dirty]))
        data_rows = [line for line in md.splitlines() if line.startswith("| raft-android")]
        self.assertEqual(len(data_rows), 1)
        self.assertIn("`` a\\|b `c` ``", data_rows[0])

    def test_non_hardware_display_guard_frozen_frames_hitch_and_http_fanout(self) -> None:
        # 1. Refresh rate guard: <55Hz -> non_hardware (qualifies_for_rc_signoff=False), 59.94Hz -> 60hz.
        self.assertEqual(MIN_HARDWARE_REFRESH_HZ, 55.0)
        self.assertEqual(thresholds_for_refresh_hz(15.0).tier, "non_hardware")
        self.assertFalse(thresholds_for_refresh_hz(15.0).qualifies_for_rc_signoff)
        self.assertEqual(thresholds_for_refresh_hz(30.0).tier, "non_hardware")
        self.assertEqual(thresholds_for_refresh_hz(59.94).tier, "60hz")
        self.assertTrue(thresholds_for_refresh_hz(59.94).qualifies_for_rc_signoff)

        # 15Hz SwiftShader run with 266ms push longest frame must NOT emit bogus 60Hz FAIL;
        # instead returns INCONCLUSIVE and CLI exits 1 so it can never sign off an RC.
        row_15hz = self._make_rc_row(
            run_id="sw-15hz",
            refresh_hz=15.0,
            longest_ms=266.0,
            jank_ratio=0.55,
            slow_8_3=None,
            slow_16_7=0.90,
        )
        row_15hz["segments"]["http_request_count"] = 11  # type: ignore[index]
        row_15hz["segments"]["http_duplicate_request_count"] = 2  # type: ignore[index]
        rep_15 = evaluate_rc_gate([row_15hz], require_large_fixture=True)
        self.assertEqual(rep_15["status"], "INCONCLUSIVE")
        g15 = rep_15["groups"][0]
        self.assertEqual(g15["refresh_tier"], "non_hardware")
        self.assertFalse(g15["qualifies_for_rc_signoff"])
        self.assertEqual(g15["checks"]["display_refresh_hz"], "INCONCLUSIVE")
        self.assertEqual(g15["checks"]["nav_transition_push_longest_frame_max_ms"], "SKIP")
        self.assertEqual(g15["checks"]["nav_transition_push_jank_ratio"], "SKIP")
        self.assertEqual(g15["metrics"]["http_request_count_max"], 11)
        self.assertEqual(g15["metrics"]["http_duplicate_request_count_max"], 2)
        md_15 = format_rc_gate_markdown(rep_15)
        self.assertIn("### Mobile RC Performance Gate: **INCONCLUSIVE**", md_15)
        self.assertIn("n/a <55Hz", md_15)
        self.assertIn("11 HTTP (2 dup)", md_15)

        with tempfile.TemporaryDirectory() as tmp:
            p15 = Path(tmp) / "sw15.jsonl"
            write_jsonl(p15, [row_15hz], kind="run")
            c_15, out_15, _ = self._run_cli(["rc-gate", str(p15)])
            self.assertEqual(c_15, 1)
            self.assertIn("**INCONCLUSIVE**", out_15)

        # Even on 15Hz, missing push metrics or require_large_fixture failure still FAILS closed.
        bad_15 = self._make_rc_row(
            run_id="sw-bad",
            refresh_hz=15.0,
            fixture_tag="mobile-bench-v1",
            longest_ms=None,
            jank_ratio=None,
        )
        self.assertEqual(evaluate_rc_gate([bad_15], require_large_fixture=True)["status"], "FAIL")

        # 2. Android Vitals frozen_frames_gt_700ms_count gate on hardware display.
        zero_frozen = self._make_rc_row(run_id="fz-0", refresh_hz=120.0, longest_ms=22.0, jank_ratio=0.05)
        zero_frozen["segments"]["frozen_frames_gt_700ms_count"] = 0  # type: ignore[index]
        rep_fz0 = evaluate_rc_gate([zero_frozen])
        self.assertEqual(rep_fz0["status"], "PASS")
        self.assertEqual(rep_fz0["groups"][0]["checks"]["frozen_frames_gt_700ms_count"], "PASS")

        one_frozen = self._make_rc_row(run_id="fz-1", refresh_hz=120.0, longest_ms=22.0, jank_ratio=0.05)
        one_frozen["segments"]["frozen_frames_gt_700ms_count"] = 1  # type: ignore[index]
        rep_fz1 = evaluate_rc_gate([one_frozen])
        self.assertEqual(rep_fz1["status"], "FAIL")
        self.assertEqual(rep_fz1["groups"][0]["checks"]["frozen_frames_gt_700ms_count"], "FAIL")
        self.assertIn("1 frozen (>700ms)", format_rc_gate_markdown(rep_fz1))

        # 3. Apple HIG ProMotion hitch_ms_per_s gate (<5 PASS, 5-10 WARN, >10 FAIL).
        ios_ok = self._make_rc_row(run_id="ios-ok", project="raft-ios", refresh_hz=120.0, longest_ms=24.0, jank_ratio=0.05)
        ios_ok["hitch_ms_per_s"] = 3.2
        self.assertEqual(evaluate_rc_gate([ios_ok])["status"], "PASS")

        ios_warn = self._make_rc_row(run_id="ios-w", project="raft-ios", refresh_hz=120.0, longest_ms=24.0, jank_ratio=0.05)
        ios_warn["hitch_ms_per_s"] = 7.5
        rep_iw = evaluate_rc_gate([ios_warn])
        self.assertEqual(rep_iw["status"], "WARN")
        self.assertEqual(rep_iw["groups"][0]["checks"]["hitch_ms_per_s"], "WARN")

        ios_fail = self._make_rc_row(run_id="ios-f", project="raft-ios", refresh_hz=120.0, longest_ms=24.0, jank_ratio=0.05)
        ios_fail["hitch_ms_per_s"] = 12.4
        rep_if = evaluate_rc_gate([ios_fail])
        self.assertEqual(rep_if["status"], "FAIL")
        self.assertEqual(rep_if["groups"][0]["checks"]["hitch_ms_per_s"], "FAIL")
        self.assertIn("12.4 ms/s (≤10)", format_rc_gate_markdown(rep_if))

        # 4. Android & iOS parsers emit frozen/severe frames and HTTP fan-out segments cleanly.
        perfetto_csv = "dur_ms,expected_dur_ms,is_jank\n7.0,8.33,0\n12.0,8.33,1\n140.0,8.33,1\n760.0,8.33,1\n"
        http_logcat = (
            "12-04 04:00:01.000 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/api/tasks/server?limit=50 method=GET priority=Visible\n"
            "12-04 04:00:01.100 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/api/tasks/server?offset=50 method=GET priority=Visible\n"
            "12-04 04:00:01.200 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/api/tasks/server/counts method=GET priority=Visible\n"
            '{"tag":"SlockSharedNetwork","message":"slock_http_execute_start path=https://api.raft.build/api/tasks/server/counts method=GET"}\n'
            "12-04 04:00:01.300 D SlockPerf: note=slock_http_execute_start_ignored duration_ms=120\n"
        )
        and_run, _ = android_perfetto.parse_android_capture(
            run_id="and-vitals-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable",
            scenario="tasks_tab_open_and_filter",
            device_id="dev-1",
            device_model="Pixel 9",
            os_version="android-15",
            refresh_hz=120.0,
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            perfetto_frame_timeline=perfetto_csv,
            logcat_text=http_logcat,
            taken_at="2026-12-04T04:00:05Z",
        )
        self.assertEqual(validate_run_row(and_run), [])
        self.assertEqual(and_run["segments"]["slow_frames_gt_100ms_count"], 2)
        self.assertEqual(and_run["segments"]["frozen_frames_gt_700ms_count"], 1)
        self.assertAlmostEqual(and_run["segments"]["frozen_frames_gt_700ms_ratio"], 0.25, places=6)
        self.assertEqual(and_run["segments"]["http_request_count"], 4)
        self.assertEqual(and_run["segments"]["http_duplicate_request_count"], 2)

        # gfxinfo HISTOGRAM summary fallback also computes >=100ms & >=700ms (AOSP lower-bound buckets,
        # where 700ms= covers [700ms, 750ms) and 100ms= covers >=100ms).
        gfx_hist = (
            "Total frames rendered: 100\n"
            "Janky frames: 10 (10.00%)\n"
            "50th percentile: 8ms\n"
            "95th percentile: 40ms\n"
            "99th percentile: 150ms\n"
            "HISTOGRAM: 5ms=80 16ms=10 25ms=6 100ms=1 150ms=1 700ms=1 750ms=1\n"
        )
        gfx_parsed = android_perfetto.parse_dumpsys_gfxinfo_framestats(gfx_hist, refresh_hz=60.0)
        self.assertEqual(gfx_parsed["slow_frames_gt_100ms_count"], 4)
        self.assertEqual(gfx_parsed["frozen_frames_gt_700ms_count"], 2)
        self.assertAlmostEqual(gfx_parsed["frozen_frames_gt_700ms_ratio"], 0.02, places=6)

        # Root URL normalization (with/without trailing slash) + new scenario duration extraction.
        root_http_logcat = (
            "12-04 04:00:01.000 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build method=GET\n"
            "12-04 04:00:01.100 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/?a=1 method=GET\n"
            "12-04 04:00:01.200 D SlockPerf: phase=global_search_typeahead durationMs=185\n"
        )
        search_parsed = android_perfetto.parse_android_logcat(root_http_logcat)
        self.assertEqual(search_parsed["segments"]["http_request_count"], 2)
        self.assertEqual(search_parsed["segments"]["http_duplicate_request_count"], 1)
        self.assertAlmostEqual(search_parsed["duration_ms"], 185.0, places=2)

        # members_directory_and_detail_push falls back to nav_transition_duration_p50_ms on both platforms.
        nav_push_log = (
            "12-04 04:00:01.000 D SlockNavTransitionFrames: nav_transition_frames kind=PUSH outcome=complete "
            "from=members to=member_detail firstFrameMs=12 durationMs=290 frames=18 jankFrames=1 longestFrameMs=24 p95FrameMs=18\n"
        )
        and_mem_run, _ = android_perfetto.parse_android_capture(
            run_id="and-mem-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-profileable",
            scenario="members_directory_and_detail_push",
            device_id="dev-1",
            device_model="Pixel 9",
            os_version="android-15",
            refresh_hz=120.0,
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            perfetto_frame_timeline=perfetto_csv,
            logcat_text=nav_push_log,
            taken_at="2026-12-04T04:00:05Z",
        )
        self.assertAlmostEqual(and_mem_run["duration_ms"], 290.0, places=2)

        # rc_gate rejects dup > total, dup without total, double-bad single run counts once, and bad slow_100.
        bad_http_dup = self._make_rc_row(run_id="h-dup")
        bad_http_dup["segments"]["http_request_count"] = 2  # type: ignore[index]
        bad_http_dup["segments"]["http_duplicate_request_count"] = 5  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([bad_http_dup])["status"], "FAIL")

        bad_http_orphan = self._make_rc_row(run_id="h-orp")
        bad_http_orphan["segments"]["http_duplicate_request_count"] = 1  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([bad_http_orphan])["status"], "FAIL")

        bad_http_both = self._make_rc_row(run_id="h-both")
        bad_http_both["segments"]["http_request_count"] = -1  # type: ignore[index]
        bad_http_both["segments"]["http_duplicate_request_count"] = -2  # type: ignore[index]
        rep_both = evaluate_rc_gate([bad_http_both])
        self.assertEqual(rep_both["status"], "FAIL")
        self.assertTrue(any("1 run(s) had invalid HTTP fan-out" in r for r in rep_both["groups"][0]["reasons"]))

        bad_sev100 = self._make_rc_row(run_id="s-100")
        bad_sev100["segments"]["slow_frames_gt_100ms_count"] = -1  # type: ignore[index]
        self.assertEqual(evaluate_rc_gate([bad_sev100])["status"], "FAIL")

        # iOS xctrace per-frame XML + app log HTTP fan-out + signpost duration for new scenario.
        ios_frames_xml = (
            "<trace-query-result><node><row><frame-duration fmt='7.5 ms'>7500000</frame-duration></row>"
            "<row><frame-duration fmt='120.0 ms'>120000000</frame-duration></row>"
            "<row><frame-duration fmt='740.0 ms'>740000000</frame-duration></row></node></trace-query-result>"
        )
        ios_signpost_xml = (
            "<trace-query-result><node><row>"
            "<signpost-name>global_search_typeahead</signpost-name>"
            "<duration fmt='175.0 ms'>175000000</duration>"
            "</row></node></trace-query-result>"
        )
        ios_run, _ = ios_xctrace.parse_xctrace_exports(
            run_id="ios-vitals-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500001",
            build_type="release-dsym",
            scenario="global_search_typeahead",
            device_id="iphone-16",
            device_model="iPhone 16 Pro",
            os_version="ios-18.1",
            refresh_hz=120.0,
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            window_ms=4000.0,
            hitches_xml=ios_frames_xml,
            signpost_xml=ios_signpost_xml,
            app_log_text=http_logcat,
            taken_at="2026-12-04T04:00:05Z",
        )
        self.assertEqual(validate_run_row(ios_run), [])
        self.assertAlmostEqual(ios_run["duration_ms"], 175.0, places=2)
        self.assertEqual(ios_run["segments"]["slow_frames_gt_100ms_count"], 2)
        self.assertEqual(ios_run["segments"]["frozen_frames_gt_700ms_count"], 1)
        self.assertAlmostEqual(ios_run["segments"]["frozen_frames_gt_700ms_ratio"], 1 / 3, places=5)
        self.assertEqual(ios_run["segments"]["http_request_count"], 4)
        self.assertEqual(ios_run["segments"]["http_duplicate_request_count"], 2)


class TestMobilePerfV2Architecture(unittest.TestCase):
    """Tests for scenario-aware rc-gate, store-threading, exact HTTP dups, DS recomp, and triage-bundle."""

    def _run_cli(self, argv: list[str]) -> tuple[int, str, str]:
        out_buf = io.StringIO()
        err_buf = io.StringIO()
        with redirect_stdout(out_buf), redirect_stderr(err_buf):
            code = cli.main(argv)
        return code, out_buf.getvalue(), err_buf.getvalue()

    def test_schema_validates_exact_http_dups_store_threading_and_ds_recomp_invariants(self) -> None:
        ok_row = _make_ab_row(
            samples=60,
            segments={
                "frame_count": 60,
                "http_request_count": 6,
                "http_duplicate_request_count": 3,
                "http_exact_duplicate_request_count": 2,
                "store_write_off_dispatcher_count": 0,
                "blocking_call_on_store_dispatcher_count": 0,
                "ds_recomp_total_count": 40,
                "ds_recomp_redundant_count": 0,
                "ds_recomp_max_per_item_count": 1,
                "ds_node_updates_count": 0,
                "ds_node_creates_count": 600,
            },
        )
        self.assertEqual(validate_run_row(ok_row), [])

        # exact_dup > dup must fail.
        bad_exact = _make_ab_row(
            samples=60,
            segments={
                "http_request_count": 6,
                "http_duplicate_request_count": 1,
                "http_exact_duplicate_request_count": 2,
            },
        )
        self.assertTrue(any("http_exact_duplicate_request_count" in e for e in validate_run_row(bad_exact)))

        # ds_recomp_redundant_count > ds_recomp_total_count must fail.
        bad_ds = _make_ab_row(
            samples=60,
            segments={"ds_recomp_total_count": 10, "ds_recomp_redundant_count": 12},
        )
        self.assertTrue(any("ds_recomp_redundant_count" in e for e in validate_run_row(bad_ds)))

        # Negative / bool store_write_off_dispatcher_count or ds_node_updates_count must fail.
        bad_store = _make_ab_row(samples=60, segments={"store_write_off_dispatcher_count": -1})
        self.assertTrue(any("store_write_off_dispatcher_count" in e for e in validate_run_row(bad_store)))
        bad_bool = _make_ab_row(samples=60, segments={"ds_node_updates_count": True})  # type: ignore[dict-item]
        self.assertTrue(any("ds_node_updates_count" in e for e in validate_run_row(bad_bool)))

    def test_android_and_ios_parsers_extract_exact_http_store_threading_and_ds_recomp(self) -> None:
        shared_log = (
            "12-04 05:00:01.000 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/api/tasks/server?limit=50&offset=0 method=GET\n"
            "12-04 05:00:01.050 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/api/tasks/server?limit=50&offset=50 method=GET\n"
            "12-04 05:00:01.100 D SlockSharedNetwork: slock_http_execute_start path=https://api.raft.build/api/feature-flags/evaluate?b=2&a=1 method=POST\n"
            '{"tag":"SlockSharedNetwork","message":"slock_http_execute_start path=https://api.raft.build/api/feature-flags/evaluate?a=1&b=2 method=POST"}\n'
            "12-04 05:00:01.200 E SlockKuiklyVerify: store_write_off_dispatcher store=SharedHomeStore thread=main\n"
            '{"tag":"SlockKuiklyVerify","message":"blocking_call_on_store_dispatcher operation=sqlite_read thread=store-dispatcher"}\n'
            "12-04 05:00:01.300 D SlockPerf: phase=ds_list_scroll durationMs=180 ds_node_updates_count=0 ds_node_creates_count=600\n"
            "12-04 05:00:01.310 D SlockRecomp: ds_recomp component=RaftClickable count=200 redundant=0 maxPerItem=1\n"
            "12-04 05:00:01.320 D SlockRecomp: ds_recomp component=RaftCopyable count=200 redundant=2 maxPerItem=2\n"
        )
        perfetto_csv = "dur_ms,expected_dur_ms,is_jank\n6.5,8.33,0\n7.8,8.33,0\n9.0,8.33,1\n"

        and_run, and_diag = android_perfetto.parse_android_capture(
            run_id="and-v2-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500002",
            build_type="release-profileable",
            scenario="ds_list_scroll",
            device_id="dev-1",
            device_model="Pixel 9",
            os_version="android-15",
            refresh_hz=120.0,
            perfetto_frame_timeline=perfetto_csv,
            logcat_text=shared_log,
            taken_at="2026-12-04T05:00:05Z",
        )
        self.assertEqual(validate_run_row(and_run), [])
        self.assertEqual(validate_diagnose_row(and_diag), [])
        self.assertAlmostEqual(and_run["duration_ms"], 180.0, places=2)
        # 4 total requests: /api/tasks/server?offset=0 vs ?offset=50 -> path dup (1) but NOT exact dup;
        # /api/feature-flags/evaluate?a=1&b=2 (reordered query) -> BOTH path dup and exact dup (1).
        self.assertEqual(and_run["segments"]["http_request_count"], 4)
        self.assertEqual(and_run["segments"]["http_duplicate_request_count"], 2)
        self.assertEqual(and_run["segments"]["http_exact_duplicate_request_count"], 1)
        self.assertEqual(and_run["segments"]["store_write_off_dispatcher_count"], 1)
        self.assertEqual(and_run["segments"]["blocking_call_on_store_dispatcher_count"], 1)
        self.assertEqual(and_run["segments"]["ds_node_updates_count"], 0)
        self.assertEqual(and_run["segments"]["ds_node_creates_count"], 600)
        self.assertEqual(and_run["segments"]["ds_recomp_total_count"], 400)
        self.assertEqual(and_run["segments"]["ds_recomp_redundant_count"], 2)
        self.assertEqual(and_run["segments"]["ds_recomp_max_per_item_count"], 2)
        self.assertEqual(and_diag["extra"]["store_threading_violations"][0]["subject"], "sqlite_read")
        self.assertEqual(and_diag["extra"]["ds_recomp_by_component"][0]["component"], "RaftCopyable")
        self.assertEqual(and_diag["extra"]["http_duplicate_endpoints"][0]["path"], "/api/feature-flags/evaluate")

        ios_frames_xml = (
            "<trace-query-result><node><row><frame-duration fmt='6.5 ms'>6500000</frame-duration></row>"
            "<row><frame-duration fmt='7.5 ms'>7500000</frame-duration></row></node></trace-query-result>"
        )
        ios_run, ios_diag = ios_xctrace.parse_xctrace_exports(
            run_id="ios-v2-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500002",
            build_type="release-dsym",
            scenario="ds_list_scroll",
            device_id="iphone-16",
            device_model="iPhone 16 Pro",
            os_version="ios-18.1",
            refresh_hz=120.0,
            window_ms=4000.0,
            hitches_xml=ios_frames_xml,
            app_log_text=shared_log,
            taken_at="2026-12-04T05:00:05Z",
        )
        self.assertEqual(validate_run_row(ios_run), [])
        self.assertEqual(validate_diagnose_row(ios_diag), [])
        self.assertEqual(ios_run["segments"]["http_exact_duplicate_request_count"], 1)
        self.assertEqual(ios_run["segments"]["store_write_off_dispatcher_count"], 1)
        self.assertEqual(ios_run["segments"]["ds_node_updates_count"], 0)
        self.assertEqual(ios_run["segments"]["ds_node_creates_count"], 600)
        self.assertEqual(ios_run["segments"]["ds_recomp_redundant_count"], 2)
        self.assertEqual(ios_diag["extra"]["ds_recomp_by_component"][0]["component"], "RaftCopyable")

    def test_ios_extracts_first_char_latency_and_global_search_marker_duration(self) -> None:
        first_char_log = (
            '{"tag":"SlockPerf","level":"info","message":"first_char_latency route=kuikly_thread '
            'phase=composer_first_char durationMs=24 duration_ms=24 first_char_p50_ms=22 '
            'first_char_p95_ms=36 key_to_state_ms=4 samples=5"}\n'
        )
        fc_parsed = ios_xctrace.parse_ios_signpost_or_log_markers(app_log_text=first_char_log)
        self.assertEqual(fc_parsed["duration_ms"], 24.0)
        self.assertEqual(fc_parsed["segments"]["first_char_p50_ms"], 22)
        self.assertEqual(fc_parsed["segments"]["first_char_p95_ms"], 36)
        self.assertEqual(fc_parsed["segments"]["key_to_state_ms"], 4)

        search_marker_only_log = (
            '{"tag":"SlockPerf","level":"info","message":"marker route=kuikly_home_search '
            'operation=global_search_typeahead phase=global_search_typeahead event=end '
            'sceneId=kuikly_home_search:none durationMs=187 metadata=network_ms:150,recompose_layout_ms:12"}\n'
            '{"tag":"SlockPerf","level":"info","message":"global_search_typeahead route=kuikly_home_search '
            'phase=global_search_typeahead event=ui_committed durationMs=187 duration_ms=187 '
            'network_ms=150 recompose_layout_ms=12 refresh=true result=ok queryLen=5"}\n'
        )
        gs_parsed = ios_xctrace.parse_ios_signpost_or_log_markers(app_log_text=search_marker_only_log)
        self.assertEqual(gs_parsed["duration_ms"], 187.0)
        self.assertEqual(gs_parsed["segments"]["network_ms"], 150)
        self.assertEqual(gs_parsed["segments"]["recompose_layout_ms"], 12)

    def _make_v2_row(
        self,
        *,
        run_id: str,
        scenario: str,
        fixture_tag: str = "mobile-bench-v1",
        refresh_hz: float = 120.0,
        duration_ms: float | None = None,
        ttfd_ms: float | None = None,
        frame_p95_ms: float | None = None,
        slow_frame_ratio: float | None = None,
        hitch_ms_per_s: float | None = None,
        segments: dict | None = None,
    ) -> dict:
        row = make_run_row(
            run_id=run_id,
            project="raft-android",
            env="staging",
            taken_at="2026-12-04T05:00:05Z",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500002",
            build_type="release-profileable",
            scenario=scenario,
            run_kind="baseline",
            device_id="dev-1",
            device_model="Pixel 9",
            os_version="android-15",
            layout_mode="phone",
            refresh_hz=refresh_hz,
            warm_state="profile_warm",
            fixture_tag=fixture_tag,
            thermal_start="none",
            thermal_end="light",
            duration_ms=duration_ms,
            ttfd_ms=ttfd_ms,
            frame_p95_ms=frame_p95_ms,
            slow_frame_ratio=slow_frame_ratio,
            hitch_ms_per_s=hitch_ms_per_s,
            samples=120,
            valid=True,
            segments=segments or {"frame_count": 120},
            extra={"capture_mode": "perfetto"},
        )
        self.assertEqual(validate_run_row(row), [])
        return row

    def test_scenario_aware_rc_gate_profiles_and_hz_independent_invariants(self) -> None:
        # 1. scroll_gesture profile (tasks_tab_open_and_filter) passes WITHOUT nav_transition_push_*!
        scroll_ok = self._make_v2_row(
            run_id="scr-ok",
            scenario="tasks_tab_open_and_filter",
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            refresh_hz=120.0,
            frame_p95_ms=10.5,
            slow_frame_ratio=0.03,
            segments={
                "frame_count": 120,
                "slow_frames_gt_8_3ms_ratio": 0.04,
                "frozen_frames_gt_700ms_count": 0,
                "http_request_count": 4,
                "http_duplicate_request_count": 0,
                "http_exact_duplicate_request_count": 0,
                "store_write_off_dispatcher_count": 0,
            },
        )
        rep_scr = evaluate_rc_gate([scroll_ok], scenarios=("tasks_tab_open_and_filter",))
        self.assertEqual(rep_scr["status"], "PASS")
        self.assertEqual(rep_scr["groups"][0]["gate_profile"], "scroll_gesture")
        self.assertEqual(rep_scr["groups"][0]["checks"]["frame_p95_ms"], "PASS")
        self.assertEqual(rep_scr["groups"][0]["checks"]["slow_frame_ratio"], "PASS")
        self.assertIn("p95 10.5 ms", format_rc_gate_markdown(rep_scr))

        # scroll_gesture fails on frame_p95_ms > 16.7ms at 120Hz.
        scroll_bad = copy.deepcopy(scroll_ok)
        scroll_bad["run_id"] = "scr-bad"
        scroll_bad["frame_p95_ms"] = 22.0
        rep_scr_bad = evaluate_rc_gate([scroll_bad], scenarios=("tasks_tab_open_and_filter",))
        self.assertEqual(rep_scr_bad["status"], "FAIL")
        self.assertEqual(rep_scr_bad["groups"][0]["checks"]["frame_p95_ms"], "FAIL")

        # 2. cold_start profile gates ttfd_ms (1500 warn / 2000 fail).
        cold_ok = self._make_v2_row(
            run_id="cold-1",
            scenario="cold_start",
            refresh_hz=120.0,
            ttfd_ms=1320.0,
            segments={"frame_count": 30, "slow_frames_gt_8_3ms_ratio": 0.05},
        )
        self.assertEqual(evaluate_rc_gate([cold_ok], scenarios=("cold_start",))["status"], "PASS")
        cold_fail = copy.deepcopy(cold_ok)
        cold_fail["ttfd_ms"] = 2300.0
        self.assertEqual(evaluate_rc_gate([cold_fail], scenarios=("cold_start",))["status"], "FAIL")

        # 3. interaction_latency profile (global_search_typeahead: 300 warn / 600 fail).
        search_ok = self._make_v2_row(
            run_id="srch-1",
            scenario="global_search_typeahead",
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            refresh_hz=120.0,
            duration_ms=220.0,
            segments={"frame_count": 40, "slow_frames_gt_8_3ms_ratio": 0.04},
        )
        self.assertEqual(evaluate_rc_gate([search_ok], scenarios=("global_search_typeahead",))["status"], "PASS")

        # 4. Hz-independent invariants on 15Hz non-hardware emulator:
        #    (a) real >700ms frozen frame MUST FAIL even on 15Hz!
        emu_frozen = self._make_v2_row(
            run_id="emu-fz",
            scenario="tasks_tab_open_and_filter",
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            refresh_hz=15.0,
            frame_p95_ms=80.0,
            slow_frame_ratio=0.40,
            segments={"frame_count": 30, "frozen_frames_gt_700ms_count": 1},
        )
        rep_emu_fz = evaluate_rc_gate([emu_frozen], scenarios=("tasks_tab_open_and_filter",))
        self.assertEqual(rep_emu_fz["status"], "FAIL")
        self.assertEqual(rep_emu_fz["groups"][0]["checks"]["frozen_frames_gt_700ms_count"], "FAIL")

        #    (b) store_write_off_dispatcher MUST FAIL even on 15Hz!
        emu_store = self._make_v2_row(
            run_id="emu-store",
            scenario="global_search_typeahead",
            fixture_tag=LARGE_SERVER_FIXTURE_TAG,
            refresh_hz=15.0,
            duration_ms=250.0,
            segments={"frame_count": 30, "store_write_off_dispatcher_count": 2},
        )
        rep_emu_st = evaluate_rc_gate([emu_store], scenarios=("global_search_typeahead",))
        self.assertEqual(rep_emu_st["status"], "FAIL")
        self.assertEqual(rep_emu_st["groups"][0]["checks"]["store_threading"], "FAIL")
        self.assertIn("2 store-thread err", format_rc_gate_markdown(rep_emu_st))

        #    (c) HTTP exact duplicate storm MUST FAIL!
        http_storm = copy.deepcopy(scroll_ok)
        http_storm["segments"]["http_request_count"] = 11  # type: ignore[index]
        http_storm["segments"]["http_duplicate_request_count"] = 5  # type: ignore[index]
        http_storm["segments"]["http_exact_duplicate_request_count"] = 4  # type: ignore[index]
        rep_http = evaluate_rc_gate([http_storm], scenarios=("tasks_tab_open_and_filter",))
        self.assertEqual(rep_http["status"], "FAIL")
        self.assertEqual(rep_http["groups"][0]["checks"]["http_exact_duplicates"], "FAIL")

        # 5. ds_list_scroll: WARN by default on ds_node_updates_count > 0 (2-week soak), FAIL with strict_ds_recomp=True!
        ds_row = self._make_v2_row(
            run_id="ds-1",
            scenario="ds_list_scroll",
            refresh_hz=120.0,
            frame_p95_ms=9.2,
            slow_frame_ratio=0.02,
            segments={
                "frame_count": 120,
                "slow_frames_gt_8_3ms_ratio": 0.02,
                "ds_node_updates_count": 3,
                "ds_node_creates_count": 600,
                "ds_recomp_total_count": 200,
                "ds_recomp_redundant_count": 3,
            },
        )
        rep_ds_warn = evaluate_rc_gate([ds_row], scenarios=("ds_list_scroll",))
        self.assertEqual(rep_ds_warn["status"], "WARN")
        self.assertEqual(rep_ds_warn["groups"][0]["checks"]["ds_recomposition"], "WARN")
        self.assertIn("DS nodes 3 upd/600 creates", format_rc_gate_markdown(rep_ds_warn))

        rep_ds_strict = evaluate_rc_gate([ds_row], scenarios=("ds_list_scroll",), strict_ds_recomp=True)
        self.assertEqual(rep_ds_strict["status"], "FAIL")
        self.assertEqual(rep_ds_strict["groups"][0]["checks"]["ds_recomposition"], "FAIL")

        # CLI --suite ds + --strict-ds-recomp exits 1 on breach, 0 when clean.
        with tempfile.TemporaryDirectory() as tmp:
            ds_path = Path(tmp) / "ds.jsonl"
            write_jsonl(ds_path, [ds_row], kind="run")
            c_warn, out_warn, _ = self._run_cli(["rc-gate", str(ds_path), "--suite", "ds"])
            self.assertEqual(c_warn, 0)
            self.assertIn("**WARN**", out_warn)
            c_strict, out_strict, _ = self._run_cli(["rc-gate", str(ds_path), "--suite", "ds", "--strict-ds-recomp"])
            self.assertEqual(c_strict, 1)
            self.assertIn("**FAIL**", out_strict)

    def test_triage_diagnostic_bundle_zip_and_cli(self) -> None:
        jsonl_lines = [
            json.dumps(
                {
                    "tsMs": 1733290000100,
                    "tag": "SlockNavTransitionFrames",
                    "message": "nav_transition_frames kind=PUSH outcome=complete from=channel to=thread firstFrameMs=42 durationMs=410 frames=24 jankFrames=10 longestFrameMs=149 p95FrameMs=95",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000200,
                    "tag": "SlockPerf",
                    "message": "frozen_frame route=channel operation=open_channel durationMs=1100 states=scroll",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000210,
                    "tag": "SlockSharedNetwork",
                    "message": "slock_http_execute_start path=https://api.raft.build/api/feature-flags/evaluate method=POST",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000220,
                    "tag": "SlockSharedNetwork",
                    "message": "slock_http_execute_start path=https://api.raft.build/api/feature-flags/evaluate method=POST",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000230,
                    "tag": "SlockSharedNetwork",
                    "message": "slock_http_execute_start path=https://api.raft.build/api/feature-flags/evaluate method=POST",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000240,
                    "tag": "SlockSharedNetwork",
                    "message": "slock_http_execute_start path=https://api.raft.build/api/feature-flags/evaluate method=POST",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000250,
                    "tag": "SlockKuiklyVerify",
                    "message": "store_write_off_dispatcher store=SharedHomeStore thread=main",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000300,
                    "tag": "SlockIme",
                    "message": "ime_animation_end elapsedMs=310 timedOut=true",
                }
            ),
            json.dumps(
                {
                    "tsMs": 1733290000350,
                    "tag": "SlockPerf",
                    "message": "ds_list_scroll ds_node_updates_count=2 ds_node_creates_count=600",
                }
            ),
        ]

        with tempfile.TemporaryDirectory() as tmp:
            zip_path = Path(tmp) / "raft-diagnostics.zip"
            with zipfile.ZipFile(zip_path, "w") as zf:
                zf.writestr("launch-1/raft-diagnostics.jsonl", "\n".join(jsonl_lines) + "\n")
                zf.writestr("raft-diagnostics-summary.txt", "device=Xiaomi 14\n")

            rep = triage_diagnostic_bundle(zip_path, refresh_hz=120.0)
            self.assertEqual(rep["status"], "FAIL")
            self.assertTrue(rep["has_summary_txt"])
            self.assertEqual(rep["nav_transitions"][0]["longest_frame_max_ms"], 149.0)
            self.assertEqual(rep["nav_transitions"][0]["status"], "FAIL")
            self.assertEqual(rep["jank_spikes"]["frozen_gt_700ms_count"], 1)
            self.assertEqual(rep["http_fanout"]["http_request_count"], 4)
            self.assertEqual(rep["http_fanout"]["http_exact_duplicate_request_count"], 3)
            self.assertEqual(rep["http_fanout"]["http_peak_1s_burst"], 4)
            self.assertEqual(rep["store_threading"]["total_violations"], 1)
            self.assertEqual(rep["ime_animations"]["timeout_count"], 1)
            self.assertEqual(rep["ds_recomposition"]["ds_node_updates_count"], 2)

            md = format_triage_markdown(rep)
            self.assertIn("### Mobile Diagnostic Bundle Triage: **FAIL** (120Hz target)", md)
            self.assertIn("channel -> thread", md)
            self.assertIn("/api/feature-flags/evaluate", md)
            self.assertIn("SharedHomeStore", md)

            code, out, _ = self._run_cli(["triage-bundle", str(zip_path), "--format", "json"])
            self.assertEqual(code, 1)
            self.assertEqual(json.loads(out)["status"], "FAIL")

        clean_rep = triage_diagnostic_lines(
            [
                "12-04 05:00:01.000 D SlockNavTransitionFrames: nav_transition_frames kind=PUSH outcome=complete from=channel to=thread firstFrameMs=8 durationMs=210 frames=24 jankFrames=0 longestFrameMs=14 p95FrameMs=10",
                "12-04 05:00:01.100 D SlockPerf: ds_list_scroll ds_node_updates_count=0 ds_node_creates_count=400",
            ],
            refresh_hz=120.0,
        )
        self.assertEqual(clean_rep["status"], "PASS")

    def test_cumulative_ds_nodes_and_ds_node_diffing_and_rc_gate_scoping(self) -> None:
        """Aligns mobile_perf with #6432 RaftModifierCounters cumulative ds_nodes/ds_node logs."""
        # 1. Multi-snapshot cumulative Android logcat (entering ds_list_scroll from home, then leaving).
        logcat = (
            "12-04 07:30:00.100 D SlockPerf: ds_nodes route=home ds_node_updates_count=5 ds_node_creates_count=120\n"
            "12-04 07:30:00.101 D SlockPerf: ds_node component=raftClickable creates=80 updates=3\n"
            "12-04 07:30:00.102 D SlockPerf: ds_node component=raftCopyable creates=40 updates=2\n"
            "12-04 07:30:05.500 D SlockPerf: ds_nodes route=ds_list_scroll ds_node_updates_count=5 ds_node_creates_count=1120\n"
            "12-04 07:30:05.501 D SlockPerf: ds_node component=raftClickable creates=680 updates=3\n"
            "12-04 07:30:05.502 D SlockPerf: ds_node component=raftCopyable creates=240 updates=2\n"
            "12-04 07:30:05.503 D SlockPerf: ds_node component=raftScrollbar creates=200 updates=0\n"
        )
        perfetto_csv = "dur_ms,expected_dur_ms,is_jank\n5.0,8.33,0\n6.0,8.33,0\n7.0,8.33,0\n"
        run, diag = android_perfetto.parse_android_capture(
            run_id="and-ds-nodes-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500003",
            build_type="release-profileable",
            scenario="ds_list_scroll",
            device_id="dev-1",
            device_model="Pixel 8",
            os_version="android-15",
            refresh_hz=120.0,
            perfetto_frame_timeline=perfetto_csv,
            logcat_text=logcat,
            taken_at="2026-12-04T07:30:10Z",
        )
        self.assertEqual(validate_run_row(run), [])
        self.assertEqual(validate_diagnose_row(diag), [])
        self.assertEqual(run["segments"]["ds_node_updates_count"], 0)
        self.assertEqual(run["segments"]["ds_node_creates_count"], 1000)
        self.assertEqual(diag["extra"]["ds_node_counter_mode"], "delta")
        self.assertEqual(
            diag["extra"]["ds_nodes_by_route"],
            [{"route": "ds_list_scroll", "updates": 0, "creates": 1000}],
        )
        by_comp = {c["component"]: c for c in diag["extra"]["ds_node_by_component"]}
        self.assertEqual(by_comp["raftClickable"], {"component": "raftClickable", "creates": 600, "updates": 0})
        self.assertEqual(by_comp["raftCopyable"], {"component": "raftCopyable", "creates": 200, "updates": 0})
        self.assertEqual(by_comp["raftScrollbar"], {"component": "raftScrollbar", "creates": 200, "updates": 0})

        # 2. Counter reset across process restart in a multi-session diagnostic bundle must never go negative.
        multi_session_lines = [
            "12-04 07:30:00.000 D SlockPerf: ds_nodes route=home ds_node_updates_count=2 ds_node_creates_count=100",
            "12-04 07:30:00.001 D SlockPerf: ds_node component=raftClickable creates=100 updates=2",
            "12-04 07:30:04.000 D SlockPerf: ds_nodes route=thread ds_node_updates_count=6 ds_node_creates_count=260",
            "12-04 07:30:04.001 D SlockPerf: ds_node component=raftClickable creates=200 updates=5",
            "12-04 07:30:04.002 D SlockPerf: ds_node component=raftCopyable creates=60 updates=1",
            # App restarted -> cumulative counters reset to smaller values
            "12-04 07:35:00.000 D SlockPerf: ds_nodes route=home ds_node_updates_count=1 ds_node_creates_count=50",
            "12-04 07:35:00.001 D SlockPerf: ds_node component=raftClickable creates=50 updates=1",
        ]
        rep = triage_diagnostic_lines(multi_session_lines, refresh_hz=120.0)
        # Normal interactive session with DS node updates must NOT produce a false WARN.
        self.assertEqual(rep["status"], "PASS")
        ds = rep["ds_recomposition"]
        self.assertEqual(ds["node_counter_mode"], "delta")
        # Step 1 (thread): updates 6-2=4, creates 260-100=160; Step 2 (reset -> home): updates 1, creates 50.
        self.assertEqual(ds["ds_node_updates_count"], 5)
        self.assertEqual(ds["ds_node_creates_count"], 210)
        self.assertEqual(ds["nodes_by_route"][0], {"route": "thread", "updates": 4, "creates": 160})
        self.assertEqual(
            ds["nodes_by_route"][1],
            {"route": "home", "updates": 1, "creates": 50, "counter_reset": True},
        )
        self.assertEqual(ds["node_by_component"][0], {"component": "raftClickable", "creates": 150, "updates": 4})
        md = format_triage_markdown(rep)
        self.assertIn("#### Design System Recomposition & Modifier.Node (delta)", md)
        self.assertIn("| `raftClickable` | 150 | 4 |", md)
        self.assertIn("| `home` (reset) | 1 | 50 |", md)

        # 3. Single ds_nodes snapshot reports mode="single_snapshot" and cumulative route flag.
        single_rep = triage_diagnostic_lines(
            [
                "12-04 07:40:00.000 D SlockPerf: ds_nodes route=home ds_node_updates_count=0 ds_node_creates_count=85",
                "12-04 07:40:00.001 D SlockPerf: ds_node component=raftThemeDecor creates=85 updates=0",
            ],
            refresh_hz=120.0,
        )
        self.assertEqual(single_rep["ds_recomposition"]["node_counter_mode"], "single_snapshot")
        self.assertEqual(single_rep["ds_recomposition"]["ds_node_creates_count"], 85)
        self.assertTrue(single_rep["ds_recomposition"]["nodes_by_route"][0]["cumulative"])

        # 4. rc-gate: interactive scenario (thread_open) with legitimate ds_node_updates_count > 0 stays PASS
        #    unless max_ds_node_updates is explicitly provided, while ds_list_scroll defaults to budget 0.
        thread_row = _make_ab_row(
            scenario="thread_open",
            refresh_hz=120.0,
            samples=60,
            segments={
                "nav_transition_push_longest_frame_max_ms": 14.0,
                "nav_transition_push_jank_ratio": 0.0,
                "slow_frames_gt_8_3ms_ratio": 0.01,
                "ds_node_updates_count": 4,
                "ds_node_creates_count": 160,
            },
        )
        rep_thread = evaluate_rc_gate([thread_row], scenarios=("thread_open",))
        self.assertEqual(rep_thread["status"], "PASS")
        self.assertIsNone(rep_thread["groups"][0]["thresholds"]["max_ds_node_updates"])
        self.assertEqual(rep_thread["groups"][0]["metrics"]["ds_node_updates_count_max"], 4)

        rep_thread_explicit = evaluate_rc_gate(
            [thread_row],
            scenarios=("thread_open",),
            max_ds_node_updates=0,
            strict_ds_recomp=True,
        )
        self.assertEqual(rep_thread_explicit["status"], "FAIL")
        self.assertEqual(rep_thread_explicit["groups"][0]["checks"]["ds_recomposition"], "FAIL")

    def test_ios_xctrace_launch_env_and_jsonl_ds_nodes_parity(self) -> None:
        """Verifies #6439 iOS launch env/args and raft-diagnostics.jsonl ds_nodes/ds_node parity."""
        ds_spec = scenarios.get_scenario("ds_list_scroll")
        self.assertEqual(
            ds_spec.ios_capture["launch_env"],
            {"SLOCK_PERFORMANCE_TRACE_RING_ENABLED": "1"},
        )
        self.assertEqual(
            ds_spec.ios_capture["launch_args"],
            ("-SlockPerformanceTraceRingEnabled", "YES"),
        )

        cmd = ios_xctrace.build_xctrace_record_command(
            "Animation Hitches",
            "/tmp/ds.trace",
            device="iPhone 16 Pro",
            launch_app="build.raft.app",
            launch_env=ios_xctrace.IOS_PERF_TRACE_LAUNCH_ENV,
            launch_args=ios_xctrace.IOS_PERF_TRACE_LAUNCH_ARGS,
        )
        env_idx = cmd.index("--env")
        launch_idx = cmd.index("--launch")
        self.assertLess(env_idx, launch_idx)
        self.assertEqual(cmd[env_idx + 1], "SLOCK_PERFORMANCE_TRACE_RING_ENABLED=1")
        self.assertEqual(cmd[launch_idx:], ["--launch", "--", "build.raft.app", "-SlockPerformanceTraceRingEnabled", "YES"])

        with self.assertRaises(ValueError):
            ios_xctrace.build_xctrace_record_command(
                "Animation Hitches",
                "/tmp/ds.trace",
                attach_target="1234",
                launch_env=ios_xctrace.IOS_PERF_TRACE_LAUNCH_ENV,
            )

        ios_frames_xml = (
            "<trace-query-result><node><row><frame-duration fmt='6.5 ms'>6500000</frame-duration></row>"
            "<row><frame-duration fmt='7.5 ms'>7500000</frame-duration></row></node></trace-query-result>"
        )
        ios_jsonl = "\n".join(
            [
                json.dumps(
                    {
                        "tsMs": 1733300000100,
                        "level": "info",
                        "tag": "SlockPerf",
                        "message": "ds_nodes route=compose_home ds_node_updates_count=2 ds_node_creates_count=90",
                    }
                ),
                json.dumps(
                    {
                        "tsMs": 1733300000101,
                        "level": "info",
                        "tag": "SlockPerf",
                        "message": "ds_node component=raftClickable creates=60 updates=2",
                    }
                ),
                json.dumps(
                    {
                        "tsMs": 1733300005500,
                        "level": "info",
                        "tag": "SlockPerf",
                        "message": "ds_nodes route=ds_list_scroll ds_node_updates_count=2 ds_node_creates_count=1090",
                    }
                ),
                json.dumps(
                    {
                        "tsMs": 1733300005501,
                        "level": "info",
                        "tag": "SlockPerf",
                        "message": "ds_node component=raftClickable creates=660 updates=2",
                    }
                ),
                json.dumps(
                    {
                        "tsMs": 1733300005502,
                        "level": "info",
                        "tag": "SlockPerf",
                        "message": "ds_node component=raftCopyable creates=200 updates=0",
                    }
                ),
                json.dumps(
                    {
                        "tsMs": 1733300005503,
                        "level": "info",
                        "tag": "SlockPerf",
                        "message": "ds_node component=raftScrollbar creates=200 updates=0",
                    }
                ),
            ]
        )
        ios_run, ios_diag = ios_xctrace.parse_xctrace_exports(
            run_id="ios-ds-nodes-1",
            commit_sha="0123456789abcdef0123456789abcdef01234567",
            app_version="1.35.0",
            app_build="13500004",
            build_type="release-dsym",
            scenario="ds_list_scroll",
            device_id="ios-dev-1",
            device_model="iPhone 16 Pro",
            os_version="ios-18.3",
            refresh_hz=120.0,
            window_ms=4000.0,
            hitches_xml=ios_frames_xml,
            app_log_text=ios_jsonl,
            taken_at="2026-12-04T08:25:00Z",
        )
        self.assertEqual(validate_run_row(ios_run), [])
        self.assertEqual(validate_diagnose_row(ios_diag), [])
        self.assertEqual(ios_run["segments"]["ds_node_updates_count"], 0)
        self.assertEqual(ios_run["segments"]["ds_node_creates_count"], 1000)
        self.assertEqual(ios_diag["extra"]["ds_node_counter_mode"], "delta")
        self.assertEqual(
            ios_diag["extra"]["ds_nodes_by_route"],
            [{"route": "ds_list_scroll", "updates": 0, "creates": 1000}],
        )
        by_comp = {c["component"]: c for c in ios_diag["extra"]["ds_node_by_component"]}
        self.assertEqual(by_comp["raftClickable"], {"component": "raftClickable", "creates": 600, "updates": 0})
        self.assertEqual(by_comp["raftCopyable"], {"component": "raftCopyable", "creates": 200, "updates": 0})
        self.assertEqual(by_comp["raftScrollbar"], {"component": "raftScrollbar", "creates": 200, "updates": 0})

    def test_rejects_debug_and_non_r8_builds_in_schema_and_rc_gate(self) -> None:
        """SOP §6.2 #10 (#proj-mobile:#552): schema and rc-gate fail closed on Debug/non-R8 builds."""
        for bad_bt in ("alpha-non-r8", "non_r8", "no-r8-profileable", "unoptimized-release"):
            row = _make_ab_row(build_type=bad_bt)
            errors = validate_run_row(row)
            self.assertTrue(
                any("debug/non-r8" in e.lower() for e in errors),
                f"expected schema reject for build_type={bad_bt!r}, got {errors}",
            )

        # extra.configuration="Debug" (e.g. from ios-simulator-app.yml Debug metadata.json)
        debug_cfg_row = _make_ab_row(build_type="release-dsym")
        debug_cfg_row["extra"] = {"configuration": "Debug"}
        self.assertTrue(any("configuration" in e for e in validate_run_row(debug_cfg_row)))

        # extra.optimized=False / extra.r8_enabled=False (e.g. android-alpha.yml optimized=false)
        non_r8_extra_row = _make_ab_row(build_type="release-profileable")
        non_r8_extra_row["extra"] = {"optimized": False}
        self.assertTrue(any("optimized" in e for e in validate_run_row(non_r8_extra_row)))

        # rc-gate fails closed even when fed Debug / non-R8 JSONL directly
        ios_debug = TestRcGate()._make_rc_row(project="raft-ios", refresh_hz=60.0)
        ios_debug["build_type"] = "debug-simulator"
        rep_ios_debug = evaluate_rc_gate([ios_debug])
        self.assertEqual(rep_ios_debug["status"], "FAIL")
        self.assertEqual(rep_ios_debug["groups"][0]["checks"]["build_optimization"], "FAIL")

        ios_debug_meta = TestRcGate()._make_rc_row(project="raft-ios", refresh_hz=60.0)
        ios_debug_meta["extra"] = {"configuration": "Debug"}
        rep_ios_meta = evaluate_rc_gate([ios_debug_meta])
        self.assertEqual(rep_ios_meta["status"], "FAIL")
        self.assertEqual(rep_ios_meta["groups"][0]["checks"]["build_optimization"], "FAIL")

        android_non_r8 = TestRcGate()._make_rc_row(project="raft-android", refresh_hz=120.0)
        android_non_r8["build_type"] = "alpha-non-r8"
        rep_android_non_r8 = evaluate_rc_gate([android_non_r8])
        self.assertEqual(rep_android_non_r8["status"], "FAIL")
        self.assertEqual(rep_android_non_r8["groups"][0]["checks"]["build_optimization"], "FAIL")

        # Release Simulator with extra.configuration="Release" passes cleanly
        ios_release = TestRcGate()._make_rc_row(project="raft-ios", refresh_hz=60.0)
        ios_release["extra"] = {"configuration": "Release"}
        self.assertEqual(validate_run_row(ios_release), [])
        rep_ios_rel = evaluate_rc_gate([ios_release])
        self.assertEqual(rep_ios_rel["status"], "PASS")
        self.assertEqual(rep_ios_rel["groups"][0]["checks"]["build_optimization"], "PASS")


if __name__ == "__main__":
    unittest.main()
