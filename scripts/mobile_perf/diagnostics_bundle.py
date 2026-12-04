"""Zero-dependency performance triage for Raft mobile feedback diagnostic bundles.

Ingests ``raft-diagnostics.zip``, ``raft-diagnostics.jsonl``, or plain Android/iOS
log files and produces an actionable performance triage report covering:
- Navigation transition frames (grouped by ``kind`` and ``from -> to``) against
  Apple HIG 120Hz / 60Hz ceilings
- ``jank_frame`` / ``frozen_frame`` / ``operation_slow`` spikes ranked by severity
- HTTP request fan-out, peak 1s bursts, and exact duplicate endpoint storms
- ``RaftStoreThreading`` violations (``store_write_off_dispatcher``,
  ``blocking_call_on_store_dispatcher``)
- IME animation stalls (``ime_animation_end``)
- Design System ``Modifier.Node`` & recomposition counters

Pure Python 3.10+ stdlib; zero third-party dependencies.
"""

from __future__ import annotations

import math
import re
import zipfile
from collections import defaultdict
from collections.abc import Iterable, Mapping, Sequence
from pathlib import Path
from typing import Any

from .log_markers import (
    HTTP_START_EVENT_RE,
    DsRecompAccumulator,
    HttpFanoutAccumulator,
    StoreThreadingAccumulator,
    unwrap_diagnostic_line,
)
from .rc_gate import (
    HIGH_HZ_LONGEST_FRAME_FAIL_MS,
    HIGH_HZ_LONGEST_FRAME_WARN_MS,
    HIGH_REFRESH_MIN_HZ,
    PUSH_JANK_RATIO_FAIL,
    PUSH_JANK_RATIO_WARN,
    STD_HZ_LONGEST_FRAME_FAIL_MS,
    STD_HZ_LONGEST_FRAME_WARN_MS,
)
from .schema import FROZEN_FRAME_MS, SEVERE_SLOW_FRAME_MS

_MAX_ZIP_MEMBER_BYTES = 64 * 1024 * 1024
_MAX_ZIP_TOTAL_BYTES = 128 * 1024 * 1024

_NAV_TRANSITION_RE = re.compile(r"(?:^|[\s:])nav_transition_frames(?:\s|$)")
_IME_END_RE = re.compile(r"(?:^|[\s:])ime_animation_end(?:\s|$)")
_JANK_SPIKE_RE = re.compile(r"(?:^|[\s:])(jank_frame|frozen_frame|operation_slow)(?:\s|$)")
_OPEN_TRACE_SUMMARY_RE = re.compile(r"(?:^|[\s:])open_trace_summary(?:\s|$)")


def _percentile(sorted_vals: Sequence[float], pct: float) -> float:
    if not sorted_vals:
        raise ValueError("Cannot compute percentile of empty sequence")
    if len(sorted_vals) == 1:
        return float(sorted_vals[0])
    pos = (pct / 100.0) * (len(sorted_vals) - 1)
    lo = int(math.floor(pos))
    hi = int(math.ceil(pos))
    if lo == hi:
        return float(sorted_vals[lo])
    frac = pos - lo
    return float(sorted_vals[lo] * (1.0 - frac) + sorted_vals[hi] * frac)


def _finite_pos(val: Any) -> float | None:
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        return None
    f = float(val)
    return f if (math.isfinite(f) and f > 0.0) else None


def _finite_non_neg(val: Any) -> float | None:
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        return None
    f = float(val)
    return f if (math.isfinite(f) and f >= 0.0) else None


def _read_bundle_lines(source: Path) -> tuple[list[str], list[str], str | None]:
    """Read diagnostic log lines safely from a zip, jsonl/log file, or directory."""
    sources_read: list[str] = []
    lines: list[str] = []
    summary_text: str | None = None

    if source.is_dir():
        candidates = sorted(
            p
            for p in source.rglob("*")
            if p.is_file() and p.suffix.lower() in (".jsonl", ".log", ".txt")
        )
        for cand in candidates:
            rel = str(cand.relative_to(source))
            text = cand.read_text(encoding="utf-8", errors="replace")
            sources_read.append(rel)
            if cand.name == "raft-diagnostics-summary.txt":
                summary_text = text
            else:
                lines.extend(text.splitlines())
        return lines, sources_read, summary_text

    if zipfile.is_zipfile(source):
        total_bytes = 0
        with zipfile.ZipFile(source, "r") as zf:
            infos = sorted(zf.infolist(), key=lambda i: i.filename)
            for info in infos:
                if info.is_dir():
                    continue
                name = info.filename
                lower = name.lower()
                if not (
                    lower.endswith(".jsonl")
                    or ".jsonl." in lower
                    or lower.endswith(".log")
                    or lower.endswith(".txt")
                ):
                    continue
                if info.file_size > _MAX_ZIP_MEMBER_BYTES:
                    continue
                if total_bytes >= _MAX_ZIP_TOTAL_BYTES:
                    break
                with zf.open(info, "r") as member_fp:
                    raw = member_fp.read(_MAX_ZIP_MEMBER_BYTES + 1)
                if len(raw) > _MAX_ZIP_MEMBER_BYTES:
                    continue
                if total_bytes + len(raw) > _MAX_ZIP_TOTAL_BYTES:
                    break
                total_bytes += len(raw)
                text = raw.decode("utf-8", errors="replace")
                sources_read.append(name)
                if name.endswith("raft-diagnostics-summary.txt"):
                    summary_text = text
                else:
                    lines.extend(text.splitlines())
        return lines, sources_read, summary_text

    text = source.read_text(encoding="utf-8", errors="replace")
    sources_read.append(source.name)
    lines.extend(text.splitlines())
    return lines, sources_read, summary_text


def triage_diagnostic_lines(
    lines: Iterable[str],
    *,
    refresh_hz: float = 120.0,
    source_name: str = "<stdin>",
    files_read: Sequence[str] = (),
    summary_text: str | None = None,
    top_n: int = 10,
) -> dict[str, Any]:
    """Analyze diagnostic log lines and produce a structured mobile perf triage report."""
    if not isinstance(refresh_hz, (int, float)) or isinstance(refresh_hz, bool) or not math.isfinite(refresh_hz) or refresh_hz <= 0:
        raise ValueError(f"refresh_hz must be a finite positive number, got {refresh_hz!r}")
    if isinstance(top_n, bool) or not isinstance(top_n, int) or top_n < 1:
        raise ValueError(f"top_n must be an integer >= 1, got {top_n!r}")

    is_high_hz = float(refresh_hz) >= HIGH_REFRESH_MIN_HZ
    push_warn_ms = HIGH_HZ_LONGEST_FRAME_WARN_MS if is_high_hz else STD_HZ_LONGEST_FRAME_WARN_MS
    push_fail_ms = HIGH_HZ_LONGEST_FRAME_FAIL_MS if is_high_hz else STD_HZ_LONGEST_FRAME_FAIL_MS

    http_acc = HttpFanoutAccumulator()
    store_acc = StoreThreadingAccumulator()
    ds_recomp_acc = DsRecompAccumulator()

    nav_groups: dict[tuple[str, str, str], dict[str, Any]] = defaultdict(
        lambda: {
            "count": 0,
            "first_frame_ms": [],
            "duration_ms": [],
            "longest_frame_ms": [],
            "p95_frame_ms": [],
            "frames": 0,
            "jank_frames": 0,
        }
    )
    spikes: list[dict[str, Any]] = []
    ime_elapsed: list[float] = []
    ime_timeouts = 0
    open_traces: list[dict[str, Any]] = []
    line_count = 0

    for raw_line in lines:
        line_count += 1
        msg, kv, tag, ts_ms = unwrap_diagnostic_line(raw_line)
        if not msg:
            continue

        if HTTP_START_EVENT_RE.search(msg):
            http_acc.observe(kv.get("path"), kv.get("method"), timestamp_ms=ts_ms)
            continue

        if store_acc.observe_line(msg, kv):
            continue

        ds_recomp_acc.observe_line(msg, kv)

        if _NAV_TRANSITION_RE.search(msg):
            kind = str(kv.get("kind") or "UNKNOWN").upper()
            from_page = str(kv.get("from") or "?")
            to_page = str(kv.get("to") or "?")
            bucket = nav_groups[(kind, from_page, to_page)]
            bucket["count"] += 1
            ff = _finite_non_neg(kv.get("firstFrameMs") if "firstFrameMs" in kv else kv.get("first_frame_ms"))
            if ff is not None:
                bucket["first_frame_ms"].append(ff)
            dur = _finite_pos(kv.get("durationMs") if "durationMs" in kv else kv.get("duration_ms"))
            if dur is not None:
                bucket["duration_ms"].append(dur)
            longest = _finite_pos(kv.get("longestFrameMs") if "longestFrameMs" in kv else kv.get("longest_frame_ms"))
            if longest is not None:
                bucket["longest_frame_ms"].append(longest)
            p95 = _finite_pos(kv.get("p95FrameMs") if "p95FrameMs" in kv else kv.get("p95_frame_ms"))
            if p95 is not None:
                bucket["p95_frame_ms"].append(p95)
            raw_frames = kv.get("frames")
            raw_jank = kv.get("jankFrames") if "jankFrames" in kv else kv.get("jank_frames")
            if isinstance(raw_frames, int) and not isinstance(raw_frames, bool) and raw_frames > 0:
                bucket["frames"] += raw_frames
                if isinstance(raw_jank, int) and not isinstance(raw_jank, bool) and raw_jank >= 0:
                    bucket["jank_frames"] += min(raw_jank, raw_frames)
            continue

        if _IME_END_RE.search(msg):
            el = _finite_pos(kv.get("elapsedMs") if "elapsedMs" in kv else kv.get("elapsed_ms"))
            if el is not None:
                ime_elapsed.append(el)
            if kv.get("timedOut") is True or kv.get("timed_out") is True:
                ime_timeouts += 1
            continue

        if _OPEN_TRACE_SUMMARY_RE.search(msg):
            dur = _finite_pos(kv.get("totalMs") if "totalMs" in kv else kv.get("durationMs"))
            shift_dp = _finite_non_neg(kv.get("totalShiftDp") if "totalShiftDp" in kv else kv.get("visible_shift_dp"))
            open_traces.append(
                {
                    "route": str(kv.get("route") or kv.get("channel") or "thread_open"),
                    "duration_ms": round(dur, 2) if dur is not None else None,
                    "shift_dp": round(shift_dp, 2) if shift_dp is not None else None,
                }
            )
            continue

        m_spike = _JANK_SPIKE_RE.search(msg)
        if m_spike:
            kind = m_spike.group(1)
            dur = _finite_pos(kv.get("durationMs") if "durationMs" in kv else kv.get("duration_ms"))
            if dur is not None:
                spikes.append(
                    {
                        "kind": kind,
                        "duration_ms": round(dur, 2),
                        "route": str(kv.get("route") or "unknown"),
                        "operation": str(kv.get("operation") or kv.get("phase") or "idle"),
                        "states": str(kv.get("states") or ""),
                        "tag": tag or "",
                    }
                )

    # Summarize navigation transitions.
    nav_rows: list[dict[str, Any]] = []
    worst_push_longest: float | None = None
    worst_push_jank: float | None = None
    for (kind, from_page, to_page), b in nav_groups.items():
        longest_max = round(max(b["longest_frame_ms"]), 2) if b["longest_frame_ms"] else None
        longest_p50 = round(_percentile(sorted(b["longest_frame_ms"]), 50.0), 2) if b["longest_frame_ms"] else None
        first_p50 = round(_percentile(sorted(b["first_frame_ms"]), 50.0), 2) if b["first_frame_ms"] else None
        dur_p50 = round(_percentile(sorted(b["duration_ms"]), 50.0), 2) if b["duration_ms"] else None
        jank_ratio = round(b["jank_frames"] / b["frames"], 4) if b["frames"] > 0 else None

        row_status = "PASS"
        if kind == "PUSH":
            if longest_max is not None:
                worst_push_longest = max(worst_push_longest or 0.0, longest_max)
                if longest_max > push_fail_ms:
                    row_status = "FAIL"
                elif longest_max > push_warn_ms:
                    row_status = "WARN"
            if jank_ratio is not None:
                worst_push_jank = max(worst_push_jank or 0.0, jank_ratio)
                if jank_ratio > PUSH_JANK_RATIO_FAIL:
                    row_status = "FAIL"
                elif jank_ratio > PUSH_JANK_RATIO_WARN and row_status == "PASS":
                    row_status = "WARN"

        nav_rows.append(
            {
                "kind": kind,
                "from": from_page,
                "to": to_page,
                "count": b["count"],
                "first_frame_p50_ms": first_p50,
                "duration_p50_ms": dur_p50,
                "longest_frame_p50_ms": longest_p50,
                "longest_frame_max_ms": longest_max,
                "jank_ratio": jank_ratio,
                "status": row_status,
            }
        )
    nav_rows.sort(
        key=lambda r: (
            0 if r["status"] == "FAIL" else 1 if r["status"] == "WARN" else 2,
            -(r["longest_frame_max_ms"] or 0.0),
            r["kind"],
            r["from"],
            r["to"],
        )
    )

    spikes.sort(key=lambda s: -s["duration_ms"])
    frozen_spike_count = sum(1 for s in spikes if s["duration_ms"] > FROZEN_FRAME_MS)
    severe_spike_count = sum(1 for s in spikes if s["duration_ms"] > SEVERE_SLOW_FRAME_MS)

    http_segments = http_acc.to_segments()
    http_extra = http_acc.to_extra(limit=top_n)
    store_segments = store_acc.to_segments()
    store_violations = store_acc.to_extra(limit=top_n)
    ds_segments = ds_recomp_acc.to_segments()
    ds_components = ds_recomp_acc.to_extra(limit=top_n)
    ds_node_components = ds_recomp_acc.to_node_components(limit=top_n)
    ds_node_routes = ds_recomp_acc.to_node_routes(limit=max(top_n, 20))
    ds_node_mode = ds_recomp_acc.node_counter_mode

    findings: list[str] = []
    status = "PASS"

    def _bump(level: str, msg_text: str) -> None:
        nonlocal status
        rank = {"PASS": 0, "WARN": 1, "FAIL": 2}
        if rank[level] > rank[status]:
            status = level
        findings.append(f"[{level}] {msg_text}")

    if frozen_spike_count > 0:
        _bump(
            "FAIL",
            f"Android Vitals frozen frames (>700ms): {frozen_spike_count} spike(s), worst {spikes[0]['duration_ms']:.1f}ms on route={spikes[0]['route']} op={spikes[0]['operation']}",
        )
    elif severe_spike_count > 0:
        _bump(
            "WARN",
            f"Severe slow frames (>100ms): {severe_spike_count} spike(s), worst {spikes[0]['duration_ms']:.1f}ms on route={spikes[0]['route']}",
        )

    if store_acc.total_violations > 0:
        top_v = store_violations[0]
        _bump(
            "FAIL",
            f"Store threading violations: {store_acc.total_violations} total (top: {top_v['kind']} {top_v['subject']} on {top_v['thread']} x{top_v['count']})",
        )

    if worst_push_longest is not None and worst_push_longest > push_fail_ms:
        worst_nav = next((r for r in nav_rows if r["kind"] == "PUSH"), nav_rows[0])
        _bump(
            "FAIL",
            f"Nav PUSH longest frame {worst_push_longest:.1f}ms > {push_fail_ms:.0f}ms ({int(round(refresh_hz))}Hz budget) on {worst_nav['from']} -> {worst_nav['to']}",
        )
    elif worst_push_longest is not None and worst_push_longest > push_warn_ms:
        _bump(
            "WARN",
            f"Nav PUSH longest frame {worst_push_longest:.1f}ms > {push_warn_ms:.0f}ms warn ({int(round(refresh_hz))}Hz budget)",
        )

    if worst_push_jank is not None and worst_push_jank > PUSH_JANK_RATIO_FAIL:
        _bump("FAIL", f"Nav PUSH jank ratio {worst_push_jank * 100.0:.1f}% > {PUSH_JANK_RATIO_FAIL * 100.0:.0f}%")
    elif worst_push_jank is not None and worst_push_jank > PUSH_JANK_RATIO_WARN:
        _bump("WARN", f"Nav PUSH jank ratio {worst_push_jank * 100.0:.1f}% > {PUSH_JANK_RATIO_WARN * 100.0:.0f}%")

    exact_dups = http_segments.get("http_exact_duplicate_request_count", 0)
    if exact_dups > 2:
        dups = http_extra.get("http_duplicate_endpoints") or []
        top_ep = f" (top: {dups[0]['method']} {dups[0]['path']} x{dups[0]['count']})" if dups else ""
        _bump("FAIL", f"HTTP exact duplicate storm: {exact_dups} exact duplicate(s) out of {http_segments.get('http_request_count', 0)} requests{top_ep}")
    elif exact_dups > 0:
        _bump("WARN", f"HTTP exact duplicate requests: {exact_dups} out of {http_segments.get('http_request_count', 0)} requests")

    if ime_timeouts > 0:
        _bump("FAIL", f"IME animation timeouts: {ime_timeouts}")

    ds_red = ds_segments.get("ds_recomp_redundant_count")
    if ds_red is not None and ds_red > 0:
        _bump("WARN", f"DS redundant recompositions: {ds_red}")

    return {
        "status": status,
        "source": source_name,
        "files_read": list(files_read),
        "line_count": line_count,
        "refresh_hz": float(refresh_hz),
        "has_summary_txt": summary_text is not None,
        "findings": findings,
        "nav_transitions": nav_rows[: max(top_n, 20)],
        "jank_spikes": {
            "total_logged": len(spikes),
            "severe_gt_100ms_count": severe_spike_count,
            "frozen_gt_700ms_count": frozen_spike_count,
            "top_spikes": spikes[:top_n],
        },
        "http_fanout": {
            **http_segments,
            **http_extra,
        },
        "store_threading": {
            **store_segments,
            "total_violations": store_acc.total_violations,
            "violations": store_violations,
        },
        "ime_animations": {
            "count": len(ime_elapsed),
            "elapsed_p50_ms": round(_percentile(sorted(ime_elapsed), 50.0), 2) if ime_elapsed else None,
            "elapsed_max_ms": round(max(ime_elapsed), 2) if ime_elapsed else None,
            "timeout_count": ime_timeouts,
        },
        "ds_recomposition": {
            **ds_segments,
            "node_counter_mode": ds_node_mode,
            "node_by_component": ds_node_components,
            "nodes_by_route": ds_node_routes,
            "by_component": ds_components,
        },
        "open_traces": open_traces[:top_n],
    }


def triage_diagnostic_bundle(
    bundle_path: str | Path,
    *,
    refresh_hz: float = 120.0,
    top_n: int = 10,
) -> dict[str, Any]:
    """Read and triage a ``raft-diagnostics.zip``, ``.jsonl``, log file, or directory."""
    path = Path(bundle_path)
    if not path.exists():
        raise FileNotFoundError(f"Diagnostic bundle not found: {path}")
    lines, files_read, summary_text = _read_bundle_lines(path)
    return triage_diagnostic_lines(
        lines,
        refresh_hz=refresh_hz,
        source_name=str(path),
        files_read=files_read,
        summary_text=summary_text,
        top_n=top_n,
    )


def format_triage_markdown(report: Mapping[str, Any]) -> str:
    """Render a diagnostic bundle triage report as concise, high-density Markdown."""
    status = report.get("status", "PASS")
    hz = int(round(float(report.get("refresh_hz", 120.0))))
    lines = [
        f"### Mobile Diagnostic Bundle Triage: **{status}** ({hz}Hz target)",
        f"- Source: `{report.get('source', '')}` ({report.get('line_count', 0)} lines across {len(report.get('files_read') or [])} file(s))",
    ]
    findings = report.get("findings") or []
    if findings:
        lines.append("")
        lines.append("#### Findings")
        for f in findings:
            lines.append(f"- {f}")
    else:
        lines.append("- No performance violations detected.")

    nav = report.get("nav_transitions") or []
    if nav:
        lines.extend(
            [
                "",
                "#### Navigation Transitions",
                "| Kind | Route | Runs | First Frame p50 | Longest Frame (p50 / max) | Jank Ratio | Verdict |",
                "| --- | --- | ---: | ---: | ---: | ---: | --- |",
            ]
        )
        for row in nav:
            ff = f"{row['first_frame_p50_ms']:.1f} ms" if row["first_frame_p50_ms"] is not None else "—"
            lp50 = f"{row['longest_frame_p50_ms']:.1f}" if row["longest_frame_p50_ms"] is not None else "—"
            lmax = f"{row['longest_frame_max_ms']:.1f} ms" if row["longest_frame_max_ms"] is not None else "—"
            jr = f"{row['jank_ratio'] * 100.0:.1f}%" if row["jank_ratio"] is not None else "—"
            lines.append(
                f"| `{row['kind']}` | `{row['from']} -> {row['to']}` | {row['count']} | {ff} | {lp50} / {lmax} | {jr} | **{row['status']}** |"
            )

    jank = report.get("jank_spikes") or {}
    top_spikes = jank.get("top_spikes") or []
    if top_spikes:
        lines.extend(
            [
                "",
                f"#### Top Jank / Frozen Spikes (total={jank.get('total_logged', 0)}, >100ms={jank.get('severe_gt_100ms_count', 0)}, >700ms={jank.get('frozen_gt_700ms_count', 0)})",
                "| Kind | Duration | Route | Operation |",
                "| --- | ---: | --- | --- |",
            ]
        )
        for sp in top_spikes:
            lines.append(
                f"| `{sp['kind']}` | {sp['duration_ms']:.1f} ms | `{sp['route']}` | `{sp['operation']}` |"
            )

    http = report.get("http_fanout") or {}
    if http.get("http_request_count"):
        burst = http.get("http_peak_1s_burst")
        burst_str = f", peak 1s burst={burst}" if burst is not None else ""
        lines.extend(
            [
                "",
                f"#### HTTP Fan-Out (total={http['http_request_count']}, path-dup={http.get('http_duplicate_request_count', 0)}, exact-dup={http.get('http_exact_duplicate_request_count', 0)}{burst_str})",
            ]
        )
        dups = http.get("http_duplicate_endpoints") or []
        if dups:
            lines.append("| Method | Endpoint | Count | Exact Dups |")
            lines.append("| --- | --- | ---: | ---: |")
            for d in dups:
                lines.append(f"| `{d['method']}` | `{d['path']}` | {d['count']} | {d['exact_duplicate_count']} |")

    store = report.get("store_threading") or {}
    if store.get("total_violations"):
        lines.extend(
            [
                "",
                f"#### Store Threading Violations ({store['total_violations']})",
                "| Kind | Subject | Thread | Count |",
                "| --- | --- | --- | ---: |",
            ]
        )
        for v in store.get("violations") or []:
            lines.append(f"| `{v['kind']}` | `{v['subject']}` | `{v['thread']}` | {v['count']} |")

    ds = report.get("ds_recomposition") or {}
    if any(k in ds for k in ("ds_node_updates_count", "ds_node_creates_count", "ds_recomp_total_count")):
        mode = ds.get("node_counter_mode")
        mode_suffix = f" ({mode})" if mode else ""
        lines.extend(
            [
                "",
                f"#### Design System Recomposition & Modifier.Node{mode_suffix}",
                f"- `ds_node_updates_count`: {ds.get('ds_node_updates_count', '—')}, `ds_node_creates_count`: {ds.get('ds_node_creates_count', '—')}, `ds_recomp_total_count`: {ds.get('ds_recomp_total_count', '—')}, `ds_recomp_redundant_count`: {ds.get('ds_recomp_redundant_count', '—')}",
            ]
        )
        node_comps = ds.get("node_by_component") or []
        if node_comps:
            lines.extend(
                [
                    "| Modifier | Creates | Updates |",
                    "| --- | ---: | ---: |",
                ]
            )
            for row in node_comps:
                lines.append(f"| `{row['component']}` | {row['creates']} | {row['updates']} |")
        node_routes = ds.get("nodes_by_route") or []
        if node_routes:
            lines.extend(
                [
                    "",
                    "| Route | Node Updates | Node Creates |",
                    "| --- | ---: | ---: |",
                ]
            )
            for row in node_routes:
                suffix = " (cumulative)" if row.get("cumulative") else (" (reset)" if row.get("counter_reset") else "")
                lines.append(f"| `{row['route']}`{suffix} | {row['updates']} | {row['creates']} |")

    return "\n".join(lines)
