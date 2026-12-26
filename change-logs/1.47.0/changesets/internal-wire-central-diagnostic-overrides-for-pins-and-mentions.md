---
area: sync
type: internal
platforms: [android, ios, desktop]
pull_request: 7218
rollout: full
---

Add `activity_pins_v0` and `mention_nicknames_v0` to `SERVER_FEATURE_FLAG_CENTRAL_DIAGNOSTIC_OVERRIDE_KEYS` so Diagnostics › Local Feature Overrides (`Force ON` / `Force OFF` / `Server`) take effect at runtime across all Compose and store consumers, and stop `ServerExactDiagnosticFeatureFlagConsumer.decide` from bumping `revisionFor(key)` on non-expiry evidence writes so multi-window reads across different servers cannot trigger recomposition loops.
