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
from .scenarios import LARGE_SERVER_FIXTURE_TAG

RC_GATE_DEFAULT_SCENARIOS: tuple[str, ...] = ("thread_open", "channel_switch")
MIN_HARDWARE_REFRESH_HZ: float = 55.0
HIGH_REFRESH_MIN_HZ: float = 90.0

HIGH_HZ_LONGEST_FRAME_WARN_MS: float = 33.0
HIGH_HZ_LONGEST_FRAME_FAIL_MS: float = 50.0
STD_HZ_LONGEST_FRAME_WARN_MS: float = 50.0
STD_HZ_LONGEST_FRAME_FAIL_MS: float = 66.0

PUSH_JANK_RATIO_WARN: float = 0.15
PUSH_JANK_RATIO_FAIL: float = 0.25
SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA: float = 0.05
APPLE_HIG_HITCH_WARN_MS_PER_S: float = 5.0
APPLE_HIG_HITCH_FAIL_MS_PER_S: float = 10.0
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
    slow_frame_regression_warn_delta: float = SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA
    qualifies_for_rc_signoff: bool = True


HIGH_HZ_THRESHOLDS = RcGateThresholds(
    tier="high_hz",
    longest_frame_warn_ms=HIGH_HZ_LONGEST_FRAME_WARN_MS,
    longest_frame_fail_ms=HIGH_HZ_LONGEST_FRAME_FAIL_MS,
    jank_ratio_warn=PUSH_JANK_RATIO_WARN,
    jank_ratio_fail=PUSH_JANK_RATIO_FAIL,
    slow_frame_segment_key="slow_frames_gt_8_3ms_ratio",
    qualifies_for_rc_signoff=True,
)

STD_HZ_THRESHOLDS = RcGateThresholds(
    tier="60hz",
    longest_frame_warn_ms=STD_HZ_LONGEST_FRAME_WARN_MS,
    longest_frame_fail_ms=STD_HZ_LONGEST_FRAME_FAIL_MS,
    jank_ratio_warn=PUSH_JANK_RATIO_WARN,
    jank_ratio_fail=PUSH_JANK_RATIO_FAIL,
    slow_frame_segment_key="slow_frames_gt_16_7ms_ratio",
    qualifies_for_rc_signoff=True,
)

NON_HARDWARE_THRESHOLDS = RcGateThresholds(
    tier="non_hardware",
    longest_frame_warn_ms=STD_HZ_LONGEST_FRAME_WARN_MS,
    longest_frame_fail_ms=STD_HZ_LONGEST_FRAME_FAIL_MS,
    jank_ratio_warn=PUSH_JANK_RATIO_WARN,
    jank_ratio_fail=PUSH_JANK_RATIO_FAIL,
    slow_frame_segment_key="slow_frames_gt_16_7ms_ratio",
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
) -> dict[str, Any]:
    """Evaluate RC pre-release performance gate across ``mobile_runs`` rows.

    Returns a JSON-serializable report with top-level ``status`` (``PASS`` /
    ``WARN`` / ``INCONCLUSIVE`` / ``FAIL``), per-group evaluations keyed by
    ``(project, scenario, refresh_tier)``, thermal/hygiene metadata, and
    actionable ``reasons``.
    """
    if isinstance(min_runs, bool) or not isinstance(min_runs, int) or min_runs < 1:
        raise ValueError(f"min_runs must be an integer >= 1, got {min_runs!r}")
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

        longest_vals: list[float] = []
        longest_invalid = 0
        jank_vals: list[float] = []
        jank_invalid = 0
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
        http_invalid = 0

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
            row_http_invalid = (
                hr_state == "invalid"
                or hd_state == "invalid"
                or (hr_state == "ok" and hd_state == "ok" and hr_val is not None and hd_val is not None and hd_val > hr_val)
                or (hr_state == "missing" and hd_state == "ok" and hd_val is not None and hd_val > 0)
            )
            if row_http_invalid:
                http_invalid += 1
            else:
                if hr_state == "ok" and hr_val is not None:
                    http_req_vals.append(hr_val)
                if hd_state == "ok" and hd_val is not None:
                    http_dup_vals.append(hd_val)

        longest_max = max(longest_vals) if longest_vals else None
        longest_median = _median(longest_vals)
        jank_max = max(jank_vals) if jank_vals else None
        jank_median = _median(jank_vals)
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

        group_reasons: list[str] = []
        checks: dict[str, str] = {}
        is_hardware_display = thresh.qualifies_for_rc_signoff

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

        if frozen_invalid > 0:
            checks["frozen_frames_gt_700ms_count"] = "FAIL"
            group_reasons.append(
                f"{frozen_invalid} run(s) had invalid segments.frozen_frames_gt_700ms_count (expected integer >= 0)"
            )
        elif frozen_total is not None:
            if not is_hardware_display:
                checks["frozen_frames_gt_700ms_count"] = "SKIP"
            elif frozen_total > 0:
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

        if http_invalid > 0:
            checks["http_fanout"] = "FAIL"
            group_reasons.append(
                f"{http_invalid} run(s) had invalid HTTP fan-out segment count (expected integer >= 0 with dup <= total)"
            )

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
                    "slow_frame_segment_key": thresh.slow_frame_segment_key,
                    "slow_frame_regression_warn_delta": delta_limit,
                    "hitch_warn_ms_per_s": APPLE_HIG_HITCH_WARN_MS_PER_S,
                    "hitch_fail_ms_per_s": APPLE_HIG_HITCH_FAIL_MS_PER_S,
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

        vitals_parts: list[str] = []
        frozen_total = metrics.get("frozen_frames_gt_700ms_count_total")
        if frozen_total is not None:
            frozen_suffix = "" if is_hw else " (n/a <55Hz)"
            vitals_parts.append(f"{frozen_total} frozen (>700ms){frozen_suffix}")
        hitch_max = metrics.get("hitch_ms_per_s_max")
        if hitch_max is not None:
            hitch_limit = thresh.get("hitch_fail_ms_per_s", APPLE_HIG_HITCH_FAIL_MS_PER_S)
            suffix = f"(≤{hitch_limit:.0f})" if is_hw else "(n/a <55Hz)"
            vitals_parts.append(f"{hitch_max:.1f} ms/s {suffix}")
        http_max = metrics.get("http_request_count_max")
        http_dup = metrics.get("http_duplicate_request_count_max")
        if http_max is not None:
            dup_suffix = f" ({http_dup} dup)" if http_dup else ""
            vitals_parts.append(f"{http_max} HTTP{dup_suffix}")
        elif http_dup is not None:
            vitals_parts.append(f"{http_dup} dup HTTP")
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
