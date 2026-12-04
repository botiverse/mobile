"""Shared log-marker parsers for HTTP fan-out, store-threading violations, and DS recomposition.

Used by ``android_perfetto.py``, ``ios_xctrace.py``, and ``diagnostics_bundle.py`` so
Android, iOS, and user feedback diagnostic bundles share one canonical wire contract.

Pure Python 3.10+ stdlib; zero third-party dependencies.
"""

from __future__ import annotations

import json
import math
import re
from collections import Counter, deque
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlsplit

HTTP_START_EVENT_RE = re.compile(r"(?:^|[\s:])slock_http_execute_start(?:\s|$)")
STORE_WRITE_VIOLATION_RE = re.compile(r"(?:^|[\s:])store_write_off_dispatcher(?:\s|$)")
STORE_BLOCKING_VIOLATION_RE = re.compile(r"(?:^|[\s:])blocking_call_on_store_dispatcher(?:\s|$)")
DS_NODES_EVENT_RE = re.compile(r"(?:^|[\s:])ds_nodes(?:\s|$)")
DS_NODE_COMPONENT_RE = re.compile(r"(?:^|[\s:])ds_node(?:\s|$)")
DS_RECOMP_EVENT_RE = re.compile(r"(?:^|[\s:])ds_recomp(?:\s|$)")
DS_RECOMP_SUMMARY_RE = re.compile(r"(?:^|[\s:])ds_recomp_summary(?:\s|$)")

_KV_PAIR_RE = re.compile(r"([A-Za-z_][A-Za-z0-9_.-]*)=(\"[^\"]*\"|'[^']*'|[^\s,;}\]]+)")
_INT_RE = re.compile(r"^-?\d+$")
_FLOAT_RE = re.compile(r"^-?\d+\.\d+$")


def coerce_kv_value(raw: str) -> Any:
    """Coerce a raw log ``key=value`` token into int, float, bool, or str."""
    cleaned = raw.strip().strip('"').strip("'").rstrip(",;)")
    if not cleaned:
        return ""
    if _INT_RE.match(cleaned):
        return int(cleaned)
    if _FLOAT_RE.match(cleaned):
        val = float(cleaned)
        return val if math.isfinite(val) else cleaned
    lower = cleaned.lower()
    if lower == "true":
        return True
    if lower == "false":
        return False
    return cleaned


def parse_kv_pairs(text: str) -> dict[str, Any]:
    """Extract ``key=value`` tokens from a plain log line or JSON-wrapped diagnostic line."""
    out: dict[str, Any] = {}
    for key, val in _KV_PAIR_RE.findall(text):
        out[key] = coerce_kv_value(val)
    return out


def unwrap_diagnostic_line(raw_line: str) -> tuple[str, dict[str, Any], str | None, float | None]:
    """Unwrap either a raw log line or a ``raft-diagnostics.jsonl`` JSON object.

    Returns ``(message_text, kv_dict, tag, timestamp_ms)``.
    """
    stripped = raw_line.strip()
    if not stripped:
        return "", {}, None, None

    if stripped.startswith("{") and stripped.endswith("}"):
        try:
            obj = json.loads(stripped)
        except json.JSONDecodeError:
            obj = None
        if isinstance(obj, dict):
            msg = obj.get("message")
            if not isinstance(msg, str):
                msg = obj.get("msg") if isinstance(obj.get("msg"), str) else stripped
            tag = obj.get("tag") if isinstance(obj.get("tag"), str) else None
            ts_ms = _parse_timestamp_ms(
                obj.get("tsMs")
                or obj.get("timestampMs")
                or obj.get("ts")
                or obj.get("timestamp")
                or obj.get("time")
            )
            kv = parse_kv_pairs(msg)
            for k, v in obj.items():
                if k in ("message", "msg", "tag", "level", "ts", "tsMs", "timestamp", "timestampMs", "time"):
                    continue
                if k not in kv and isinstance(v, (str, int, float, bool)):
                    kv[k] = v
            return msg, kv, tag, ts_ms

    return stripped, parse_kv_pairs(stripped), None, _parse_logcat_line_ts_ms(stripped)


def _parse_timestamp_ms(raw: Any) -> float | None:
    if isinstance(raw, bool) or raw is None:
        return None
    if isinstance(raw, (int, float)):
        fval = float(raw)
        if not math.isfinite(fval) or fval < 0:
            return None
        # Distinguish epoch seconds (~1e9) vs epoch milliseconds (~1e12).
        return fval * 1000.0 if 1e9 <= fval < 1e11 else fval
    if isinstance(raw, str):
        text = raw.strip()
        if not text:
            return None
        if _INT_RE.match(text) or _FLOAT_RE.match(text):
            return _parse_timestamp_ms(float(text))
        # ISO-8601 HH:MM:SS(.mmm) fallback within a session.
        m = re.search(r"(\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,6}))?", text)
        if m:
            hh, mm, ss, frac = m.groups()
            ms = int((frac or "0").ljust(3, "0")[:3])
            return ((int(hh) * 3600 + int(mm) * 60 + int(ss)) * 1000.0) + ms
    return None


def _parse_logcat_line_ts_ms(line: str) -> float | None:
    m = re.match(r"^(?:\d{4}-)?\d{2}-\d{2}[T\s](\d{2}):(\d{2}):(\d{2})(?:\.(\d{1,6}))?", line)
    if not m:
        return None
    hh, mm, ss, frac = m.groups()
    ms = int((frac or "0").ljust(3, "0")[:3])
    return ((int(hh) * 3600 + int(mm) * 60 + int(ss)) * 1000.0) + ms


def normalize_http_endpoint(raw_path: Any, raw_method: Any = None) -> tuple[str, str]:
    """Normalize an HTTP request into ``(METHOD, /path)`` (query/fragment stripped)."""
    method = str(raw_method).strip().upper() if raw_method is not None and str(raw_method).strip() else "GET"
    if raw_path is None:
        return method, "<unknown>"
    text = str(raw_path).strip()
    if not text:
        return method, "<unknown>"
    parsed = urlsplit(text)
    if parsed.scheme and parsed.netloc:
        path = parsed.path or "/"
    else:
        path = parsed.path or text.split("#", 1)[0].split("?", 1)[0]
    if len(path) > 1:
        path = path.rstrip("/")
    return method, path or "/"


def normalize_http_exact_key(raw_path: Any, raw_method: Any = None) -> tuple[str, str, str]:
    """Normalize an HTTP request into ``(METHOD, /path, canonical_sorted_query)``.

    Distinguishes true identical duplicate requests (same endpoint and same query
    parameters, e.g. ``4x /api/feature-flags/evaluate``) from distinct paginated calls
    (e.g. ``?offset=0`` vs ``?offset=50``).
    """
    method, path = normalize_http_endpoint(raw_path, raw_method)
    if raw_path is None:
        return method, path, ""
    text = str(raw_path).strip()
    if not text:
        return method, path, ""
    parsed = urlsplit(text)
    if not parsed.query:
        return method, path, ""
    pairs = sorted(parse_qsl(parsed.query, keep_blank_values=True))
    return method, path, urlencode(pairs)


def _as_non_neg_int(value: Any) -> int | None:
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        return None
    return value


class HttpFanoutAccumulator:
    """Accumulates ``slock_http_execute_start`` events with endpoint & exact-URL deduplication."""

    def __init__(self) -> None:
        self.endpoint_counts: Counter[tuple[str, str]] = Counter()
        self.exact_counts: Counter[tuple[str, str, str]] = Counter()
        self.endpoint_exact_dups: Counter[tuple[str, str]] = Counter()
        self._seen_exact: set[tuple[str, str, str]] = set()
        self._timestamps_ms: list[float] = []

    def observe(self, raw_path: Any, raw_method: Any = None, *, timestamp_ms: float | None = None) -> None:
        ep = normalize_http_endpoint(raw_path, raw_method)
        exact = normalize_http_exact_key(raw_path, raw_method)
        self.endpoint_counts[ep] += 1
        self.exact_counts[exact] += 1
        if exact in self._seen_exact:
            self.endpoint_exact_dups[ep] += 1
        else:
            self._seen_exact.add(exact)
        if timestamp_ms is not None and math.isfinite(timestamp_ms):
            self._timestamps_ms.append(timestamp_ms)

    @property
    def total_requests(self) -> int:
        return sum(self.endpoint_counts.values())

    @property
    def endpoint_duplicate_requests(self) -> int:
        return sum(cnt - 1 for cnt in self.endpoint_counts.values() if cnt > 1)

    @property
    def exact_duplicate_requests(self) -> int:
        return sum(cnt - 1 for cnt in self.exact_counts.values() if cnt > 1)

    def peak_burst(self, window_ms: float = 1000.0) -> int | None:
        if not self._timestamps_ms:
            return None
        ordered = sorted(self._timestamps_ms)
        q: deque[float] = deque()
        best = 0
        for ts in ordered:
            q.append(ts)
            while q and ts - q[0] > window_ms:
                q.popleft()
            if len(q) > best:
                best = len(q)
        return best

    def top_endpoints(self, *, limit: int = 10, duplicates_only: bool = False) -> list[dict[str, Any]]:
        rows: list[dict[str, Any]] = []
        for (method, path), count in self.endpoint_counts.items():
            if duplicates_only and count <= 1:
                continue
            rows.append(
                {
                    "method": method,
                    "path": path,
                    "count": count,
                    "exact_duplicate_count": self.endpoint_exact_dups.get((method, path), 0),
                }
            )
        rows.sort(key=lambda r: (-r["exact_duplicate_count"], -r["count"], r["method"], r["path"]))
        return rows[:limit]

    def to_segments(self) -> dict[str, int]:
        if not self.endpoint_counts:
            return {}
        return {
            "http_request_count": self.total_requests,
            "http_duplicate_request_count": self.endpoint_duplicate_requests,
            "http_exact_duplicate_request_count": self.exact_duplicate_requests,
        }

    def to_extra(self, *, limit: int = 10) -> dict[str, Any]:
        if not self.endpoint_counts:
            return {}
        out: dict[str, Any] = {
            "http_top_endpoints": self.top_endpoints(limit=limit, duplicates_only=False),
        }
        dups = self.top_endpoints(limit=limit, duplicates_only=True)
        if dups:
            out["http_duplicate_endpoints"] = dups
        burst = self.peak_burst(1000.0)
        if burst is not None:
            out["http_peak_1s_burst"] = burst
        return out


class StoreThreadingAccumulator:
    """Accumulates ``RaftStoreThreading`` violations from Android/iOS diagnostic logs."""

    def __init__(self) -> None:
        self.write_off_dispatcher_count: int = 0
        self.blocking_on_dispatcher_count: int = 0
        self._counts: Counter[tuple[str, str, str]] = Counter()

    def observe_line(self, line: str, kv: dict[str, Any]) -> bool:
        if STORE_WRITE_VIOLATION_RE.search(line):
            subject = str(kv.get("store") or "<unknown>").strip() or "<unknown>"
            thread = str(kv.get("thread") or "<unknown>").strip() or "<unknown>"
            self.write_off_dispatcher_count += 1
            self._counts[("store_write_off_dispatcher", subject, thread)] += 1
            return True
        if STORE_BLOCKING_VIOLATION_RE.search(line):
            subject = str(kv.get("operation") or kv.get("store") or "<unknown>").strip() or "<unknown>"
            thread = str(kv.get("thread") or "<unknown>").strip() or "<unknown>"
            self.blocking_on_dispatcher_count += 1
            self._counts[("blocking_call_on_store_dispatcher", subject, thread)] += 1
            return True
        return False

    @property
    def total_violations(self) -> int:
        return self.write_off_dispatcher_count + self.blocking_on_dispatcher_count

    def to_segments(self) -> dict[str, int]:
        out: dict[str, int] = {}
        if self.write_off_dispatcher_count > 0:
            out["store_write_off_dispatcher_count"] = self.write_off_dispatcher_count
        if self.blocking_on_dispatcher_count > 0:
            out["blocking_call_on_store_dispatcher_count"] = self.blocking_on_dispatcher_count
        return out

    def to_extra(self, *, limit: int = 20) -> list[dict[str, Any]]:
        rows = [
            {"kind": kind, "subject": subject, "thread": thread, "count": count}
            for (kind, subject, thread), count in self._counts.items()
        ]
        rows.sort(key=lambda r: (-r["count"], r["kind"], r["subject"], r["thread"]))
        return rows[:limit]


class DsRecompAccumulator:
    """Accumulates Design System ``Modifier.Node`` and Compose recomposition telemetry lines.

    Wire contracts (plain logcat/NSLog or ``raft-diagnostics.jsonl`` JSON lines):
    - Cumulative ``RaftModifierCounters`` route/detach snapshots (#6432, ``SlockPerf``):
      ``ds_nodes route=<leaving_route> ds_node_updates_count=0 ds_node_creates_count=600``
      followed by per-modifier cumulative breakdown lines:
      ``ds_node component=raftClickable creates=400 updates=0``
      When 2+ ``ds_nodes`` snapshots appear in a capture, adjacent snapshots are diffed
      (handling process-restart counter resets cleanly) to report the span delta and
      per-route breakdown.
    - Direct single-span ``SlockPerf`` summary line (backward compatible):
      ``phase=ds_list_scroll ds_node_updates_count=0 ds_node_creates_count=600``
    - Optional Compose recomposition lines:
      ``ds_recomp component=RaftButton count=12 redundant=4 maxPerItem=3``
      ``ds_recomp_summary total=48 redundant=0 maxPerItem=2``
    """

    def __init__(self) -> None:
        self._component_counts: Counter[str] = Counter()
        self._component_redundant: Counter[str] = Counter()
        self._component_max_per_item: dict[str, int] = {}
        self._summary_total: int | None = None
        self._summary_redundant: int | None = None
        self._summary_max_per_item: int | None = None
        self._node_snapshots: list[dict[str, Any]] = []
        self._direct_node_updates: int | None = None
        self._direct_node_creates: int | None = None
        self._seen_recomp: bool = False
        self._seen_node_counters: bool = False

    def observe_line(self, line: str, kv: dict[str, Any]) -> bool:
        matched = False

        # 1. Cumulative RaftModifierCounters route/detach snapshot (#6432):
        #    `ds_nodes route=<route> ds_node_updates_count=<int> ds_node_creates_count=<int>`
        if DS_NODES_EVENT_RE.search(line):
            node_updates = _as_non_neg_int(kv.get("ds_node_updates_count"))
            node_creates = _as_non_neg_int(kv.get("ds_node_creates_count"))
            if node_updates is not None or node_creates is not None:
                route = str(kv.get("route") or "unknown").strip() or "unknown"
                self._node_snapshots.append(
                    {
                        "route": route,
                        "updates": node_updates,
                        "creates": node_creates,
                        "components": {},
                    }
                )
                self._seen_node_counters = True
                matched = True
        # 2. Per-modifier cumulative line following `ds_nodes` (#6432):
        #    `ds_node component=<modifier> creates=<int> updates=<int>`
        elif DS_NODE_COMPONENT_RE.search(line):
            component = str(kv.get("component") or kv.get("name") or "").strip()
            creates = _as_non_neg_int(kv.get("creates"))
            updates = _as_non_neg_int(kv.get("updates"))
            if component and (creates is not None or updates is not None):
                if not self._node_snapshots:
                    self._node_snapshots.append(
                        {
                            "route": str(kv.get("route") or "unknown").strip() or "unknown",
                            "updates": None,
                            "creates": None,
                            "components": {},
                        }
                    )
                self._node_snapshots[-1]["components"][component] = (creates or 0, updates or 0)
                self._seen_node_counters = True
                matched = True
        else:
            # Direct/non-cumulative SlockPerf summary line carrying ds_node_* keys.
            node_updates = _as_non_neg_int(kv.get("ds_node_updates_count"))
            node_creates = _as_non_neg_int(kv.get("ds_node_creates_count"))
            if node_updates is not None:
                self._seen_node_counters = True
                self._direct_node_updates = max(self._direct_node_updates or 0, node_updates)
                matched = True
            if node_creates is not None:
                self._seen_node_counters = True
                self._direct_node_creates = max(self._direct_node_creates or 0, node_creates)
                matched = True

        # Also accept explicit ds_recomp_* segment keys directly on SlockPerf summary lines.
        explicit_total = _as_non_neg_int(kv.get("ds_recomp_total_count"))
        explicit_redundant = _as_non_neg_int(kv.get("ds_recomp_redundant_count"))
        explicit_max_item = _as_non_neg_int(kv.get("ds_recomp_max_per_item_count"))
        if explicit_total is not None or explicit_redundant is not None or explicit_max_item is not None:
            self._seen_recomp = True
            if explicit_total is not None:
                self._summary_total = max(self._summary_total or 0, explicit_total)
            if explicit_redundant is not None:
                self._summary_redundant = max(self._summary_redundant or 0, explicit_redundant)
            if explicit_max_item is not None:
                self._summary_max_per_item = max(self._summary_max_per_item or 0, explicit_max_item)
            matched = True

        if DS_RECOMP_SUMMARY_RE.search(line):
            total = _as_non_neg_int(kv.get("total"))
            if total is None:
                total = _as_non_neg_int(kv.get("totalCount"))
            if total is None:
                total = _as_non_neg_int(kv.get("count"))
            redundant = _as_non_neg_int(kv.get("redundant"))
            if redundant is None:
                redundant = _as_non_neg_int(kv.get("redundantCount"))
            max_item = _as_non_neg_int(kv.get("maxPerItem"))
            if max_item is None:
                max_item = _as_non_neg_int(kv.get("max_per_item"))
            if total is not None or redundant is not None or max_item is not None:
                self._seen_recomp = True
                if total is not None:
                    self._summary_total = max(self._summary_total or 0, total)
                if redundant is not None:
                    self._summary_redundant = max(self._summary_redundant or 0, redundant)
                if max_item is not None:
                    self._summary_max_per_item = max(self._summary_max_per_item or 0, max_item)
                return True
            return matched

        if DS_RECOMP_EVENT_RE.search(line):
            component = str(kv.get("component") or kv.get("name") or "").strip()
            count = _as_non_neg_int(kv.get("count"))
            if count is None:
                count = _as_non_neg_int(kv.get("recomp"))
            if count is None:
                count = _as_non_neg_int(kv.get("total"))
            redundant = _as_non_neg_int(kv.get("redundant"))
            if redundant is None:
                redundant = _as_non_neg_int(kv.get("redundantCount"))
            max_item = _as_non_neg_int(kv.get("maxPerItem"))
            if max_item is None:
                max_item = _as_non_neg_int(kv.get("max_per_item"))
            if count is None and redundant is None:
                return matched
            self._seen_recomp = True
            comp_key = component or "<unknown>"
            eff_count = count if count is not None else (redundant or 0)
            eff_redundant = min(redundant, eff_count) if redundant is not None else 0
            self._component_counts[comp_key] += eff_count
            self._component_redundant[comp_key] += eff_redundant
            if max_item is not None:
                self._component_max_per_item[comp_key] = max(
                    self._component_max_per_item.get(comp_key, 0),
                    min(max_item, eff_count),
                )
            return True

        return matched

    def _compute_node_summary(self) -> dict[str, Any]:
        if len(self._node_snapshots) >= 2:
            total_updates = 0
            total_creates = 0
            comp_creates: Counter[str] = Counter()
            comp_updates: Counter[str] = Counter()
            route_deltas: list[dict[str, Any]] = []

            for prev, curr in zip(self._node_snapshots, self._node_snapshots[1:]):
                prev_u = (
                    prev["updates"]
                    if prev["updates"] is not None
                    else sum(u for _, u in prev["components"].values())
                )
                prev_c = (
                    prev["creates"]
                    if prev["creates"] is not None
                    else sum(c for c, _ in prev["components"].values())
                )
                curr_u = (
                    curr["updates"]
                    if curr["updates"] is not None
                    else sum(u for _, u in curr["components"].values())
                )
                curr_c = (
                    curr["creates"]
                    if curr["creates"] is not None
                    else sum(c for c, _ in curr["components"].values())
                )
                reset = (curr_u < prev_u) or (curr_c < prev_c)
                if reset:
                    du = curr_u
                    dc = curr_c
                    for comp, (c, u) in curr["components"].items():
                        comp_creates[comp] += c
                        comp_updates[comp] += u
                else:
                    du = curr_u - prev_u
                    dc = curr_c - prev_c
                    for comp, (c, u) in curr["components"].items():
                        pc, pu = prev["components"].get(comp, (0, 0))
                        comp_creates[comp] += max(0, c - pc)
                        comp_updates[comp] += max(0, u - pu)
                total_updates += du
                total_creates += dc
                entry: dict[str, Any] = {"route": curr["route"], "updates": du, "creates": dc}
                if reset:
                    entry["counter_reset"] = True
                route_deltas.append(entry)

            return {
                "mode": "delta",
                "updates": total_updates,
                "creates": total_creates,
                "comp_creates": comp_creates,
                "comp_updates": comp_updates,
                "routes": route_deltas,
            }

        if len(self._node_snapshots) == 1:
            snap = self._node_snapshots[0]
            u = (
                snap["updates"]
                if snap["updates"] is not None
                else sum(val_u for _, val_u in snap["components"].values())
            )
            c = (
                snap["creates"]
                if snap["creates"] is not None
                else sum(val_c for val_c, _ in snap["components"].values())
            )
            comp_creates = Counter(
                {comp: val_c for comp, (val_c, _) in snap["components"].items() if val_c > 0}
            )
            comp_updates = Counter(
                {comp: val_u for comp, (_, val_u) in snap["components"].items() if val_u > 0}
            )
            return {
                "mode": "single_snapshot",
                "updates": u,
                "creates": c,
                "comp_creates": comp_creates,
                "comp_updates": comp_updates,
                "routes": [{"route": snap["route"], "updates": u, "creates": c, "cumulative": True}],
            }

        if self._direct_node_updates is not None or self._direct_node_creates is not None:
            return {
                "mode": "direct",
                "updates": self._direct_node_updates,
                "creates": self._direct_node_creates,
                "comp_creates": Counter(),
                "comp_updates": Counter(),
                "routes": [],
            }

        return {
            "mode": None,
            "updates": None,
            "creates": None,
            "comp_creates": Counter(),
            "comp_updates": Counter(),
            "routes": [],
        }

    @property
    def node_counter_mode(self) -> str | None:
        return self._compute_node_summary()["mode"]

    @property
    def node_snapshot_count(self) -> int:
        return len(self._node_snapshots)

    def to_segments(self) -> dict[str, int]:
        out: dict[str, int] = {}
        if self._seen_recomp:
            comp_total = sum(self._component_counts.values())
            comp_redundant = sum(self._component_redundant.values())
            total = max(comp_total, self._summary_total or 0)
            redundant = min(max(comp_redundant, self._summary_redundant or 0), total)
            out["ds_recomp_total_count"] = total
            out["ds_recomp_redundant_count"] = redundant
            max_candidates: list[int] = list(self._component_max_per_item.values())
            if self._summary_max_per_item is not None:
                max_candidates.append(self._summary_max_per_item)
            if max_candidates:
                out["ds_recomp_max_per_item_count"] = min(max(max_candidates), total)
        if self._seen_node_counters:
            summary = self._compute_node_summary()
            if summary["updates"] is not None:
                out["ds_node_updates_count"] = summary["updates"]
            if summary["creates"] is not None:
                out["ds_node_creates_count"] = summary["creates"]
        return out

    def to_extra(self, *, limit: int = 15) -> list[dict[str, Any]]:
        rows = [
            {
                "component": comp,
                "count": count,
                "redundant": self._component_redundant.get(comp, 0),
                **(
                    {"max_per_item": self._component_max_per_item[comp]}
                    if comp in self._component_max_per_item
                    else {}
                ),
            }
            for comp, count in self._component_counts.items()
        ]
        rows.sort(key=lambda r: (-r["redundant"], -r["count"], r["component"]))
        return rows[:limit]

    def to_node_components(self, *, limit: int = 15) -> list[dict[str, Any]]:
        summary = self._compute_node_summary()
        comp_creates: Counter[str] = summary["comp_creates"]
        comp_updates: Counter[str] = summary["comp_updates"]
        all_comps = set(comp_creates.keys()) | set(comp_updates.keys())
        rows = [
            {
                "component": comp,
                "creates": comp_creates.get(comp, 0),
                "updates": comp_updates.get(comp, 0),
            }
            for comp in all_comps
            if comp_creates.get(comp, 0) > 0 or comp_updates.get(comp, 0) > 0
        ]
        rows.sort(key=lambda r: (-r["updates"], -r["creates"], r["component"]))
        return rows[:limit]

    def to_node_routes(self, *, limit: int = 20) -> list[dict[str, Any]]:
        summary = self._compute_node_summary()
        return list(summary["routes"])[:limit]
