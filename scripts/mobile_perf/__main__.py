"""CLI entrypoint for ``python3 -m scripts.mobile_perf <subcommand>``."""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path
from typing import Any

from .ab_verdict import evaluate_ab, evaluate_calibration
from .android_perfetto import build_perfetto_config, parse_android_capture
from .diagnostics_bundle import format_triage_markdown, triage_diagnostic_bundle
from .ios_xctrace import parse_xctrace_exports
from .rc_gate import (
    DEFAULT_DS_NODE_UPDATES_LIMIT,
    DEFAULT_DS_REDUNDANT_RECOMP_FAIL,
    RC_GATE_DEFAULT_SCENARIOS,
    SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA,
    evaluate_rc_gate,
    format_rc_gate_markdown,
)
from .scenarios import ANDROID_PACKAGE, DEFAULT_FIXTURE_TAG, RC_GATE_SUITES, list_scenarios
from .schema import read_jsonl, validate_jsonl_file, write_jsonl


def _read_optional_text(path: str | None) -> str | None:
    if not path:
        return None
    return Path(path).read_text(encoding="utf-8")


def _add_common_capture_args(
    parser: argparse.ArgumentParser, *, default_project: str, default_build_type: str
) -> None:
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--diagnose-run-id")
    parser.add_argument("--commit-sha", required=True)
    parser.add_argument("--app-version", required=True)
    parser.add_argument("--app-build", required=True)
    parser.add_argument("--build-type", default=default_build_type)
    parser.add_argument("--scenario", required=True)
    parser.add_argument("--device-id", required=True)
    parser.add_argument("--device-model", required=True)
    parser.add_argument("--os-version", required=True)
    parser.add_argument("--layout-mode", default="phone")
    parser.add_argument("--refresh-hz", type=float)
    parser.add_argument("--warm-state", default="profile_warm")
    parser.add_argument("--fixture-tag", default=DEFAULT_FIXTURE_TAG)
    parser.add_argument("--env", default="staging")
    parser.add_argument("--project", default=default_project)
    parser.add_argument("--run-kind", default="baseline")
    parser.add_argument("--ab-session-id")
    parser.add_argument("--ab-arm", choices=("base", "head"))
    parser.add_argument("--iteration", type=int)
    parser.add_argument("--calibration-injected-ms", type=float)
    parser.add_argument("--thermal-start")
    parser.add_argument("--thermal-end")
    parser.add_argument("--duration-ms", type=float)
    parser.add_argument("--ttfd-ms", type=float)
    parser.add_argument("--window-ms", type=float)
    parser.add_argument("--trace-path")
    parser.add_argument("--trace-link")
    parser.add_argument("--taken-at")
    parser.add_argument("--out-run", help="Write validated mobile_runs JSONL row to this path")
    parser.add_argument("--out-diagnose", help="Write validated mobile_diagnose_runs JSONL row to this path")
    parser.add_argument(
        "--append",
        action="store_true",
        help="Append rows to --out-run / --out-diagnose instead of overwriting",
    )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="python3 -m scripts.mobile_perf",
        description="Closed-loop mobile performance harness (ScopeDB schema + Android/iOS parsers + A/B verdict).",
    )
    sub = parser.add_subparsers(dest="subcommand", required=True)

    # scenarios
    p_sc = sub.add_parser("scenarios", help="List registered canonical perf scenarios")
    p_sc.add_argument("--json", action="store_true", dest="as_json", help="Emit JSON instead of table")

    # validate
    p_val = sub.add_parser("validate", help="Validate JSONL files against ScopeDB schema")
    p_val.add_argument("--kind", required=True, choices=("run", "diagnose"))
    p_val.add_argument("files", nargs="+", help="One or more JSONL files to validate")

    # parse-android
    p_and = sub.add_parser(
        "parse-android",
        help="Parse Android Perfetto SQL and/or dumpsys+logcat captures into ScopeDB JSONL",
    )
    p_and.add_argument(
        "--emit-perfetto-config",
        action="store_true",
        help="Print a Perfetto .pbtx config and exit",
    )
    p_and.add_argument("--package", default=ANDROID_PACKAGE)
    p_and.add_argument("--config-duration-ms", type=int, default=10000)
    p_and.add_argument(
        "--include-perf",
        action="store_true",
        help="Include optional linux.perf (traced_perf) CPU callstack sampling data source in the emitted Perfetto config",
    )
    p_and.add_argument(
        "--perf-frequency-hz",
        type=int,
        default=100,
        help="Sampling frequency in Hz for linux.perf when --include-perf is set (default: 100)",
    )
    p_and.add_argument(
        "--perf-ring-buffer-pages",
        type=int,
        default=128,
        help="Power-of-two ring buffer pages for linux.perf when --include-perf is set (default: 128)",
    )
    p_and.add_argument(
        "--perf-buffer-kb",
        type=int,
        default=32768,
        help="Dedicated Perfetto ring buffer size in KB for linux.perf when --include-perf is set (default: 32768)",
    )
    # Metadata arguments (optional when --emit-perfetto-config is used; checked in handler).
    p_and.add_argument("--run-id")
    p_and.add_argument("--diagnose-run-id")
    p_and.add_argument("--commit-sha")
    p_and.add_argument("--app-version")
    p_and.add_argument("--app-build")
    p_and.add_argument("--build-type", default="release-profileable")
    p_and.add_argument("--scenario")
    p_and.add_argument("--device-id")
    p_and.add_argument("--device-model")
    p_and.add_argument("--os-version")
    p_and.add_argument("--layout-mode", default="phone")
    p_and.add_argument("--refresh-hz", type=float)
    p_and.add_argument("--warm-state", default="profile_warm")
    p_and.add_argument("--fixture-tag", default=DEFAULT_FIXTURE_TAG)
    p_and.add_argument("--env", default="staging")
    p_and.add_argument("--project", default="raft-android")
    p_and.add_argument("--run-kind", default="baseline")
    p_and.add_argument("--ab-session-id")
    p_and.add_argument("--ab-arm", choices=("base", "head"))
    p_and.add_argument("--iteration", type=int)
    p_and.add_argument("--calibration-injected-ms", type=float)
    p_and.add_argument("--thermal-start")
    p_and.add_argument("--thermal-end")
    p_and.add_argument("--duration-ms", type=float)
    p_and.add_argument("--ttfd-ms", type=float)
    p_and.add_argument("--window-ms", type=float)
    p_and.add_argument("--gfxinfo")
    p_and.add_argument(
        "--exclude-window-layout-frames",
        action="store_true",
        help="Opt-in to drop PROFILEDATA frames with FLAG_WINDOW_LAYOUT_CHANGED (Flags & 1)",
    )
    p_and.add_argument("--meminfo")
    p_and.add_argument("--thermal-start-file")
    p_and.add_argument("--thermal-end-file")
    p_and.add_argument("--display")
    p_and.add_argument("--logcat")
    p_and.add_argument("--perfetto-frames")
    p_and.add_argument("--perfetto-main")
    p_and.add_argument("--perfetto-render")
    p_and.add_argument("--perfetto-thread-cpu")
    p_and.add_argument("--perfetto-trace-bounds")
    p_and.add_argument("--perfetto-compose")
    p_and.add_argument("--perfetto-memory")
    p_and.add_argument("--trace-path")
    p_and.add_argument("--trace-link")
    p_and.add_argument("--taken-at")
    p_and.add_argument("--out-run")
    p_and.add_argument("--out-diagnose")
    p_and.add_argument(
        "--append",
        action="store_true",
        help="Append rows to --out-run / --out-diagnose instead of overwriting",
    )

    # parse-ios
    p_ios = sub.add_parser(
        "parse-ios",
        help="Parse iOS xctrace XML exports and signpost/app logs into ScopeDB JSONL",
    )
    _add_common_capture_args(p_ios, default_project="raft-ios", default_build_type="release-dsym")
    p_ios.add_argument("--hitches-xml")
    p_ios.add_argument("--time-profile-xml")
    p_ios.add_argument("--thermal-xml")
    p_ios.add_argument("--metal-xml")
    p_ios.add_argument("--signpost-xml")
    p_ios.add_argument("--app-log")
    p_ios.add_argument("--mem-peak-mb", type=float)
    p_ios.add_argument("--frame-count", type=int, help="Explicit frame sample count for 0-hitch/hitch-only traces")
    p_ios.add_argument("--process-name", help="Filter xctrace XML rows to this process name (case-insensitive)")

    # ab-verdict
    p_ab = sub.add_parser("ab-verdict", help="Evaluate paired interleaved A/B runs")
    p_ab.add_argument("input_jsonl", help="JSONL file containing paired base/head mobile_runs rows")
    p_ab.add_argument(
        "--metric",
        help=(
            "Primary metric column or segments.<key> (e.g. segments.slow_frames_gt_8_3ms_ratio, "
            "segments.slow_frames_gt_16_7ms_ratio, segments.ime_animation_elapsed_p50_ms; "
            "defaults to scenario primary KPI)"
        ),
    )
    p_ab.add_argument("--min-pairs", type=int, default=6)
    p_ab.add_argument("--alpha", type=float, default=0.05)
    p_ab.add_argument("--rel-floor", type=float, default=0.05)
    p_ab.add_argument("--noise-multiplier", type=float, default=2.0)
    p_ab.add_argument("--abs-floor-ms", type=float)
    p_ab.add_argument("--higher-is-better", action="store_true")
    p_ab.add_argument("--no-filter-thermal", action="store_true")
    p_ab.add_argument(
        "--strict-thermal",
        action="store_true",
        help="Fail closed as invalid_cohort if any run has missing or unrecognized thermal telemetry",
    )
    p_ab.add_argument("--out", help="Optional output JSON path")

    # calibrate
    p_cal = sub.add_parser("calibrate", help="Check synthetic stall / slow-frame calibration sensitivity")
    p_cal.add_argument("--base", help="JSONL file with un-injected calibration baseline rows")
    p_cal.add_argument("--injected", help="JSONL file with synthetic stall-injected calibration rows")
    p_cal.add_argument(
        "--input",
        dest="combined_input",
        help="Single combined JSONL split by calibration_injected_ms (null/0 vs >0)",
    )
    p_cal.add_argument(
        "--metric",
        help=(
            "Calibration metric column or segments.<key> (e.g. segments.slow_frames_gt_8_3ms_ratio; "
            "defaults to scenario calibration metric)"
        ),
    )
    p_cal.add_argument(
        "--mode",
        choices=("latency_ms", "slow_frames"),
        help="Calibration mode (defaults to scenario calibration mode)",
    )
    p_cal.add_argument("--injected-ms", type=float, default=200.0)
    p_cal.add_argument("--expected-delta", type=float, help="Explicit expected delta for calibration check")
    p_cal.add_argument("--injected-slow-frames", type=int, help="Number of injected slow frames (slow_frames mode)")
    p_cal.add_argument("--window-ms", type=float, help="Capture window duration in ms (hitch_ms_per_s calibration)")
    p_cal.add_argument("--tolerance-ratio", type=float, default=0.25)
    p_cal.add_argument("--min-pairs", type=int, default=6)
    p_cal.add_argument("--alpha", type=float, default=0.05)
    p_cal.add_argument("--no-filter-thermal", action="store_true")
    p_cal.add_argument(
        "--strict-thermal",
        action="store_true",
        help="Fail closed as invalid_cohort if any calibration run has missing or unrecognized thermal telemetry",
    )
    p_cal.add_argument("--out", help="Optional output JSON path")

    # rc-gate
    p_rc = sub.add_parser(
        "rc-gate",
        help="Evaluate scenario-aware pre-release RC performance gate (SOP §6.2 #10 + Vitals/HIG/budgets)",
    )
    p_rc.add_argument("input_jsonl", nargs="+", help="One or more mobile_runs JSONL files for the RC candidate")
    p_rc.add_argument(
        "--baseline",
        nargs="+",
        help="Optional previous-release mobile_runs JSONL file(s) for fixed-budget slow-frame trend delta",
    )
    p_rc.add_argument(
        "--suite",
        choices=tuple(RC_GATE_SUITES.keys()),
        help="Named scenario suite preset (core, large-server, ds, all); overridden by explicit --scenarios",
    )
    p_rc.add_argument(
        "--scenarios",
        nargs="+",
        help="Target scenarios to evaluate (defaults to --suite or core: thread_open channel_switch)",
    )
    p_rc.add_argument(
        "--require-scenarios",
        nargs="+",
        help="Scenarios that must be present with at least --min-runs valid captures",
    )
    p_rc.add_argument("--min-runs", type=int, default=1, help="Minimum valid runs per (project, scenario, hz tier)")
    p_rc.add_argument(
        "--require-large-fixture",
        action="store_true",
        help="Fail the gate unless fixture_tag == mobile-bench-large-v1",
    )
    p_rc.add_argument(
        "--slow-frame-warn-delta",
        type=float,
        default=SLOW_FRAME_RATIO_REGRESSION_WARN_DELTA,
        help="Warn when fixed-budget slow-frame ratio regresses by more than this delta vs --baseline (default: 0.05)",
    )
    p_rc.add_argument("--max-http-requests", type=int, help="Hard ceiling for segments.http_request_count")
    p_rc.add_argument(
        "--max-http-exact-duplicates",
        type=int,
        help="Hard ceiling for segments.http_exact_duplicate_request_count",
    )
    p_rc.add_argument(
        "--max-ds-redundant-recomp",
        type=int,
        default=DEFAULT_DS_REDUNDANT_RECOMP_FAIL,
        help="Budget ceiling for segments.ds_recomp_redundant_count (default: 0)",
    )
    p_rc.add_argument(
        "--max-ds-recomp-per-item",
        type=int,
        help="Optional ceiling for segments.ds_recomp_max_per_item_count",
    )
    p_rc.add_argument(
        "--max-ds-node-updates",
        type=int,
        default=DEFAULT_DS_NODE_UPDATES_LIMIT,
        help="Budget ceiling for segments.ds_node_updates_count on unchanged recomposition (default: 0)",
    )
    p_rc.add_argument(
        "--max-ds-node-creates",
        type=int,
        help="Optional ceiling for segments.ds_node_creates_count",
    )
    p_rc.add_argument(
        "--strict-ds-recomp",
        action="store_true",
        help="Escalate DS recomposition / Modifier.Node budget breaches from WARN to FAIL",
    )
    p_rc.add_argument("--no-filter-thermal", action="store_true")
    p_rc.add_argument(
        "--strict-thermal",
        action="store_true",
        help="Fail closed when any evaluated run has missing or unrecognized thermal telemetry",
    )
    p_rc.add_argument(
        "--fail-on-warn",
        action="store_true",
        help="Exit 1 on WARN in addition to FAIL",
    )
    p_rc.add_argument(
        "--format",
        choices=("markdown", "json"),
        default="markdown",
        help="Output format (default: markdown table for release issues)",
    )
    p_rc.add_argument("--out", help="Optional output file path")

    # triage-bundle
    p_tri = sub.add_parser(
        "triage-bundle",
        help="Triage a raft-diagnostics.zip, raft-diagnostics.jsonl, or raw log file into an actionable perf report",
    )
    p_tri.add_argument("bundle_path", help="Path to raft-diagnostics.zip, .jsonl, .log, or directory")
    p_tri.add_argument(
        "--refresh-hz",
        type=float,
        default=120.0,
        help="Target display refresh rate for nav transition thresholds (default: 120)",
    )
    p_tri.add_argument("--top-n", type=int, default=10, help="Max rows in top spikes / endpoints tables (default: 10)")
    p_tri.add_argument("--fail-on-warn", action="store_true", help="Exit 1 on WARN in addition to FAIL")
    p_tri.add_argument(
        "--format",
        choices=("markdown", "json"),
        default="markdown",
        help="Output format (default: markdown)",
    )
    p_tri.add_argument("--out", help="Optional output file path")

    return parser


def _cmd_scenarios(args: argparse.Namespace) -> int:
    specs = list_scenarios()
    if args.as_json:
        print(json.dumps([s.to_dict() for s in specs], indent=2))
        return 0
    for spec in specs:
        segs = ", ".join(spec.required_segments)
        print(
            f"{spec.name:24s} kpi={spec.primary_kpi:14s} ios_kpi={spec.ios_primary_kpi:14s} "
            f"cal={spec.calibration_mode}:{spec.calibration_metric} "
            f"warm={spec.default_warm_state:12s} fixture={spec.fixture_tag} segments=[{segs}]"
        )
    return 0


def _cmd_validate(args: argparse.Namespace) -> int:
    had_errors = False
    for path in args.files:
        errors = validate_jsonl_file(path, args.kind)
        if errors:
            had_errors = True
            print(f"INVALID {path} ({len(errors)} error(s)):", file=sys.stderr)
            for err in errors:
                print(f"  - {err}", file=sys.stderr)
        else:
            print(f"OK {path} ({args.kind})")
    return 1 if had_errors else 0


def _emit_capture_rows(
    run_row: dict[str, Any],
    diag_row: dict[str, Any],
    out_run: str | None,
    out_diagnose: str | None,
    *,
    append: bool = False,
) -> int:
    if out_run:
        write_jsonl(out_run, [run_row], kind="run", append=append)
    if out_diagnose:
        write_jsonl(out_diagnose, [diag_row], kind="diagnose", append=append)
    if not out_run and not out_diagnose:
        print(json.dumps({"run": run_row, "diagnose": diag_row}, indent=2))
    return 0


def _cmd_parse_android(args: argparse.Namespace) -> int:
    if args.emit_perfetto_config:
        try:
            cfg = build_perfetto_config(
                package=args.package,
                duration_ms=args.config_duration_ms,
                include_perf=args.include_perf,
                perf_frequency_hz=args.perf_frequency_hz,
                perf_ring_buffer_pages=args.perf_ring_buffer_pages,
                perf_buffer_kb=args.perf_buffer_kb,
            )
        except ValueError as exc:
            print(f"Error: {exc}", file=sys.stderr)
            return 2
        print(cfg, end="")
        return 0

    required = (
        "run_id",
        "commit_sha",
        "app_version",
        "app_build",
        "scenario",
        "device_id",
        "device_model",
        "os_version",
    )
    missing = [f"--{k.replace('_', '-')}" for k in required if not getattr(args, k)]
    if missing:
        print(f"Missing required arguments: {', '.join(missing)}", file=sys.stderr)
        return 2

    try:
        run_row, diag_row = parse_android_capture(
            run_id=args.run_id,
            diagnose_run_id=args.diagnose_run_id,
            commit_sha=args.commit_sha,
            app_version=args.app_version,
            app_build=args.app_build,
            build_type=args.build_type,
            scenario=args.scenario,
            device_id=args.device_id,
            device_model=args.device_model,
            os_version=args.os_version,
            package=args.package,
            layout_mode=args.layout_mode,
            refresh_hz=args.refresh_hz,
            warm_state=args.warm_state,
            fixture_tag=args.fixture_tag,
            env=args.env,
            project=args.project,
            run_kind=args.run_kind,
            ab_session_id=args.ab_session_id,
            ab_arm=args.ab_arm,
            iteration=args.iteration,
            calibration_injected_ms=args.calibration_injected_ms,
            thermal_start=args.thermal_start,
            thermal_end=args.thermal_end,
            duration_ms=args.duration_ms,
            ttfd_ms=args.ttfd_ms,
            window_ms=args.window_ms,
            gfxinfo_text=_read_optional_text(args.gfxinfo),
            exclude_window_layout_frames=args.exclude_window_layout_frames,
            meminfo_text=_read_optional_text(args.meminfo),
            thermal_start_text=_read_optional_text(args.thermal_start_file),
            thermal_end_text=_read_optional_text(args.thermal_end_file),
            display_text=_read_optional_text(args.display),
            logcat_text=_read_optional_text(args.logcat),
            perfetto_frame_timeline=_read_optional_text(args.perfetto_frames),
            perfetto_main_thread=_read_optional_text(args.perfetto_main),
            perfetto_render_thread=_read_optional_text(args.perfetto_render),
            perfetto_thread_cpu=_read_optional_text(args.perfetto_thread_cpu),
            perfetto_trace_bounds=_read_optional_text(args.perfetto_trace_bounds),
            perfetto_compose_recomp=_read_optional_text(args.perfetto_compose),
            perfetto_memory=_read_optional_text(args.perfetto_memory),
            trace_path=args.trace_path,
            trace_link=args.trace_link,
            taken_at=args.taken_at,
        )
    except ValueError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    return _emit_capture_rows(run_row, diag_row, args.out_run, args.out_diagnose, append=args.append)


def _cmd_parse_ios(args: argparse.Namespace) -> int:
    if args.refresh_hz is None:
        print("Missing required argument: --refresh-hz (no silent 60Hz default)", file=sys.stderr)
        return 2

    try:
        run_row, diag_row = parse_xctrace_exports(
            run_id=args.run_id,
            diagnose_run_id=args.diagnose_run_id,
            commit_sha=args.commit_sha,
            app_version=args.app_version,
            app_build=args.app_build,
            build_type=args.build_type,
            scenario=args.scenario,
            device_id=args.device_id,
            device_model=args.device_model,
            os_version=args.os_version,
            layout_mode=args.layout_mode,
            refresh_hz=args.refresh_hz,
            warm_state=args.warm_state,
            fixture_tag=args.fixture_tag,
            env=args.env,
            project=args.project,
            run_kind=args.run_kind,
            ab_session_id=args.ab_session_id,
            ab_arm=args.ab_arm,
            iteration=args.iteration,
            calibration_injected_ms=args.calibration_injected_ms,
            window_ms=args.window_ms,
            frame_count=args.frame_count,
            process_name=args.process_name,
            thermal_start=args.thermal_start,
            thermal_end=args.thermal_end,
            duration_ms=args.duration_ms,
            ttfd_ms=args.ttfd_ms,
            mem_peak_mb=args.mem_peak_mb,
            hitches_xml=_read_optional_text(args.hitches_xml),
            time_profile_xml=_read_optional_text(args.time_profile_xml),
            thermal_xml=_read_optional_text(args.thermal_xml),
            metal_xml=_read_optional_text(args.metal_xml),
            signpost_xml=_read_optional_text(args.signpost_xml),
            app_log_text=_read_optional_text(args.app_log),
            trace_path=args.trace_path,
            trace_link=args.trace_link,
            taken_at=args.taken_at,
        )
    except ValueError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    return _emit_capture_rows(run_row, diag_row, args.out_run, args.out_diagnose, append=args.append)


def _cmd_ab_verdict(args: argparse.Namespace) -> int:
    rows = read_jsonl(args.input_jsonl)
    try:
        result = evaluate_ab(
            rows,
            primary_metric=args.metric,
            min_pairs=args.min_pairs,
            alpha=args.alpha,
            rel_floor=args.rel_floor,
            noise_multiplier=args.noise_multiplier,
            abs_floor_ms=args.abs_floor_ms,
            lower_is_better=not args.higher_is_better,
            filter_thermal=not args.no_filter_thermal,
            strict_thermal=args.strict_thermal,
        )
    except ValueError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    rendered = json.dumps(result, indent=2)
    if args.out:
        Path(args.out).write_text(rendered + "\n", encoding="utf-8")
    else:
        print(rendered)
    verdict = result["verdict"]
    if verdict in ("improved", "neutral"):
        return 0
    if verdict == "regressed":
        return 1
    return 2


def _is_zero_or_none_cal(val: Any) -> bool:
    return val is None or (isinstance(val, (int, float)) and not isinstance(val, bool) and float(val) == 0.0)


def _cmd_calibrate(args: argparse.Namespace) -> int:
    if args.combined_input:
        rows = read_jsonl(args.combined_input)
        base_rows = [r for r in rows if _is_zero_or_none_cal(r.get("calibration_injected_ms"))]
        injected_rows = [r for r in rows if not _is_zero_or_none_cal(r.get("calibration_injected_ms"))]
    elif args.base and args.injected:
        base_rows = read_jsonl(args.base)
        injected_rows = read_jsonl(args.injected)
    else:
        print("Provide either --input <combined.jsonl> or both --base and --injected", file=sys.stderr)
        return 2

    try:
        result = evaluate_calibration(
            base_rows,
            injected_rows,
            primary_metric=args.metric,
            mode=args.mode,
            injected_ms=args.injected_ms,
            expected_delta=args.expected_delta,
            injected_slow_frames=args.injected_slow_frames,
            window_ms=args.window_ms,
            tolerance_ratio=args.tolerance_ratio,
            min_pairs=args.min_pairs,
            alpha=args.alpha,
            filter_thermal=not args.no_filter_thermal,
            strict_thermal=args.strict_thermal,
        )
    except ValueError as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    rendered = json.dumps(result, indent=2)
    if args.out:
        Path(args.out).write_text(rendered + "\n", encoding="utf-8")
    else:
        print(rendered)
    return 0 if result.get("passed") else 1


def _cmd_rc_gate(args: argparse.Namespace) -> int:
    try:
        rows: list[dict[str, Any]] = []
        for path in args.input_jsonl:
            rows.extend(read_jsonl(path))
        baseline_rows: list[dict[str, Any]] | None = None
        if args.baseline:
            baseline_rows = []
            for path in args.baseline:
                baseline_rows.extend(read_jsonl(path))
        if args.scenarios:
            target_scenarios = args.scenarios
        elif args.suite:
            target_scenarios = list(RC_GATE_SUITES[args.suite])
        else:
            target_scenarios = list(RC_GATE_DEFAULT_SCENARIOS)
        report = evaluate_rc_gate(
            rows,
            baseline_rows=baseline_rows,
            scenarios=target_scenarios,
            require_scenarios=args.require_scenarios,
            min_runs=args.min_runs,
            require_large_fixture=args.require_large_fixture,
            filter_thermal=not args.no_filter_thermal,
            strict_thermal=args.strict_thermal,
            slow_frame_regression_warn_delta=args.slow_frame_warn_delta,
            max_http_requests=args.max_http_requests,
            max_http_exact_duplicates=args.max_http_exact_duplicates,
            max_ds_redundant_recomp=args.max_ds_redundant_recomp,
            max_ds_recomp_per_item=args.max_ds_recomp_per_item,
            max_ds_node_updates=args.max_ds_node_updates,
            max_ds_node_creates=args.max_ds_node_creates,
            strict_ds_recomp=args.strict_ds_recomp,
        )
        rendered = (
            json.dumps(report, indent=2)
            if args.format == "json"
            else format_rc_gate_markdown(report)
        )
        if args.out:
            out_path = Path(args.out)
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(rendered + "\n", encoding="utf-8")
        else:
            print(rendered)
    except (OSError, ValueError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    status = report["status"]
    if status == "PASS":
        return 0
    if status == "WARN":
        return 1 if args.fail_on_warn else 0
    return 1


def _cmd_triage_bundle(args: argparse.Namespace) -> int:
    try:
        report = triage_diagnostic_bundle(
            args.bundle_path,
            refresh_hz=args.refresh_hz,
            top_n=args.top_n,
        )
        rendered = (
            json.dumps(report, indent=2)
            if args.format == "json"
            else format_triage_markdown(report)
        )
        if args.out:
            out_path = Path(args.out)
            out_path.parent.mkdir(parents=True, exist_ok=True)
            out_path.write_text(rendered + "\n", encoding="utf-8")
        else:
            print(rendered)
    except (OSError, ValueError) as exc:
        print(f"Error: {exc}", file=sys.stderr)
        return 2
    status = report["status"]
    if status == "PASS":
        return 0
    if status == "WARN":
        return 1 if args.fail_on_warn else 0
    return 1


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    dispatch = {
        "scenarios": _cmd_scenarios,
        "validate": _cmd_validate,
        "parse-android": _cmd_parse_android,
        "parse-ios": _cmd_parse_ios,
        "ab-verdict": _cmd_ab_verdict,
        "calibrate": _cmd_calibrate,
        "rc-gate": _cmd_rc_gate,
        "triage-bundle": _cmd_triage_bundle,
    }
    return dispatch[args.subcommand](args)


if __name__ == "__main__":
    sys.exit(main())
