"""Registry of canonical mobile performance scenarios (core ``mobile-bench-v1`` + large-server ``mobile-bench-large-v1``)."""

from __future__ import annotations

from dataclasses import asdict, dataclass
from typing import Any

from .schema import (
    DS_RECOMP_SEGMENT_KEYS,
    FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS,
    FROZEN_FRAME_SEGMENT_KEYS,
    HTTP_FANOUT_SEGMENT_KEYS,
    STORE_THREADING_SEGMENT_KEYS,
)

DEFAULT_FIXTURE_TAG = "mobile-bench-v1"
LARGE_SERVER_FIXTURE_TAG = "mobile-bench-large-v1"
ANDROID_PACKAGE = "build.raft.app"
IOS_BUNDLE_ID = "build.raft.app"
IOS_PERF_TRACE_LAUNCH_ENV: dict[str, str] = {"SLOCK_PERFORMANCE_TRACE_RING_ENABLED": "1"}
IOS_PERF_TRACE_LAUNCH_ARGS: tuple[str, ...] = ("-SlockPerformanceTraceRingEnabled", "YES")
VALID_CALIBRATION_MODES: frozenset[str] = frozenset({"latency_ms", "slow_frames"})
VALID_GATE_PROFILES: frozenset[str] = frozenset(
    {"nav_push", "scroll_gesture", "cold_start", "interaction_latency"}
)

_COMMON_OPTIONAL_SEGMENTS: tuple[str, ...] = (
    FIXED_BUDGET_SLOW_FRAME_SEGMENT_KEYS
    + FROZEN_FRAME_SEGMENT_KEYS
    + HTTP_FANOUT_SEGMENT_KEYS
    + STORE_THREADING_SEGMENT_KEYS
    + DS_RECOMP_SEGMENT_KEYS
)

_IME_ANIMATION_OPTIONAL_SEGMENTS: tuple[str, ...] = (
    "compose_recomp_count",
    "ime_animation_count",
    "ime_animation_elapsed_p50_ms",
    "ime_animation_elapsed_p95_ms",
    "ime_animation_elapsed_max_ms",
    "ime_open_elapsed_p50_ms",
    "ime_close_elapsed_p50_ms",
    "ime_progress_frame_count",
    "ime_animation_timeout_count",
)

_NAV_TRANSITION_OPTIONAL_SEGMENTS: tuple[str, ...] = (
    "nav_transition_count",
    "nav_transition_duration_p50_ms",
    "nav_transition_duration_p95_ms",
    "nav_transition_duration_max_ms",
    "nav_transition_first_frame_p50_ms",
    "nav_transition_first_frame_max_ms",
    "nav_transition_longest_frame_max_ms",
    "nav_transition_frame_p95_max_ms",
    "nav_transition_frame_count",
    "nav_transition_jank_frame_count",
    "nav_transition_jank_ratio",
    "nav_transition_push_count",
    "nav_transition_push_duration_p50_ms",
    "nav_transition_push_duration_max_ms",
    "nav_transition_push_longest_frame_max_ms",
    "nav_transition_push_frame_p95_max_ms",
    "nav_transition_push_jank_ratio",
)


@dataclass(frozen=True)
class ScenarioSpec:
    """Declarative specification for one closed-loop mobile performance scenario."""

    name: str
    online_events: tuple[str, ...]
    description: str
    fixture_tag: str
    primary_kpi: str
    ios_primary_kpi: str
    secondary_kpis: tuple[str, ...]
    required_segments: tuple[str, ...]
    optional_segments: tuple[str, ...]
    default_warm_state: str
    android_capture: dict[str, Any]
    ios_capture: dict[str, Any]
    calibration_mode: str = "latency_ms"
    calibration_metric: str = "duration_ms"
    ios_calibration_metric: str = "duration_ms"
    gate_profile: str = "nav_push"
    duration_warn_ms: float | None = None
    duration_fail_ms: float | None = None
    http_request_warn_budget: int | None = None
    http_request_fail_budget: int | None = None

    def to_dict(self) -> dict[str, Any]:
        return asdict(self)


SCENARIOS: dict[str, ScenarioSpec] = {
    "cold_start": ScenarioSpec(
        name="cold_start",
        online_events=("mobile.cold_start", "startup"),
        description="Force-stopped cold launch to TTID/TTFD and first feed render on mobile-bench-v1.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="ttfd_ms",
        ios_primary_kpi="ttfd_ms",
        secondary_kpis=("duration_ms", "mem_peak_mb", "frame_p95_ms"),
        required_segments=(
            "process_init_ms",
            "compose_first_frame_ms",
            "auth_bootstrap_ms",
            "first_feed_render_ms",
        ),
        optional_segments=("frame_count", "ttid_ms") + _COMMON_OPTIONAL_SEGMENTS,
        default_warm_state="cold",
        calibration_mode="latency_ms",
        calibration_metric="ttfd_ms",
        ios_calibration_metric="ttfd_ms",
        gate_profile="cold_start",
        duration_warn_ms=1500.0,
        duration_fail_ms=2000.0,
        android_capture={
            "package": ANDROID_PACKAGE,
            "component": f"{ANDROID_PACKAGE}/.MainActivity",
            "duration_ms": 8000,
            "force_stop": True,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "ActivityTaskManager|SlockPerf|SlockPerfScene|cold_start",
            "calibration_mode": "latency_ms",
            "calibration_metric": "ttfd_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 8000,
            "cold_launch": True,
            "xctrace_templates": ("App Launch", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "ttfd_ms",
        },
    ),
    "channel_switch": ScenarioSpec(
        name="channel_switch",
        online_events=("mobile.frames.nav_transition",),
        description="Switch between channels/tabs and measure navigation transition latency and frames.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("ttfd_ms", "frame_p95_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "input_delay_ms",
            "network_ms",
            "recompose_layout_ms",
            "render_gpu_ms",
            "frame_count",
        ),
        optional_segments=(
            _COMMON_OPTIONAL_SEGMENTS
            + ("compose_recomp_count",)
            + _NAV_TRANSITION_OPTIONAL_SEGMENTS
        ),
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="nav_push",
        http_request_warn_budget=12,
        http_request_fail_budget=20,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 6000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockNavTransitionFrames|bottom_tab_|channel_switch|nav_transition",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 6000,
            "cold_launch": False,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "thread_scroll_ime": ScenarioSpec(
        name="thread_scroll_ime",
        online_events=("mobile.frames.scroll",),
        description="Sustained fling scroll across a dense thread with IME open/dismiss settle.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="frame_p95_ms",
        ios_primary_kpi="hitch_ms_per_s",
        secondary_kpis=("duration_ms", "frame_p50_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "ui_thread_ms",
            "recompose_ms",
            "render_thread_or_metal_ms",
            "ime_settle_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + _IME_ANIMATION_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="slow_frames",
        calibration_metric="slow_frame_ratio",
        ios_calibration_metric="hitch_ms_per_s",
        gate_profile="scroll_gesture",
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 10000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "swipe_count": 6,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockIme|thread_scroll|ime_settle|ime_animation_end",
            "calibration_mode": "slow_frames",
            "calibration_metric": "slow_frame_ratio",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 10000,
            "cold_launch": False,
            "swipe_count": 6,
            "xctrace_templates": ("Animation Hitches", "Metal System Trace", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "slow_frames",
            "calibration_metric": "hitch_ms_per_s",
        },
    ),
    "thread_reply_ime_toggle": ScenarioSpec(
        name="thread_reply_ime_toggle",
        online_events=("mobile.frames.ime_toggle", "SlockIme:ime_animation_end"),
        description=(
            "Repeated IME open/close toggles on a 2-layer stacked thread reply page "
            "(AppShell -> Channel -> Thread reply with long Markdown messages) capturing "
            "frame pacing, fixed-budget slow frames (>8.3ms / >16.7ms), recomposition, "
            "and ime_animation_end elapsed duration."
        ),
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="frame_p95_ms",
        ios_primary_kpi="hitch_ms_per_s",
        secondary_kpis=("duration_ms", "frame_p50_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "ui_thread_ms",
            "recompose_ms",
            "render_thread_or_metal_ms",
            "ime_settle_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + _IME_ANIMATION_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="slow_frames",
        calibration_metric="slow_frame_ratio",
        ios_calibration_metric="hitch_ms_per_s",
        gate_profile="scroll_gesture",
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 12000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "stack_depth": 2,
            "navigation_path": ("AppShell", "Channel", "ThreadReply"),
            "ime_toggle_count": 6,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockIme|ime_animation_end|thread_reply_ime_toggle|ime_settle",
            "calibration_mode": "slow_frames",
            "calibration_metric": "slow_frame_ratio",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 12000,
            "cold_launch": False,
            "stack_depth": 2,
            "navigation_path": ("AppShell", "Channel", "ThreadReply"),
            "ime_toggle_count": 6,
            "xctrace_templates": ("Animation Hitches", "Metal System Trace", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "slow_frames",
            "calibration_metric": "hitch_ms_per_s",
        },
    ),
    "composer_first_char": ScenarioSpec(
        name="composer_first_char",
        online_events=("first_char_latency",),
        description="First-character keystroke latency and frame pacing in the thread composer.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("frame_p95_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "first_char_p50_ms",
            "first_char_p95_ms",
            "key_to_state_ms",
            "text_layout_ms",
            "recompose_ms",
            "draw_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",),
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="interaction_latency",
        duration_warn_ms=50.0,
        duration_fail_ms=100.0,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 8000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "keystroke_count": 40,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|thread_composer|first_char_latency",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 8000,
            "cold_launch": False,
            "keystroke_count": 40,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "webview_open": ScenarioSpec(
        name="webview_open",
        online_events=("mobile.webview.load",),
        description="Open an interactive HTML Raft Artifact in the in-app WebView/WKWebView.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("mem_peak_mb", "ttfd_ms", "frame_p95_ms"),
        required_segments=(
            "container_init_ms",
            "prewarm_hit_count",
            "network_ms",
            "first_paint_ms",
        ),
        optional_segments=("frame_count",) + _COMMON_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="interaction_latency",
        duration_warn_ms=1000.0,
        duration_fail_ms=2000.0,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 10000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|webview|artifact",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 10000,
            "cold_launch": False,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "thread_open": ScenarioSpec(
        name="thread_open",
        online_events=("mobile.thread_open",),
        description="Open a dense benchmark thread and settle viewport without anchor jitter.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("frame_p95_ms", "slow_frame_ratio", "hitch_ms_per_s", "mem_peak_mb"),
        required_segments=(
            "cache_rows_shown_ms",
            "network_applied_ms",
            "reading_anchor_attempt_count",
            "visible_shift_dp",
            "shift_count",
            "frame_count",
        ),
        optional_segments=(
            "first_frame_ms",
            "target_positioned_ms",
            "stable_ms",
            "compose_recomp_count",
        )
        + _COMMON_OPTIONAL_SEGMENTS
        + _NAV_TRANSITION_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="nav_push",
        http_request_warn_budget=12,
        http_request_fail_budget=20,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 6000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockNavTransitionFrames|nav_transition_frames|open_trace_summary|open_trace_shift|reading_anchor|thread_open",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 6000,
            "cold_launch": False,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "foreground_resume": ScenarioSpec(
        name="foreground_resume",
        online_events=("mobile.frames.resume", "activity:foreground_sync_updated"),
        description="Return app from background to foreground and complete sync + first resumed frame.",
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("frame_p95_ms", "mem_peak_mb", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "resume_first_frame_ms",
            "mutex_wait_ms",
            "jitter_wait_ms",
            "network_fetch_ms",
            "rss_mb",
            "pss_mb",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="interaction_latency",
        duration_warn_ms=400.0,
        duration_fail_ms=800.0,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 6000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|foreground_resume|foreground_sync_updated",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 6000,
            "cold_launch": False,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "tasks_tab_open_and_filter": ScenarioSpec(
        name="tasks_tab_open_and_filter",
        online_events=("mobile.frames.tasks_scroll", "mobile.tasks.open"),
        description=(
            "Switch to Tasks tab, apply status/assignee filters, and fling-scroll across "
            "3,000+ tasks on mobile-bench-large-v1."
        ),
        fixture_tag=LARGE_SERVER_FIXTURE_TAG,
        primary_kpi="frame_p95_ms",
        ios_primary_kpi="hitch_ms_per_s",
        secondary_kpis=("duration_ms", "frame_p50_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "ui_thread_ms",
            "recompose_ms",
            "render_thread_or_metal_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",) + _NAV_TRANSITION_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="slow_frames",
        calibration_metric="slow_frame_ratio",
        ios_calibration_metric="hitch_ms_per_s",
        gate_profile="scroll_gesture",
        http_request_warn_budget=6,
        http_request_fail_budget=12,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 10000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "swipe_count": 6,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockSharedNetwork|slock_http_execute_start|tasks_tab|bottom_tab_tasks",
            "calibration_mode": "slow_frames",
            "calibration_metric": "slow_frame_ratio",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 10000,
            "cold_launch": False,
            "swipe_count": 6,
            "xctrace_templates": ("Animation Hitches", "Metal System Trace", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "slow_frames",
            "calibration_metric": "hitch_ms_per_s",
        },
    ),
    "server_drawer_swipe": ScenarioSpec(
        name="server_drawer_swipe",
        online_events=("mobile.frames.drawer_swipe",),
        description=(
            "Repeated edge-swipe open/close of the server/channel drawer across 20+ channels "
            "on mobile-bench-large-v1."
        ),
        fixture_tag=LARGE_SERVER_FIXTURE_TAG,
        primary_kpi="frame_p95_ms",
        ios_primary_kpi="hitch_ms_per_s",
        secondary_kpis=("frame_p50_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "ui_thread_ms",
            "recompose_ms",
            "render_thread_or_metal_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",),
        default_warm_state="profile_warm",
        calibration_mode="slow_frames",
        calibration_metric="slow_frame_ratio",
        ios_calibration_metric="hitch_ms_per_s",
        gate_profile="scroll_gesture",
        http_request_warn_budget=2,
        http_request_fail_budget=5,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 8000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "swipe_count": 8,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|server_drawer",
            "calibration_mode": "slow_frames",
            "calibration_metric": "slow_frame_ratio",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 8000,
            "cold_launch": False,
            "swipe_count": 8,
            "xctrace_templates": ("Animation Hitches", "Metal System Trace", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "slow_frames",
            "calibration_metric": "hitch_ms_per_s",
        },
    ),
    "activity_scroll_and_swipe": ScenarioSpec(
        name="activity_scroll_and_swipe",
        online_events=("mobile.frames.activity_scroll",),
        description=(
            "Open Activity inbox, fling-scroll unread items, and perform swipe gestures "
            "on mobile-bench-large-v1."
        ),
        fixture_tag=LARGE_SERVER_FIXTURE_TAG,
        primary_kpi="frame_p95_ms",
        ios_primary_kpi="hitch_ms_per_s",
        secondary_kpis=("duration_ms", "frame_p50_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "ui_thread_ms",
            "recompose_ms",
            "render_thread_or_metal_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",),
        default_warm_state="profile_warm",
        calibration_mode="slow_frames",
        calibration_metric="slow_frame_ratio",
        ios_calibration_metric="hitch_ms_per_s",
        gate_profile="scroll_gesture",
        http_request_warn_budget=4,
        http_request_fail_budget=8,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 10000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "swipe_count": 6,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockSharedNetwork|slock_http_execute_start|bottom_tab_activity",
            "calibration_mode": "slow_frames",
            "calibration_metric": "slow_frame_ratio",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 10000,
            "cold_launch": False,
            "swipe_count": 6,
            "xctrace_templates": ("Animation Hitches", "Metal System Trace", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "slow_frames",
            "calibration_metric": "hitch_ms_per_s",
        },
    ),
    "global_search_typeahead": ScenarioSpec(
        name="global_search_typeahead",
        online_events=("mobile.search.typeahead",),
        description=(
            "Open global Search and type progressive query prefixes across messages and tasks "
            "on mobile-bench-large-v1."
        ),
        fixture_tag=LARGE_SERVER_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("frame_p95_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "network_ms",
            "recompose_layout_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",) + _NAV_TRANSITION_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="interaction_latency",
        duration_warn_ms=300.0,
        duration_fail_ms=600.0,
        http_request_warn_budget=6,
        http_request_fail_budget=12,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 8000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockSharedNetwork|slock_http_execute_start|SlockKuiklyVerify|search",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 8000,
            "cold_launch": False,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "members_directory_and_detail_push": ScenarioSpec(
        name="members_directory_and_detail_push",
        online_events=("mobile.frames.nav_transition", "mobile.members.detail_open"),
        description=(
            "Open Members directory and push into human/agent detail profiles on mobile-bench-large-v1, "
            "tracking push transition frames and HTTP fan-out."
        ),
        fixture_tag=LARGE_SERVER_FIXTURE_TAG,
        primary_kpi="duration_ms",
        ios_primary_kpi="duration_ms",
        secondary_kpis=("frame_p95_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "network_ms",
            "recompose_layout_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",) + _NAV_TRANSITION_OPTIONAL_SEGMENTS,
        default_warm_state="profile_warm",
        calibration_mode="latency_ms",
        calibration_metric="duration_ms",
        ios_calibration_metric="duration_ms",
        gate_profile="nav_push",
        http_request_warn_budget=6,
        http_request_fail_budget=12,
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 8000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockNavTransitionFrames|nav_transition_frames|SlockSharedNetwork|slock_http_execute_start",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 8000,
            "cold_launch": False,
            "xctrace_templates": ("Animation Hitches", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "calibration_mode": "latency_ms",
            "calibration_metric": "duration_ms",
        },
    ),
    "ds_list_scroll": ScenarioSpec(
        name="ds_list_scroll",
        online_events=("mobile.frames.ds_list_scroll",),
        description=(
            "200-row Design System LazyColumn (raftClickable row, raftCopyable subtitle, "
            "icon button, raftScrollbar): 3 fast flings + 1Hz unchanged-param recomposition, "
            "measuring Modifier.Node updates/creates and scroll smoothness (#proj-mobile:#547)."
        ),
        fixture_tag=DEFAULT_FIXTURE_TAG,
        primary_kpi="frame_p95_ms",
        ios_primary_kpi="hitch_ms_per_s",
        secondary_kpis=("frame_p50_ms", "frame_p99_ms", "slow_frame_ratio", "hitch_ms_per_s"),
        required_segments=(
            "ui_thread_ms",
            "recompose_ms",
            "render_thread_or_metal_ms",
            "frame_count",
        ),
        optional_segments=_COMMON_OPTIONAL_SEGMENTS + ("compose_recomp_count",),
        default_warm_state="profile_warm",
        calibration_mode="slow_frames",
        calibration_metric="slow_frame_ratio",
        ios_calibration_metric="hitch_ms_per_s",
        gate_profile="scroll_gesture",
        android_capture={
            "package": ANDROID_PACKAGE,
            "duration_ms": 8000,
            "force_stop": False,
            "gfxinfo_reset": True,
            "swipe_count": 3,
            "perfetto_categories": ("gfx", "view", "binder_driver", "am", "wm"),
            "logcat_filter": "SlockPerf|SlockRecomp|ds_nodes|ds_node|ds_recomp|ds_node_updates_count|ds_list_scroll",
            "calibration_mode": "slow_frames",
            "calibration_metric": "slow_frame_ratio",
        },
        ios_capture={
            "bundle_id": IOS_BUNDLE_ID,
            "duration_ms": 8000,
            "cold_launch": False,
            "swipe_count": 3,
            "xctrace_templates": ("Animation Hitches", "Metal System Trace", "Time Profiler"),
            "signpost_subsystem": "build.raft.app.perf",
            "launch_env": dict(IOS_PERF_TRACE_LAUNCH_ENV),
            "launch_args": IOS_PERF_TRACE_LAUNCH_ARGS,
            "diagnostics_jsonl": "raft-diagnostics.jsonl",
            "calibration_mode": "slow_frames",
            "calibration_metric": "hitch_ms_per_s",
        },
    ),
}

SCENARIO_NAMES: tuple[str, ...] = tuple(SCENARIOS.keys())

RC_GATE_SUITES: dict[str, tuple[str, ...]] = {
    "core": ("thread_open", "channel_switch"),
    "large-server": (
        "thread_open",
        "channel_switch",
        "tasks_tab_open_and_filter",
        "server_drawer_swipe",
        "activity_scroll_and_swipe",
        "global_search_typeahead",
        "members_directory_and_detail_push",
    ),
    "ds": ("ds_list_scroll",),
    "all": SCENARIO_NAMES,
}


def get_scenario(name: str) -> ScenarioSpec:
    """Look up a registered scenario by exact name."""
    try:
        return SCENARIOS[name]
    except KeyError as exc:
        valid = ", ".join(SCENARIO_NAMES)
        raise KeyError(f"Unknown scenario {name!r}; registered scenarios: {valid}") from exc


def list_scenarios() -> list[ScenarioSpec]:
    """Return all registered scenarios in canonical order."""
    return [SCENARIOS[name] for name in SCENARIO_NAMES]


def get_primary_kpi(scenario_name: str, *, project: str | None = None) -> str:
    """Return the scenario's primary KPI, respecting platform-specific scroll KPI."""
    spec = get_scenario(scenario_name)
    if project == "raft-ios":
        return spec.ios_primary_kpi
    return spec.primary_kpi


def get_calibration_config(
    scenario_name: str,
    *,
    project: str | None = None,
) -> tuple[str, str]:
    """Return ``(calibration_mode, calibration_metric)`` for a scenario and platform."""
    spec = get_scenario(scenario_name)
    metric = spec.ios_calibration_metric if project == "raft-ios" else spec.calibration_metric
    return spec.calibration_mode, metric
