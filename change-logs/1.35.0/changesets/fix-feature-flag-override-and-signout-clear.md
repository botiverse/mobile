---
area: sync
type: internal
---

Wire `ProcessDiagnosticFeatureFlagOverrides.registry` into `SharedServerFeatureFlags` in `RaftSharedStoreProvider` for centrally-read flags (`mobile_unified_message_store_v0`) so Diagnostics › Local Feature Overrides (`Force OFF` / `Force ON` and `Server effective` consumer evidence) take effect at runtime without double-applying consumer-wrapped keys, and clear in-memory `SharedServerFeatureFlags` snapshots (plus child stores and in-flight evaluations via `clearEpoch` fencing and safe `flight.result` cancellation) on both `AuthSessionEvent.Cleared` and account/environment binding retirement (`onBindingRetiredExtra`) to prevent cross-account flag leakage on sign-out or direct in-process account switches.
