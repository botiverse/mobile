"""Closed-loop mobile performance harness for Raft Android and iOS.

Pure Python 3.10+ standard-library package producing ScopeDB-compatible
``mobile_runs`` (38 columns) and ``mobile_diagnose_runs`` (40 columns) JSONL
records, cohort-enforced paired A/B verdicts, and per-scenario sensitivity
calibration checks.
"""

from __future__ import annotations

from .ab_verdict import (
    classify_thermal_status,
    evaluate_ab,
    evaluate_calibration,
    is_thermal_throttled,
)
from .rc_gate import (
    HIGH_HZ_THRESHOLDS,
    RC_GATE_DEFAULT_SCENARIOS,
    STD_HZ_THRESHOLDS,
    RcGateThresholds,
    evaluate_rc_gate,
    format_rc_gate_markdown,
    thresholds_for_refresh_hz,
)
from .scenarios import (
    DEFAULT_FIXTURE_TAG,
    LARGE_SERVER_FIXTURE_TAG,
    SCENARIOS,
    ScenarioSpec,
    get_calibration_config,
    get_primary_kpi,
    get_scenario,
    list_scenarios,
)
from .schema import (
    ANDROID_THERMAL_STATES,
    FIXED_BUDGET_120HZ_MS,
    FIXED_BUDGET_60HZ_MS,
    FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS,
    IOS_THERMAL_STATES,
    MOBILE_DIAGNOSE_RUNS_COLUMNS,
    MOBILE_DIAGNOSE_RUNS_TABLE,
    MOBILE_RUNS_COLUMNS,
    MOBILE_RUNS_TABLE,
    SEGMENT_UNIT_SUFFIXES,
    TOOL_VERSION,
    build_cohort_key,
    make_diagnose_row,
    make_run_row,
    read_jsonl,
    validate_diagnose_row,
    validate_jsonl_file,
    validate_run_row,
    write_jsonl,
)

__all__ = [
    "ANDROID_THERMAL_STATES",
    "DEFAULT_FIXTURE_TAG",
    "FIXED_BUDGET_120HZ_MS",
    "FIXED_BUDGET_60HZ_MS",
    "FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS",
    "HIGH_HZ_THRESHOLDS",
    "IOS_THERMAL_STATES",
    "LARGE_SERVER_FIXTURE_TAG",
    "MOBILE_DIAGNOSE_RUNS_COLUMNS",
    "MOBILE_DIAGNOSE_RUNS_TABLE",
    "MOBILE_RUNS_COLUMNS",
    "MOBILE_RUNS_TABLE",
    "RC_GATE_DEFAULT_SCENARIOS",
    "RcGateThresholds",
    "SCENARIOS",
    "SEGMENT_UNIT_SUFFIXES",
    "STD_HZ_THRESHOLDS",
    "ScenarioSpec",
    "TOOL_VERSION",
    "build_cohort_key",
    "classify_thermal_status",
    "evaluate_ab",
    "evaluate_calibration",
    "evaluate_rc_gate",
    "format_rc_gate_markdown",
    "get_calibration_config",
    "get_primary_kpi",
    "get_scenario",
    "is_thermal_throttled",
    "list_scenarios",
    "make_diagnose_row",
    "make_run_row",
    "read_jsonl",
    "thresholds_for_refresh_hz",
    "validate_diagnose_row",
    "validate_jsonl_file",
    "validate_run_row",
    "write_jsonl",
]
