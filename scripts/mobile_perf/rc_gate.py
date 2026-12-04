"""Pre-release RC performance gate evaluator for ``mobile_perf`` JSONL runs.

Evaluates ``thread_open`` and ``channel_switch`` push-transition metrics captured on
large-server fixtures (``mobile-bench-large-v1`` or a transitional staging server
baseline) against refresh-rate-aware thresholds from ``docs/mobile-release-sop.md``
§6.2 item 10:

- High-refresh tier (``refresh_hz >= 90``):
  - ``segments.nav_transition_push_longest_frame_max_ms``: ``> 50ms`` FAIL, ``> 33ms`` WARN
  - ``segments.nav_transition_push_jank_ratio``: ``> 0.25`` FAIL, ``> 0.15`` WARN
  - Fixed-budget slow-frame trend metric: ``segments.slow_frames_gt_8_3ms_ratio``
- Standard-refresh tier (``refresh_hz < 90``):
  - ``segments.nav_transition_push_longest_frame_max_ms``: ``> 66ms`` FAIL, ``> 50ms`` WARN
  - ``segments.nav_transition_push_jank_ratio``: ``> 0.25`` FAIL, ``> 0.15`` WARN
  - Fixed-budget slow-frame trend metric: ``segments.slow_frames_gt_16_7ms_ratio``

Pure Python 3.10+ stdlib; zero third-party dependencies.
"""

from __future__ import annotations

import math
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from typing import Any

from .ab_verdict import classify_thermal_status
from .scenarios import LARGE_SERVER_FIXTURE_TAG, SCENARIOS
from .schema import unoptimized_build_reason

RC_GATE_DEFAULT_SCENARIOS: tuple[str, ...] = ("thread_open", "channel_switch")
MIN_HARDWARE_REFRESH_HZ: float = 55.0
HIGH_REFRESH_MIN_HZ: float = 90.0

HIGH_HZ_LONGEST_FRAME_WARN_MS: float = 33.0
HIGH_HZ_LONGEST_FRAME_FAIL_MS: float = 50.0
STD_HZ_LONGEST_FRAME_WARN_MS: float = 50.0
STD_HZ_LONGEST_FRAME_FAIL_MS: float = 66.0

HIGH_HZ_SCROLL_P95_WARN_MS: float = 12.0
HIGH_HZ_SCROLL_P95_FAIL_MS: float = 16.7
STD_HZ_SCROLL_P95_WARN_MS: float = 16.7
STD_HZ_SCROLL_P95_FAIL_MS: float = 25.0

SCROLL_SLOW_FRAME_RATIO_WARN: float = 0.05
SCROLL_SLOW_FRAME_RATIO_FAIL: float = 0.10

PUSH_JANK_RATIO_WARN: float = 0.15
PUSH_JANK_RATIO_FAIL: float = 0.25
SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA: float = 0.05
APPLE_HIG_HITCH_WARN_MS_PER_S: float = 5.0
APPLE_HIG_HITCH_FAIL_MS_PER_S: float = 10.0
DEFAULT_HTTP_EXACT_DUP_WARN: int = 0
DEFAULT_HTTP_EXACT_DUP_FAIL: int = 2
DEFAULT_DS_REDUNDANT_RECOMP_FAIL: int = 0
DEFAULT_DS_NODE_UPDATES_LIMIT: int = 0
_FLOAT_EPSILON: float = 1e-9


@dataclass(frozen=True)
class RcGateThresholds:
    """Refresh-rate-tier thresholds for one RC performance gate evaluation."""

    tier: str
    longest_frame_warn_ms: float
    longest_frame_fail_ms: float
    jank_ratio_warn: float
    jank_ratio_fail: float
    slow_frame_segment_key: str
    scroll_p95_warn_ms: float = STD_HZ_SCROLL_P95_WARN_MS
    scroll_p95_fail_ms: float = STD_HZ_SCROLL_P95_FAIL_MS
    scroll_slow_ratio_warn: float = SCROLL_SLOW_FRAME_RATIO_WARN
    scroll_slow_ratio_fail: float = SCROLL_SLOW_FRAME_RATIO_FAIL
    slow_frame_regression_warn_delta: float = SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA
    qualifies_for_rc_signoff: bool = True


HIGH_HZ_THRESHOLDS = RcGateThresholds(
    tier="high_hz",
    longest_frame_warn_ms=HIGH_HZ_LONGEST_FRAME_WARN_MS,
    longest_frame_fail_ms=HIGH_HZ_LONGEST_FRAME_FAIL_MS,
    jank_ratio_warn=PUSH_JANK_RATIO_WARN,
    jank_ratio_fail=PUSH_JANK_RATIO_FAIL,
    slow_frame_segment_key="slow_frames_gt_8_3ms_ratio",
    scroll_p95_warn_ms=HIGH_HZ_SCROLL_P95_WARN_MS,
    scroll_p95_fail_ms=HIGH_HZ_SCROLL_P95_FAIL_MS,
    qualifies_for_rc_signoff=True,
)

STD_HZ_THRESHOLDS = RcGateThresholds(
    tier="60hz",
    longest_frame_warn_ms=STD_HZ_LONGEST_FRAME_WARN_MS,
    longest_frame_fail_ms=STD_HZ_LONGEST_FRAME_FAIL_MS,
    jank_ratio_warn=PUSH_JANK_RATIO_WARN,
    jank_ratio_fail=PUSH_JANK_RATIO_FAIL,
    slow_frame_segment_key="slow_frames_gt_16_7ms_ratio",
    scroll_p95_warn_ms=STD_HZ_SCROLL_P95_WARN_MS,
    scroll_p95_fail_ms=STD_HZ_SCROLL_P95_FAIL_MS,
    qualifies_for_rc_signoff=True,
)

NON_HARDWARE_THRESHOLDS = RcGateThresholds(
    tier="non_hardware",
    longest_frame_warn_ms=STD_HZ_LONGEST_FRAME_WARN_MS,
    longest_frame_fail_ms=STD_HZ_LONGEST_FRAME_FAIL_MS,
    jank_ratio_warn=PUSH_JANK_RATIO_WARN,
    jank_ratio_fail=PUSH_JANK_RATIO_FAIL,
    slow_frame_segment_key="slow_frames_gt_16_7ms_ratio",
    scroll_p95_warn_ms=STD_HZ_SCROLL_P95_WARN_MS,
    scroll_p95_fail_ms=STD_HZ_SCROLL_P95_FAIL_MS,
    qualifies_for_rc_signoff=False,
)


def _finite_float(value: Any) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    f = float(value)
    return f if math.isfinite(f) else None


def _clean_str(value: Any, fallback: str = "unknown") -> str:
    if not isinstance(value, str):
        return fallback
    cleaned = value.strip()
    return cleaned if cleaned else fallback


def _median(values: Sequence[float]) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    mid = len(ordered) // 2
    if len(ordered) % 2 == 1:
        return ordered[mid]
    return (ordered[mid - 1] + ordered[mid]) / 2.0


def _raw_segment_value(row: Mapping[str, Any], key: str) -> tuple[bool, Any]:
    segments = row.get("segments")
    if not isinstance(segments, Mapping) or key not in segments:
        return False, None
    val = segments.get(key)
    if val is None:
        return False, None
    return True, val


def _extract_positive_ms(row: Mapping[str, Any], key: str) -> tuple[str, float | None]:
    """Return ``("ok", float)``, ``("missing", None)``, or ``("invalid", None)``."""
    present, raw = _raw_segment_value(row, key)
    if not present:
        return "missing", None
    val = _finite_float(raw)
    if val is None or val <= 0.0:
        return "invalid", None
    return "ok", val


def _extract_unit_ratio(row: Mapping[str, Any], key: str) -> tuple[str, float | None]:
    """Return ``("ok", float)`` in ``[0.0, 1.0]``, ``("missing", None)``, or ``("invalid", None)``."""
    present, raw = _raw_segment_value(row, key)
    if not present:
        return "missing", None
    val = _finite_float(raw)
    if val is None or val < 0.0 or val > 1.0:
        return "invalid", None
    return "ok", val


def _extract_non_negative_int(row: Mapping[str, Any], key: str) -> tuple[str, int | None]:
    """Return ``("ok", int)`` >= 0, ``("missing", None)``, or ``("invalid", None)``."""
    present, raw = _raw_segment_value(row, key)
    if not present:
        return "missing", None
    if isinstance(raw, bool) or not isinstance(raw, int) or raw < 0:
        return "invalid", None
    return "ok", raw


def _extract_non_negative_top_level(row: Mapping[str, Any], key: str) -> tuple[str, float | None]:
    """Return ``("ok", float)`` >= 0, ``("missing", None)``, or ``("invalid", None)``."""
    if key not in row or row.get(key) is None:
        return "missing", None
    val = _finite_float(row.get(key))
    if val is None or val < 0.0:
        return "invalid", None
    return "ok", val


def _extract_positive_top_level(row: Mapping[str, Any], key: str) -> tuple[str, float | None]:
    """Return ``("ok", float)`` > 0, ``("missing", None)``, or ``("invalid", None)``."""
    if key not in row or row.get(key) is None:
        return "missing", None
    val = _finite_float(row.get(key))
    if val is None or val <= 0.0:
        return "invalid", None
    return "ok", val


def _extract_unit_top_level(row: Mapping[str, Any], key: str) -> tuple[str, float | None]:
    """Return ``("ok", float)`` in ``[0, 1]``, ``("missing", None)``, or ``("invalid", None)``."""
    if key not in row or row.get(key) is None:
        return "missing", None
    val = _finite_float(row.get(key))
    if val is None or val < 0.0 or val > 1.0:
        return "invalid", None
    return "ok", val


def _scenario_gate_profile(scenario: str) -> str:
    spec = SCENARIOS.get(scenario)
    return spec.gate_profile if spec is not None else "nav_push"


def thresholds_for_refresh_hz(refresh_hz: float) -> RcGateThresholds:
    """Return the RC gate thresholds for a capture's display refresh rate.

    Displays below ``MIN_HARDWARE_REFRESH_HZ`` (55Hz, e.g. 15Hz/30Hz cloud
    software renderers) map to ``NON_HARDWARE_THRESHOLDS`` so they are never
    misleadingly judged against 60Hz hardware ceilings.
    """
    hz = _finite_float(refresh_hz)
    if hz is None or hz <= 0.0:
        raise ValueError(f"refresh_hz must be a finite positive number, got {refresh_hz!r}")
    if hz < MIN_HARDWARE_REFRESH_HZ:
        return NON_HARDWARE_THRESHOLDS
    return HIGH_HZ_THRESHOLDS if hz >= HIGH_REFRESH_MIN_HZ else STD_HZ_THRESHOLDS


def _severity_rank(status: str) -> int:
    return {"SKIP": 0, "PASS": 0, "WARN": 1, "INCONCLUSIVE": 2, "FAIL": 3}.get(status, 3)


def _worst_status(*statuses: str) -> str:
    return max(statuses, key=_severity_rank) if statuses else "FAIL"


def _filter_rows(
    rows: Sequence[Mapping[str, Any]],
    *,
    target_scenarios: frozenset[str],
    filter_thermal: bool,
) -> tuple[list[Mapping[str, Any]], dict[str, Any]]:
    kept: list[Mapping[str, Any]] = []
    invalid_runs: list[str] = []
    thermal_excluded: list[str] = []
    thermal_unverified: list[str] = []
    bad_refresh_runs: list[str] = []

    for idx, row in enumerate(rows):
        if not isinstance(row, Mapping):
            continue
        scenario = row.get("scenario")
        if not isinstance(scenario, str) or scenario not in target_scenarios:
            continue
        run_id = _clean_str(row.get("run_id"), fallback=f"row-{idx}")
        # Classify thermal BEFORE the `valid` check because parse_android_capture /
        # parse_xctrace_exports mark thermally throttled rows with valid=False.
        thermal_status, _ = classify_thermal_status(row.get("thermal_start"), row.get("thermal_end"))
        if thermal_status == "throttled" and (filter_thermal or row.get("valid") is not True):
            thermal_excluded.append(run_id)
            continue
        if row.get("valid") is not True:
            invalid_runs.append(run_id)
            continue
        refresh_hz = _finite_float(row.get("refresh_hz"))
        if refresh_hz is None or refresh_hz <= 0.0:
            bad_refresh_runs.append(run_id)
            continue
        if thermal_status == "unverified":
            thermal_unverified.append(run_id)
        kept.append(row)

    meta = {
        "invalid_run_count": len(invalid_runs),
        "invalid_runs": invalid_runs,
        "thermal_excluded_count": len(thermal_excluded),
        "thermal_excluded_runs": thermal_excluded,
        "thermal_unverified_count": len(thermal_unverified),
        "thermal_unverified_runs": thermal_unverified,
        "bad_refresh_run_count": len(bad_refresh_runs),
        "bad_refresh_runs": bad_refresh_runs,
    }
    return kept, meta


def evaluate_rc_gate(
    rows: Sequence[Mapping[str, Any]],
    *,
    baseline_rows: Sequence[Mapping[str, Any]] | None = None,
    scenarios: Sequence[str] = RC_GATE_DEFAULT_SCENARIOS,
    require_scenarios: Sequence[str] | None = None,
    min_runs: int = 1,
    require_large_fixture: bool = False,
    filter_thermal: bool = True,
    strict_thermal: bool = False,
    slow_frame_regression_warn_delta: float = SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA,
    max_http_requests: int | None = None,
    max_http_exact_duplicates: int | None = None,
    max_ds_redundant_recomp: int = DEFAULT_DS_REDUNDANT_RECOMP_FAIL,
    max_ds_recomp_per_item: int | None = None,
    max_ds_node_updates: int | None = None,
    max_ds_node_creates: int | None = None,
    strict_ds_recomp: bool = False,
) -> dict[str, Any]:
    """Evaluate scenario-aware RC pre-release performance gate across ``mobile_runs`` rows.

    Returns a JSON-serializable report with top-level ``status`` (``PASS`` /
    ``WARN`` / ``INCONCLUSIVE`` / ``FAIL``), per-group evaluations keyed by
    ``(project, scenario, refresh_tier)``, thermal/hygiene metadata, and
    actionable ``reasons``.
    """
    if isinstance(min_runs, bool) or not isinstance(min_runs, int) or min_runs < 1:
        raise ValueError(f"min_runs must be an integer >= 1, got {min_runs!r}")
    for opt_name, opt_val in (
        ("max_http_requests", max_http_requests),
        ("max_http_exact_duplicates", max_http_exact_duplicates),
        ("max_ds_redundant_recomp", max_ds_redundant_recomp),
        ("max_ds_recomp_per_item", max_ds_recomp_per_item),
        ("max_ds_node_updates", max_ds_node_updates),
        ("max_ds_node_creates", max_ds_node_creates),
    ):
        if opt_val is not None and (isinstance(opt_val, bool) or not isinstance(opt_val, int) or opt_val < 0):
            raise ValueError(f"{opt_name} must be an integer >= 0, got {opt_val!r}")
    delta_limit = _finite_float(slow_frame_regression_warn_delta)
    if delta_limit is None or delta_limit < 0.0:
        raise ValueError(
            f"slow_frame_regression_warn_delta must be finite and >= 0, got {slow_frame_regression_warn_delta!r}"
        )

    target_scenarios = frozenset(scenarios)
    if not target_scenarios:
        raise ValueError("scenarios must be non-empty")

    required_set = frozenset(require_scenarios or ())
    unknown_required = required_set - target_scenarios
    if unknown_required:
        raise ValueError(
            f"require_scenarios contains scenario(s) outside evaluated scenarios: {sorted(unknown_required)}"
        )

    kept_rows, hygiene = _filter_rows(rows, target_scenarios=target_scenarios, filter_thermal=filter_thermal)

    baseline_supplied = baseline_rows is not None
    baseline_slow_medians: dict[tuple[str, str, str], float] = {}
    baseline_corrupt_ratio_count = 0
    if baseline_rows:
        kept_base, _ = _filter_rows(baseline_rows, target_scenarios=target_scenarios, filter_thermal=filter_thermal)
        base_buckets: dict[tuple[str, str, str], list[float]] = {}
        for row in kept_base:
            project = _clean_str(row.get("project"), fallback="unknown")
            scenario = str(row["scenario"])
            thresh = thresholds_for_refresh_hz(float(row["refresh_hz"]))
            state, val = _extract_unit_ratio(row, thresh.slow_frame_segment_key)
            if state == "ok" and val is not None:
                base_buckets.setdefault((project, scenario, thresh.tier), []).append(val)
            elif state == "invalid":
                baseline_corrupt_ratio_count += 1
        for key, vals in base_buckets.items():
            med = _median(vals)
            if med is not None:
                baseline_slow_medians[key] = med

    hygiene["baseline_corrupt_ratio_count"] = baseline_corrupt_ratio_count

    grouped_rows: dict[tuple[str, str, str], list[Mapping[str, Any]]] = {}
    for row in kept_rows:
        project = _clean_str(row.get("project"), fallback="unknown")
        scenario = str(row["scenario"])
        thresh = thresholds_for_refresh_hz(float(row["refresh_hz"]))
        grouped_rows.setdefault((project, scenario, thresh.tier), []).append(row)

    reasons: list[str] = []
    if hygiene["bad_refresh_run_count"] > 0:
        reasons.append(f"dropped {hygiene['bad_refresh_run_count']} run(s) with missing/invalid refresh_hz")
    if hygiene["invalid_run_count"] > 0:
        reasons.append(f"excluded {hygiene['invalid_run_count']} run(s) with valid != true")
    if hygiene["thermal_excluded_count"] > 0:
        reasons.append(f"excluded {hygiene['thermal_excluded_count']} thermally throttled run(s)")
    if hygiene["thermal_unverified_count"] > 0:
        reasons.append(
            f"{hygiene['thermal_unverified_count']} run(s) had unverified thermal telemetry"
            + (" (strict_thermal fail)" if strict_thermal else "")
        )
    if baseline_corrupt_ratio_count > 0:
        reasons.append(f"ignored {baseline_corrupt_ratio_count} corrupt baseline slow-frame ratio value(s) outside [0, 1]")

    groups_out: list[dict[str, Any]] = []
    present_scenarios_by_project: dict[str, set[str]] = {}

    for key in sorted(grouped_rows.keys()):
        project, scenario, tier = key
        present_scenarios_by_project.setdefault(project, set()).add(scenario)
        g_rows = grouped_rows[key]
        thresh = (
            HIGH_HZ_THRESHOLDS
            if tier == "high_hz"
            else STD_HZ_THRESHOLDS
            if tier == "60hz"
            else NON_HARDWARE_THRESHOLDS
        )
        refresh_rates = sorted({round(float(r["refresh_hz"]), 2) for r in g_rows})
        fixtures = sorted({_clean_str(r.get("fixture_tag"), fallback="unknown") for r in g_rows})
        versions = sorted(
            {
                f"{_clean_str(r.get('app_version'), fallback='?')} ({_clean_str(r.get('app_build'), fallback='?')})"
                for r in g_rows
            }
        )

        spec = SCENARIOS.get(scenario)
        gate_profile = _scenario_gate_profile(scenario)
        longest_vals: list[float] = []
        longest_invalid = 0
        jank_vals: list[float] = []
        jank_invalid = 0
        frame_p95_vals: list[float] = []
        frame_p95_invalid = 0
        scroll_slow_vals: list[float] = []
        scroll_slow_invalid = 0
        ttfd_vals: list[float] = []
        ttfd_invalid = 0
        duration_vals: list[float] = []
        duration_invalid = 0
        slow_vals: list[float] = []
        slow_invalid = 0
        frozen_vals: list[int] = []
        frozen_invalid = 0
        severe_100_vals: list[int] = []
        severe_100_invalid = 0
        hitch_vals: list[float] = []
        hitch_invalid = 0
        http_req_vals: list[int] = []
        http_dup_vals: list[int] = []
        http_exact_dup_vals: list[int] = []
        http_invalid = 0
        store_write_vals: list[int] = []
        store_blocking_vals: list[int] = []
        store_invalid = 0
        ds_total_vals: list[int] = []
        ds_redundant_vals: list[int] = []
        ds_max_item_vals: list[int] = []
        ds_node_updates_vals: list[int] = []
        ds_node_creates_vals: list[int] = []
        ds_invalid = 0

        for r in g_rows:
            l_state, l_val = _extract_positive_ms(r, "nav_transition_push_longest_frame_max_ms")
            if l_state == "ok" and l_val is not None:
                longest_vals.append(l_val)
            elif l_state == "invalid":
                longest_invalid += 1

            j_state, j_val = _extract_unit_ratio(r, "nav_transition_push_jank_ratio")
            if j_state == "ok" and j_val is not None:
                jank_vals.append(j_val)
            elif j_state == "invalid":
                jank_invalid += 1

            p95_state, p95_val = _extract_positive_top_level(r, "frame_p95_ms")
            if p95_state == "ok" and p95_val is not None:
                frame_p95_vals.append(p95_val)
            elif p95_state == "invalid":
                frame_p95_invalid += 1

            sr_state, sr_val = _extract_unit_top_level(r, "slow_frame_ratio")
            if sr_state == "ok" and sr_val is not None:
                scroll_slow_vals.append(sr_val)
            elif sr_state == "invalid":
                scroll_slow_invalid += 1

            ttfd_state, ttfd_val = _extract_positive_top_level(r, "ttfd_ms")
            if ttfd_state == "ok" and ttfd_val is not None:
                ttfd_vals.append(ttfd_val)
            elif ttfd_state == "invalid":
                ttfd_invalid += 1

            dur_state, dur_val = _extract_positive_top_level(r, "duration_ms")
            if dur_state == "ok" and dur_val is not None:
                duration_vals.append(dur_val)
            elif dur_state == "invalid":
                duration_invalid += 1

            s_state, s_val = _extract_unit_ratio(r, thresh.slow_frame_segment_key)
            if s_state == "ok" and s_val is not None:
                slow_vals.append(s_val)
            elif s_state == "invalid":
                slow_invalid += 1

            f_state, f_val = _extract_non_negative_int(r, "frozen_frames_gt_700ms_count")
            if f_state == "ok" and f_val is not None:
                frozen_vals.append(f_val)
            elif f_state == "invalid":
                frozen_invalid += 1

            sev_state, sev_val = _extract_non_negative_int(r, "slow_frames_gt_100ms_count")
            if sev_state == "ok" and sev_val is not None:
                severe_100_vals.append(sev_val)
            elif sev_state == "invalid":
                severe_100_invalid += 1

            h_state, h_val = _extract_non_negative_top_level(r, "hitch_ms_per_s")
            if h_state == "ok" and h_val is not None:
                hitch_vals.append(h_val)
            elif h_state == "invalid":
                hitch_invalid += 1

            hr_state, hr_val = _extract_non_negative_int(r, "http_request_count")
            hd_state, hd_val = _extract_non_negative_int(r, "http_duplicate_request_count")
            he_state, he_val = _extract_non_negative_int(r, "http_exact_duplicate_request_count")
            row_http_invalid = (
                hr_state == "invalid"
                or hd_state == "invalid"
                or he_state == "invalid"
                or (hr_state == "ok" and hd_state == "ok" and hr_val is not None and hd_val is not None and hd_val > hr_val)
                or (hr_state == "ok" and he_state == "ok" and hr_val is not None and he_val is not None and he_val > hr_val)
                or (hd_state == "ok" and he_state == "ok" and hd_val is not None and he_val is not None and he_val > hd_val)
                or (hr_state == "missing" and hd_state == "ok" and hd_val is not None and hd_val > 0)
                or (hr_state == "missing" and he_state == "ok" and he_val is not None and he_val > 0)
            )
            if row_http_invalid:
                http_invalid += 1
            else:
                if hr_state == "ok" and hr_val is not None:
                    http_req_vals.append(hr_val)
                if hd_state == "ok" and hd_val is not None:
                    http_dup_vals.append(hd_val)
                if he_state == "ok" and he_val is not None:
                    http_exact_dup_vals.append(he_val)

            sw_state, sw_val = _extract_non_negative_int(r, "store_write_off_dispatcher_count")
            sb_state, sb_val = _extract_non_negative_int(r, "blocking_call_on_store_dispatcher_count")
            if sw_state == "invalid" or sb_state == "invalid":
                store_invalid += 1
            else:
                if sw_state == "ok" and sw_val is not None:
                    store_write_vals.append(sw_val)
                if sb_state == "ok" and sb_val is not None:
                    store_blocking_vals.append(sb_val)

            dt_state, dt_val = _extract_non_negative_int(r, "ds_recomp_total_count")
            dr_state, dr_val = _extract_non_negative_int(r, "ds_recomp_redundant_count")
            dm_state, dm_val = _extract_non_negative_int(r, "ds_recomp_max_per_item_count")
            dnu_state, dnu_val = _extract_non_negative_int(r, "ds_node_updates_count")
            dnc_state, dnc_val = _extract_non_negative_int(r, "ds_node_creates_count")
            row_ds_invalid = (
                dt_state == "invalid"
                or dr_state == "invalid"
                or dm_state == "invalid"
                or dnu_state == "invalid"
                or dnc_state == "invalid"
                or (dt_state == "ok" and dr_state == "ok" and dt_val is not None and dr_val is not None and dr_val > dt_val)
                or (dt_state == "ok" and dm_state == "ok" and dt_val is not None and dm_val is not None and dm_val > dt_val)
            )
            if row_ds_invalid:
                ds_invalid += 1
            else:
                if dt_state == "ok" and dt_val is not None:
                    ds_total_vals.append(dt_val)
                if dr_state == "ok" and dr_val is not None:
                    ds_redundant_vals.append(dr_val)
                if dm_state == "ok" and dm_val is not None:
                    ds_max_item_vals.append(dm_val)
                if dnu_state == "ok" and dnu_val is not None:
                    ds_node_updates_vals.append(dnu_val)
                if dnc_state == "ok" and dnc_val is not None:
                    ds_node_creates_vals.append(dnc_val)

        longest_max = max(longest_vals) if longest_vals else None
        longest_median = _median(longest_vals)
        jank_max = max(jank_vals) if jank_vals else None
        jank_median = _median(jank_vals)
        frame_p95_max = max(frame_p95_vals) if frame_p95_vals else None
        frame_p95_median = _median(frame_p95_vals)
        scroll_slow_max = max(scroll_slow_vals) if scroll_slow_vals else None
        scroll_slow_median = _median(scroll_slow_vals)
        ttfd_max = max(ttfd_vals) if ttfd_vals else None
        ttfd_median = _median(ttfd_vals)
        duration_max = max(duration_vals) if duration_vals else None
        duration_median = _median(duration_vals)
        slow_median = _median(slow_vals)
        base_slow = baseline_slow_medians.get(key)
        slow_delta = (slow_median - base_slow) if (slow_median is not None and base_slow is not None) else None
        frozen_max = max(frozen_vals) if frozen_vals else None
        frozen_total = sum(frozen_vals) if frozen_vals else None
        severe_100_max = max(severe_100_vals) if severe_100_vals else None
        hitch_max = max(hitch_vals) if hitch_vals else None
        hitch_median = _median(hitch_vals)
        http_req_max = max(http_req_vals) if http_req_vals else None
        http_req_median = _median([float(v) for v in http_req_vals]) if http_req_vals else None
        http_dup_max = max(http_dup_vals) if http_dup_vals else None
        http_exact_dup_max = max(http_exact_dup_vals) if http_exact_dup_vals else None
        store_write_total = sum(store_write_vals) if store_write_vals else None
        store_blocking_total = sum(store_blocking_vals) if store_blocking_vals else None
        ds_total_max = max(ds_total_vals) if ds_total_vals else None
        ds_redundant_max = max(ds_redundant_vals) if ds_redundant_vals else None
        ds_max_item_max = max(ds_max_item_vals) if ds_max_item_vals else None
        ds_node_updates_max = max(ds_node_updates_vals) if ds_node_updates_vals else None
        ds_node_creates_max = max(ds_node_creates_vals) if ds_node_creates_vals else None

        dur_warn_ms = spec.duration_warn_ms if (spec and spec.duration_warn_ms is not None) else (1500.0 if gate_profile == "cold_start" else 500.0)
        dur_fail_ms = spec.duration_fail_ms if (spec and spec.duration_fail_ms is not None) else (2000.0 if gate_profile == "cold_start" else 1000.0)
        http_warn_budget = max_http_requests if max_http_requests is not None else (spec.http_request_warn_budget if spec else None)
        http_fail_budget = max_http_requests if max_http_requests is not None else (spec.http_request_fail_budget if spec else None)

        group_reasons: list[str] = []
        checks: dict[str, str] = {}
        is_hardware_display = thresh.qualifies_for_rc_signoff

        # SOP §6.2 #10 (#proj-mobile:#552): rc-gate never accepts Debug or non-R8 builds.
        unopt_reasons: list[str] = []
        for r in g_rows:
            reason = unoptimized_build_reason(r)
            if reason is not None:
                run_id = _clean_str(r.get("run_id"), fallback="unknown")
                unopt_reasons.append(f"{run_id}: {reason}")
        if unopt_reasons:
            checks["build_optimization"] = "FAIL"
            group_reasons.append(
                f"unoptimized/Debug build rejected for rc-gate ({len(unopt_reasons)} run(s): "
                + "; ".join(unopt_reasons[:3])
                + "); use android-alpha.yml optimized=true / Release APK on Android, or "
                + "ios-simulator-app.yml configuration=Release / Release IPA on iOS"
            )
        else:
            checks["build_optimization"] = "PASS"

        if not is_hardware_display:
            hz_str = "/".join(
                f"{int(round(h))}Hz" if float(h).is_integer() else f"{h:g}Hz" for h in refresh_rates
            )
            checks["display_refresh_hz"] = "INCONCLUSIVE"
            group_reasons.append(
                f"non-hardware display refresh rate ({hz_str} < {MIN_HARDWARE_REFRESH_HZ:.0f}Hz); "
                "absolute 60/120Hz RC thresholds are inconclusive — re-run on a >=60Hz device or simulator"
            )

        if len(g_rows) < min_runs:
            checks["sample_count"] = "FAIL"
            group_reasons.append(f"insufficient valid runs: {len(g_rows)} < min_runs={min_runs}")
        else:
            checks["sample_count"] = "PASS"

        # Profile-specific primary checks
        if gate_profile == "nav_push":
            if longest_invalid > 0:
                checks["nav_transition_push_longest_frame_max_ms"] = "FAIL"
                group_reasons.append(
                    f"{longest_invalid} run(s) had invalid non-positive/non-finite segments.nav_transition_push_longest_frame_max_ms"
                )
            elif longest_max is None:
                checks["nav_transition_push_longest_frame_max_ms"] = "FAIL"
                group_reasons.append("missing segments.nav_transition_push_longest_frame_max_ms")
            elif len(longest_vals) < min_runs:
                checks["nav_transition_push_longest_frame_max_ms"] = "FAIL"
                group_reasons.append(
                    f"insufficient runs with segments.nav_transition_push_longest_frame_max_ms: "
                    f"{len(longest_vals)} < min_runs={min_runs}"
                )
            elif not is_hardware_display:
                checks["nav_transition_push_longest_frame_max_ms"] = "SKIP"
            elif longest_max > thresh.longest_frame_fail_ms + _FLOAT_EPSILON:
                checks["nav_transition_push_longest_frame_max_ms"] = "FAIL"
                group_reasons.append(
                    f"push longest frame {longest_max:.1f}ms > fail threshold {thresh.longest_frame_fail_ms:.1f}ms ({tier})"
                )
            elif longest_max > thresh.longest_frame_warn_ms + _FLOAT_EPSILON:
                checks["nav_transition_push_longest_frame_max_ms"] = "WARN"
                group_reasons.append(
                    f"push longest frame {longest_max:.1f}ms > warn threshold {thresh.longest_frame_warn_ms:.1f}ms ({tier})"
                )
            else:
                checks["nav_transition_push_longest_frame_max_ms"] = "PASS"

            if jank_invalid > 0:
                checks["nav_transition_push_jank_ratio"] = "FAIL"
                group_reasons.append(
                    f"{jank_invalid} run(s) had out-of-range segments.nav_transition_push_jank_ratio (expected [0, 1])"
                )
            elif jank_max is None:
                checks["nav_transition_push_jank_ratio"] = "FAIL"
                group_reasons.append("missing segments.nav_transition_push_jank_ratio")
            elif len(jank_vals) < min_runs:
                checks["nav_transition_push_jank_ratio"] = "FAIL"
                group_reasons.append(
                    f"insufficient runs with segments.nav_transition_push_jank_ratio: "
                    f"{len(jank_vals)} < min_runs={min_runs}"
                )
            elif not is_hardware_display:
                checks["nav_transition_push_jank_ratio"] = "SKIP"
            elif jank_max > thresh.jank_ratio_fail + _FLOAT_EPSILON:
                checks["nav_transition_push_jank_ratio"] = "FAIL"
                group_reasons.append(
                    f"push jank ratio {jank_max:.3f} > fail threshold {thresh.jank_ratio_fail:.2f}"
                )
            elif jank_max > thresh.jank_ratio_warn + _FLOAT_EPSILON:
                checks["nav_transition_push_jank_ratio"] = "WARN"
                group_reasons.append(
                    f"push jank ratio {jank_max:.3f} > warn threshold {thresh.jank_ratio_warn:.2f}"
                )
            else:
                checks["nav_transition_push_jank_ratio"] = "PASS"

        elif gate_profile == "scroll_gesture":
            has_scroll_signal = (
                len(frame_p95_vals) >= min_runs
                or len(scroll_slow_vals) >= min_runs
                or len(hitch_vals) >= min_runs
            )
            if frame_p95_invalid > 0:
                checks["frame_p95_ms"] = "FAIL"
                group_reasons.append(f"{frame_p95_invalid} run(s) had invalid frame_p95_ms")
            elif frame_p95_max is not None:
                if not is_hardware_display:
                    checks["frame_p95_ms"] = "SKIP"
                elif frame_p95_max > thresh.scroll_p95_fail_ms + _FLOAT_EPSILON:
                    checks["frame_p95_ms"] = "FAIL"
                    group_reasons.append(
                        f"scroll/gesture frame_p95_ms {frame_p95_max:.1f}ms > fail threshold {thresh.scroll_p95_fail_ms:.1f}ms ({tier})"
                    )
                elif frame_p95_max > thresh.scroll_p95_warn_ms + _FLOAT_EPSILON:
                    checks["frame_p95_ms"] = "WARN"
                    group_reasons.append(
                        f"scroll/gesture frame_p95_ms {frame_p95_max:.1f}ms > warn threshold {thresh.scroll_p95_warn_ms:.1f}ms ({tier})"
                    )
                else:
                    checks["frame_p95_ms"] = "PASS"

            if scroll_slow_invalid > 0:
                checks["slow_frame_ratio"] = "FAIL"
                group_reasons.append(f"{scroll_slow_invalid} run(s) had out-of-range slow_frame_ratio")
            elif scroll_slow_max is not None:
                if not is_hardware_display:
                    checks["slow_frame_ratio"] = "SKIP"
                elif scroll_slow_max > thresh.scroll_slow_ratio_fail + _FLOAT_EPSILON:
                    checks["slow_frame_ratio"] = "FAIL"
                    group_reasons.append(
                        f"scroll/gesture slow_frame_ratio {scroll_slow_max:.3f} > fail threshold {thresh.scroll_slow_ratio_fail:.2f}"
                    )
                elif scroll_slow_max > thresh.scroll_slow_ratio_warn + _FLOAT_EPSILON:
                    checks["slow_frame_ratio"] = "WARN"
                    group_reasons.append(
                        f"scroll/gesture slow_frame_ratio {scroll_slow_max:.3f} > warn threshold {thresh.scroll_slow_ratio_warn:.2f}"
                    )
                else:
                    checks["slow_frame_ratio"] = "PASS"

            if not has_scroll_signal:
                checks["scroll_signal"] = "FAIL"
                group_reasons.append(
                    f"scroll_gesture scenario {scenario!r} missing frame_p95_ms, slow_frame_ratio, and hitch_ms_per_s "
                    f"(need >= {min_runs} run(s))"
                )

        elif gate_profile == "cold_start":
            if ttfd_invalid > 0:
                checks["ttfd_ms"] = "FAIL"
                group_reasons.append(f"{ttfd_invalid} run(s) had invalid ttfd_ms")
            elif ttfd_max is None or len(ttfd_vals) < min_runs:
                checks["ttfd_ms"] = "FAIL"
                group_reasons.append(f"insufficient runs with ttfd_ms: {len(ttfd_vals)} < min_runs={min_runs}")
            elif not is_hardware_display:
                checks["ttfd_ms"] = "SKIP"
            elif ttfd_max > dur_fail_ms + _FLOAT_EPSILON:
                checks["ttfd_ms"] = "FAIL"
                group_reasons.append(f"cold_start ttfd_ms {ttfd_max:.1f}ms > fail threshold {dur_fail_ms:.1f}ms")
            elif ttfd_max > dur_warn_ms + _FLOAT_EPSILON:
                checks["ttfd_ms"] = "WARN"
                group_reasons.append(f"cold_start ttfd_ms {ttfd_max:.1f}ms > warn threshold {dur_warn_ms:.1f}ms")
            else:
                checks["ttfd_ms"] = "PASS"

        elif gate_profile == "interaction_latency":
            if duration_invalid > 0:
                checks["duration_ms"] = "FAIL"
                group_reasons.append(f"{duration_invalid} run(s) had invalid duration_ms")
            elif duration_max is None or len(duration_vals) < min_runs:
                checks["duration_ms"] = "FAIL"
                group_reasons.append(
                    f"insufficient runs with duration_ms: {len(duration_vals)} < min_runs={min_runs}"
                )
            elif not is_hardware_display:
                checks["duration_ms"] = "SKIP"
            elif duration_max > dur_fail_ms + _FLOAT_EPSILON:
                checks["duration_ms"] = "FAIL"
                group_reasons.append(
                    f"{scenario} duration_ms {duration_max:.1f}ms > fail threshold {dur_fail_ms:.1f}ms"
                )
            elif duration_max > dur_warn_ms + _FLOAT_EPSILON:
                checks["duration_ms"] = "WARN"
                group_reasons.append(
                    f"{scenario} duration_ms {duration_max:.1f}ms > warn threshold {dur_warn_ms:.1f}ms"
                )
            else:
                checks["duration_ms"] = "PASS"

        if slow_invalid > 0:
            checks[thresh.slow_frame_segment_key] = "FAIL"
            group_reasons.append(
                f"{slow_invalid} run(s) had out-of-range segments.{thresh.slow_frame_segment_key} (expected [0, 1])"
            )
        elif not is_hardware_display:
            checks[thresh.slow_frame_segment_key] = "SKIP"
        elif slow_delta is not None and slow_delta > delta_limit + _FLOAT_EPSILON:
            checks[thresh.slow_frame_segment_key] = "WARN"
            group_reasons.append(
                f"{thresh.slow_frame_segment_key} regressed by +{slow_delta:.3f} "
                f"({base_slow:.3f} -> {slow_median:.3f})"
            )
        elif slow_median is not None:
            checks[thresh.slow_frame_segment_key] = "PASS"
            if baseline_supplied and base_slow is None:
                group_reasons.append(
                    f"no matching valid baseline rows for ({project}, {scenario}, {tier}); slow-frame delta unavailable"
                )
        else:
            checks[thresh.slow_frame_segment_key] = "WARN"
            group_reasons.append(f"missing trend metric segments.{thresh.slow_frame_segment_key}")

        # Android Vitals frozen frames (>700ms): even on <55Hz software renderers (66ms/frame),
        # a >700ms stall is a genuine main-thread freeze and MUST fail closed.
        if frozen_invalid > 0:
            checks["frozen_frames_gt_700ms_count"] = "FAIL"
            group_reasons.append(
                f"{frozen_invalid} run(s) had invalid segments.frozen_frames_gt_700ms_count (expected integer >= 0)"
            )
        elif frozen_total is not None:
            if frozen_total > 0:
                checks["frozen_frames_gt_700ms_count"] = "FAIL"
                group_reasons.append(
                    f"Android Vitals frozen frames (>700ms): {frozen_total} frame(s) across {len(frozen_vals)} run(s) "
                    f"(max {frozen_max}/run; gate requires 0)"
                )
            else:
                checks["frozen_frames_gt_700ms_count"] = "PASS"

        if hitch_invalid > 0:
            checks["hitch_ms_per_s"] = "FAIL"
            group_reasons.append(
                f"{hitch_invalid} run(s) had invalid hitch_ms_per_s (expected finite number >= 0)"
            )
        elif hitch_max is not None:
            if not is_hardware_display:
                checks["hitch_ms_per_s"] = "SKIP"
            elif hitch_max > APPLE_HIG_HITCH_FAIL_MS_PER_S + _FLOAT_EPSILON:
                checks["hitch_ms_per_s"] = "FAIL"
                group_reasons.append(
                    f"Apple HIG hitch rate {hitch_max:.2f} ms/s > fail threshold {APPLE_HIG_HITCH_FAIL_MS_PER_S:.1f} ms/s"
                )
            elif hitch_max > APPLE_HIG_HITCH_WARN_MS_PER_S + _FLOAT_EPSILON:
                checks["hitch_ms_per_s"] = "WARN"
                group_reasons.append(
                    f"Apple HIG hitch rate {hitch_max:.2f} ms/s > warn threshold {APPLE_HIG_HITCH_WARN_MS_PER_S:.1f} ms/s"
                )
            else:
                checks["hitch_ms_per_s"] = "PASS"

        if severe_100_invalid > 0:
            checks["slow_frames_gt_100ms_count"] = "FAIL"
            group_reasons.append(
                f"{severe_100_invalid} run(s) had invalid segments.slow_frames_gt_100ms_count (expected integer >= 0)"
            )

        # Hz-independent invariant: Store threading confinement (0 violations required).
        if store_invalid > 0:
            checks["store_threading"] = "FAIL"
            group_reasons.append(
                f"{store_invalid} run(s) had invalid store threading violation count (expected integer >= 0)"
            )
        elif store_write_total is not None or store_blocking_total is not None:
            sw_sum = store_write_total or 0
            sb_sum = store_blocking_total or 0
            if sw_sum > 0 or sb_sum > 0:
                checks["store_threading"] = "FAIL"
                group_reasons.append(
                    f"store threading violation(s) detected: write_off_dispatcher={sw_sum}, "
                    f"blocking_on_dispatcher={sb_sum} (gate requires 0)"
                )
            else:
                checks["store_threading"] = "PASS"

        # Hz-independent invariant: HTTP fan-out & exact duplicate request budgets.
        if http_invalid > 0:
            checks["http_fanout"] = "FAIL"
            group_reasons.append(
                f"{http_invalid} run(s) had invalid HTTP fan-out segment count (expected integer >= 0 with exact_dup <= dup <= total)"
            )
        else:
            if http_req_max is not None and http_fail_budget is not None:
                if http_req_max > http_fail_budget:
                    checks["http_fanout"] = "FAIL"
                    group_reasons.append(
                        f"HTTP request fan-out {http_req_max} > fail budget {http_fail_budget} ({scenario})"
                    )
                elif http_warn_budget is not None and http_req_max > http_warn_budget:
                    checks["http_fanout"] = "WARN"
                    group_reasons.append(
                        f"HTTP request fan-out {http_req_max} > warn budget {http_warn_budget} ({scenario})"
                    )
                else:
                    checks["http_fanout"] = "PASS"

            if http_exact_dup_max is not None:
                exact_fail_limit = (
                    max_http_exact_duplicates if max_http_exact_duplicates is not None else DEFAULT_HTTP_EXACT_DUP_FAIL
                )
                exact_warn_limit = (
                    min(max_http_exact_duplicates, DEFAULT_HTTP_EXACT_DUP_WARN)
                    if max_http_exact_duplicates is not None
                    else DEFAULT_HTTP_EXACT_DUP_WARN
                )
                if http_exact_dup_max > exact_fail_limit:
                    checks["http_exact_duplicates"] = "FAIL"
                    group_reasons.append(
                        f"exact duplicate HTTP requests {http_exact_dup_max} > fail budget {exact_fail_limit}"
                    )
                elif http_exact_dup_max > exact_warn_limit:
                    checks["http_exact_duplicates"] = "WARN"
                    group_reasons.append(
                        f"exact duplicate HTTP requests {http_exact_dup_max} > warn budget {exact_warn_limit}"
                    )
                else:
                    checks["http_exact_duplicates"] = "PASS"

        # Hz-independent invariant: Design System / Compose recomposition & Modifier.Node budgets.
        # Defaults to WARN during initial 2-week soak (#proj-mobile:#547); pass strict_ds_recomp=True for FAIL.
        # Note: ds_node_updates_count=0 is only enforced by default on `ds_list_scroll` (unchanged-param
        # recomposition benchmark); interactive scenarios legitimately update DS modifier nodes when UI
        # state changes unless a caller explicitly sets max_ds_node_updates.
        eff_max_ds_node_updates = (
            max_ds_node_updates
            if max_ds_node_updates is not None
            else (DEFAULT_DS_NODE_UPDATES_LIMIT if scenario == "ds_list_scroll" else None)
        )
        if ds_invalid > 0:
            checks["ds_recomposition"] = "FAIL"
            group_reasons.append(
                f"{ds_invalid} run(s) had invalid DS recomposition segment count (expected integer >= 0 with redundant/max_per_item <= total)"
            )
        elif (
            ds_redundant_max is not None
            or ds_max_item_max is not None
            or ds_node_updates_max is not None
            or ds_node_creates_max is not None
        ):
            ds_breach_level = "FAIL" if strict_ds_recomp else "WARN"
            ds_check_status = "PASS"
            if (
                ds_node_updates_max is not None
                and eff_max_ds_node_updates is not None
                and ds_node_updates_max > eff_max_ds_node_updates
            ):
                ds_check_status = _worst_status(ds_check_status, ds_breach_level)
                group_reasons.append(
                    f"DS Modifier.Node updates {ds_node_updates_max} > budget {eff_max_ds_node_updates}"
                )
            if (
                ds_node_creates_max is not None
                and max_ds_node_creates is not None
                and ds_node_creates_max > max_ds_node_creates
            ):
                ds_check_status = _worst_status(ds_check_status, ds_breach_level)
                group_reasons.append(
                    f"DS Modifier.Node creates {ds_node_creates_max} > budget {max_ds_node_creates}"
                )
            if ds_redundant_max is not None and ds_redundant_max > max_ds_redundant_recomp:
                ds_check_status = _worst_status(ds_check_status, ds_breach_level)
                group_reasons.append(
                    f"DS redundant recompositions {ds_redundant_max} > budget {max_ds_redundant_recomp}"
                )
            if (
                ds_max_item_max is not None
                and max_ds_recomp_per_item is not None
                and ds_max_item_max > max_ds_recomp_per_item
            ):
                ds_check_status = _worst_status(ds_check_status, ds_breach_level)
                group_reasons.append(
                    f"DS max recompositions per item {ds_max_item_max} > budget {max_ds_recomp_per_item}"
                )
            checks["ds_recomposition"] = ds_check_status

        non_large_fixtures = [f for f in fixtures if f != LARGE_SERVER_FIXTURE_TAG]
        if non_large_fixtures:
            if require_large_fixture:
                checks["fixture_tag"] = "FAIL"
                group_reasons.append(
                    f"fixture_tag {non_large_fixtures!r} != required {LARGE_SERVER_FIXTURE_TAG!r}"
                )
            else:
                checks["fixture_tag"] = "PASS"
                group_reasons.append(
                    f"transitional fixture_tag={','.join(fixtures)} (target: {LARGE_SERVER_FIXTURE_TAG})"
                )
        else:
            checks["fixture_tag"] = "PASS"

        group_status = _worst_status(*checks.values())
        groups_out.append(
            {
                "project": project,
                "scenario": scenario,
                "gate_profile": gate_profile,
                "refresh_tier": tier,
                "qualifies_for_rc_signoff": is_hardware_display,
                "refresh_hz_values": refresh_rates,
                "fixture_tags": fixtures,
                "app_versions": versions,
                "run_count": len(g_rows),
                "push_metric_run_counts": {
                    "nav_transition_push_longest_frame_max_ms": len(longest_vals),
                    "nav_transition_push_jank_ratio": len(jank_vals),
                },
                "status": group_status,
                "checks": checks,
                "thresholds": {
                    "min_hardware_refresh_hz": MIN_HARDWARE_REFRESH_HZ,
                    "longest_frame_warn_ms": thresh.longest_frame_warn_ms,
                    "longest_frame_fail_ms": thresh.longest_frame_fail_ms,
                    "jank_ratio_warn": thresh.jank_ratio_warn,
                    "jank_ratio_fail": thresh.jank_ratio_fail,
                    "scroll_p95_warn_ms": thresh.scroll_p95_warn_ms,
                    "scroll_p95_fail_ms": thresh.scroll_p95_fail_ms,
                    "scroll_slow_ratio_warn": thresh.scroll_slow_ratio_warn,
                    "scroll_slow_ratio_fail": thresh.scroll_slow_ratio_fail,
                    "duration_warn_ms": dur_warn_ms,
                    "duration_fail_ms": dur_fail_ms,
                    "slow_frame_segment_key": thresh.slow_frame_segment_key,
                    "slow_frame_regression_warn_delta": delta_limit,
                    "hitch_warn_ms_per_s": APPLE_HIG_HITCH_WARN_MS_PER_S,
                    "hitch_fail_ms_per_s": APPLE_HIG_HITCH_FAIL_MS_PER_S,
                    "http_request_warn_budget": http_warn_budget,
                    "http_request_fail_budget": http_fail_budget,
                    "max_http_exact_duplicates": (
                        max_http_exact_duplicates
                        if max_http_exact_duplicates is not None
                        else DEFAULT_HTTP_EXACT_DUP_FAIL
                    ),
                    "max_ds_redundant_recomp": max_ds_redundant_recomp,
                    "max_ds_recomp_per_item": max_ds_recomp_per_item,
                    "max_ds_node_updates": eff_max_ds_node_updates,
                    "max_ds_node_creates": max_ds_node_creates,
                    "strict_ds_recomp": strict_ds_recomp,
                },
                "metrics": {
                    "nav_transition_push_longest_frame_max_ms": round(longest_max, 3)
                    if longest_max is not None
                    else None,
                    "nav_transition_push_longest_frame_median_ms": round(longest_median, 3)
                    if longest_median is not None
                    else None,
                    "nav_transition_push_jank_ratio_max": round(jank_max, 6) if jank_max is not None else None,
                    "nav_transition_push_jank_ratio_median": round(jank_median, 6)
                    if jank_median is not None
                    else None,
                    "frame_p95_ms_max": round(frame_p95_max, 3) if frame_p95_max is not None else None,
                    "frame_p95_ms_median": round(frame_p95_median, 3) if frame_p95_median is not None else None,
                    "slow_frame_ratio_max": round(scroll_slow_max, 6) if scroll_slow_max is not None else None,
                    "slow_frame_ratio_median": round(scroll_slow_median, 6)
                    if scroll_slow_median is not None
                    else None,
                    "ttfd_ms_max": round(ttfd_max, 3) if ttfd_max is not None else None,
                    "ttfd_ms_median": round(ttfd_median, 3) if ttfd_median is not None else None,
                    "duration_ms_max": round(duration_max, 3) if duration_max is not None else None,
                    "duration_ms_median": round(duration_median, 3) if duration_median is not None else None,
                    thresh.slow_frame_segment_key: round(slow_median, 6) if slow_median is not None else None,
                    f"baseline_{thresh.slow_frame_segment_key}": round(base_slow, 6)
                    if base_slow is not None
                    else None,
                    f"delta_{thresh.slow_frame_segment_key}": round(slow_delta, 6)
                    if slow_delta is not None
                    else None,
                    "slow_frames_gt_100ms_count_max": severe_100_max,
                    "frozen_frames_gt_700ms_count_max": frozen_max,
                    "frozen_frames_gt_700ms_count_total": frozen_total,
                    "hitch_ms_per_s_max": round(hitch_max, 3) if hitch_max is not None else None,
                    "hitch_ms_per_s_median": round(hitch_median, 3) if hitch_median is not None else None,
                    "http_request_count_max": http_req_max,
                    "http_request_count_median": round(http_req_median, 2) if http_req_median is not None else None,
                    "http_duplicate_request_count_max": http_dup_max,
                    "http_exact_duplicate_request_count_max": http_exact_dup_max,
                    "store_write_off_dispatcher_count_total": store_write_total,
                    "blocking_call_on_store_dispatcher_count_total": store_blocking_total,
                    "ds_recomp_total_count_max": ds_total_max,
                    "ds_recomp_redundant_count_max": ds_redundant_max,
                    "ds_recomp_max_per_item_count_max": ds_max_item_max,
                    "ds_node_updates_count_max": ds_node_updates_max,
                    "ds_node_creates_count_max": ds_node_creates_max,
                },
                "reasons": group_reasons,
            }
        )

    missing_required_by_project: dict[str, list[str]] = {}
    if required_set:
        if not present_scenarios_by_project:
            missing_required = sorted(required_set)
            reasons.append(f"missing required scenario(s): {', '.join(missing_required)}")
        else:
            union_missing: set[str] = set()
            for proj in sorted(present_scenarios_by_project.keys()):
                proj_missing = sorted(required_set - present_scenarios_by_project[proj])
                if proj_missing:
                    missing_required_by_project[proj] = proj_missing
                    union_missing.update(proj_missing)
                    reasons.append(f"{proj} missing required scenario(s): {', '.join(proj_missing)}")
            missing_required = sorted(union_missing)
    else:
        missing_required = []

    if not groups_out:
        overall_status = "FAIL"
        reasons.append("no valid runs matched target scenarios")
    elif missing_required or (strict_thermal and hygiene["thermal_unverified_count"] > 0):
        overall_status = "FAIL"
    else:
        overall_status = _worst_status(*(g["status"] for g in groups_out))

    return {
        "status": overall_status,
        "target_scenarios": list(scenarios),
        "required_scenarios": sorted(required_set),
        "missing_required_scenarios": missing_required,
        "missing_required_by_project": missing_required_by_project,
        "min_runs": min_runs,
        "require_large_fixture": require_large_fixture,
        "strict_thermal": strict_thermal,
        "evaluated_run_count": len(kept_rows),
        "hygiene": hygiene,
        "groups": groups_out,
        "reasons": reasons,
    }


def _fmt_ms(value: float | None) -> str:
    return f"{value:.1f} ms" if value is not None else "—"


def _fmt_pct(value: float | None) -> str:
    return f"{value * 100.0:.1f}%" if value is not None else "—"


def _fmt_delta_pp(value: float | None) -> str:
    if value is None:
        return ""
    sign = "+" if value >= 0 else ""
    return f" ({sign}{value * 100.0:.1f}pp)"


def _md_escape_cell(text: str) -> str:
    collapsed = " ".join(text.replace("\r", " ").replace("\n", " ").split())
    if not collapsed:
        return "—"
    return collapsed.replace("|", "\\|")


def _md_code(text: str) -> str:
    escaped = _md_escape_cell(text)
    if escaped == "—":
        return "—"
    fence_len = 1
    while "`" * fence_len in escaped:
        fence_len += 1
    fence = "`" * fence_len
    if escaped.startswith("`") or escaped.endswith("`"):
        return f"{fence} {escaped} {fence}"
    return f"{fence}{escaped}{fence}"


def format_rc_gate_markdown(report: Mapping[str, Any]) -> str:
    """Render an ``evaluate_rc_gate`` report as a Markdown table for release issues."""
    status = _md_escape_cell(str(report.get("status", "FAIL")))
    lines = [
        f"### Mobile RC Performance Gate: **{status}**",
        "",
        "| Platform | Scenario | Hz Tier | Fixture | Runs | Push Longest Frame (max) | Push Jank Ratio (max) | Fixed-Budget Slow Frames | Vitals / Hitch | Verdict |",
        "| --- | --- | --- | --- | ---: | ---: | ---: | --- | --- | --- |",
    ]
    groups = report.get("groups") or []
    for g in groups:
        metrics = g["metrics"]
        thresh = g["thresholds"]
        is_hw = g.get("qualifies_for_rc_signoff", True)
        slow_key = thresh["slow_frame_segment_key"]
        slow_label = ">8.3ms" if "8_3ms" in slow_key else ">16.7ms"
        slow_val = metrics.get(slow_key)
        slow_delta = metrics.get(f"delta_{slow_key}")
        slow_cell = (
            f"{slow_label}: {_fmt_pct(slow_val)}{_fmt_delta_pp(slow_delta)}"
            if slow_val is not None
            else f"{slow_label}: —"
        )
        hz_vals = "/".join(
            f"{int(round(h))}" if float(h).is_integer() else f"{h:g}" for h in g["refresh_hz_values"]
        )
        hz_cell = _md_escape_cell(f"{g['refresh_tier']} ({hz_vals}Hz)")
        fixture_joined = ", ".join(f for f in (g.get("fixture_tags") or []) if str(f).strip())
        fixture_cell = _md_code(fixture_joined)
        profile = g.get("gate_profile", "nav_push")
        if profile == "nav_push":
            if is_hw:
                longest_cell = (
                    f"{_fmt_ms(metrics['nav_transition_push_longest_frame_max_ms'])} "
                    f"(≤{thresh['longest_frame_fail_ms']:.0f}ms)"
                )
                jank_cell = (
                    f"{_fmt_pct(metrics['nav_transition_push_jank_ratio_max'])} "
                    f"(≤{thresh['jank_ratio_fail'] * 100.0:.0f}%)"
                )
            else:
                longest_cell = f"{_fmt_ms(metrics['nav_transition_push_longest_frame_max_ms'])} (n/a <55Hz)"
                jank_cell = f"{_fmt_pct(metrics['nav_transition_push_jank_ratio_max'])} (n/a <55Hz)"
        elif profile == "scroll_gesture":
            if is_hw:
                longest_cell = (
                    f"p95 {_fmt_ms(metrics.get('frame_p95_ms_max'))} "
                    f"(≤{thresh.get('scroll_p95_fail_ms', STD_HZ_SCROLL_P95_FAIL_MS):.1f}ms)"
                )
                jank_cell = (
                    f"slow {_fmt_pct(metrics.get('slow_frame_ratio_max'))} "
                    f"(≤{thresh.get('scroll_slow_ratio_fail', SCROLL_SLOW_FRAME_RATIO_FAIL) * 100.0:.0f}%)"
                )
            else:
                longest_cell = f"p95 {_fmt_ms(metrics.get('frame_p95_ms_max'))} (n/a <55Hz)"
                jank_cell = f"slow {_fmt_pct(metrics.get('slow_frame_ratio_max'))} (n/a <55Hz)"
        elif profile == "cold_start":
            if is_hw:
                longest_cell = (
                    f"TTFD {_fmt_ms(metrics.get('ttfd_ms_max'))} "
                    f"(≤{thresh.get('duration_fail_ms', 2000.0):.0f}ms)"
                )
            else:
                longest_cell = f"TTFD {_fmt_ms(metrics.get('ttfd_ms_max'))} (n/a <55Hz)"
            jank_cell = "—"
        else:
            if is_hw:
                longest_cell = (
                    f"dur {_fmt_ms(metrics.get('duration_ms_max'))} "
                    f"(≤{thresh.get('duration_fail_ms', 1000.0):.0f}ms)"
                )
            else:
                longest_cell = f"dur {_fmt_ms(metrics.get('duration_ms_max'))} (n/a <55Hz)"
            jank_cell = "—"

        vitals_parts: list[str] = []
        frozen_total = metrics.get("frozen_frames_gt_700ms_count_total")
        if frozen_total is not None:
            vitals_parts.append(f"{frozen_total} frozen (>700ms)")
        hitch_max = metrics.get("hitch_ms_per_s_max")
        if hitch_max is not None:
            hitch_limit = thresh.get("hitch_fail_ms_per_s", APPLE_HIG_HITCH_FAIL_MS_PER_S)
            suffix = f"(≤{hitch_limit:.0f})" if is_hw else "(n/a <55Hz)"
            vitals_parts.append(f"{hitch_max:.1f} ms/s {suffix}")
        http_max = metrics.get("http_request_count_max")
        http_dup = metrics.get("http_duplicate_request_count_max")
        http_exact = metrics.get("http_exact_duplicate_request_count_max")
        if http_max is not None:
            if http_exact:
                dup_suffix = f" ({http_dup or http_exact} dup, {http_exact} exact)"
            elif http_dup:
                dup_suffix = f" ({http_dup} dup)"
            else:
                dup_suffix = ""
            vitals_parts.append(f"{http_max} HTTP{dup_suffix}")
        elif http_dup is not None:
            vitals_parts.append(f"{http_dup} dup HTTP")
        sw_total = metrics.get("store_write_off_dispatcher_count_total") or 0
        sb_total = metrics.get("blocking_call_on_store_dispatcher_count_total") or 0
        if sw_total > 0 or sb_total > 0:
            vitals_parts.append(f"{sw_total + sb_total} store-thread err")
        ds_node_upd = metrics.get("ds_node_updates_count_max")
        ds_node_cre = metrics.get("ds_node_creates_count_max")
        if ds_node_upd is not None or ds_node_cre is not None:
            cre_suffix = f"/{ds_node_cre} creates" if ds_node_cre is not None else ""
            vitals_parts.append(f"DS nodes {ds_node_upd if ds_node_upd is not None else '—'} upd{cre_suffix}")
        ds_red = metrics.get("ds_recomp_redundant_count_max")
        ds_tot = metrics.get("ds_recomp_total_count_max")
        if ds_red is not None or ds_tot is not None:
            vitals_parts.append(f"DS recomp {ds_tot or 0} ({ds_red or 0} redundant)")
        vitals_cell = _md_escape_cell("; ".join(vitals_parts)) if vitals_parts else "—"

        lines.append(
            f"| {_md_escape_cell(str(g['project']))} | {_md_code(str(g['scenario']))} | {hz_cell} | {fixture_cell} | "
            f"{g['run_count']} | {longest_cell} | {jank_cell} | {slow_cell} | {vitals_cell} | **{_md_escape_cell(str(g['status']))}** |"
        )
    if not groups:
        lines.append("| — | — | — | — | 0 | — | — | — | — | **FAIL** |")

    notes: list[str] = []
    for reason in report.get("reasons") or []:
        notes.append(f"- {_md_escape_cell(str(reason))}")
    for g in groups:
        for reason in g.get("reasons") or []:
            notes.append(
                f"- {_md_code(str(g['project']))} / {_md_code(str(g['scenario']))} "
                f"({_md_escape_cell(str(g['refresh_tier']))}): {_md_escape_cell(str(reason))}"
            )
    if notes:
        lines.append("")
        lines.extend(notes)
    return "\n".join(lines)
