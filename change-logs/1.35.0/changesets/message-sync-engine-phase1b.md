---
area: sync
type: internal
---

Implement Unified Message Sync Engine Phase 1b (RFC v9) behind the user-scoped `mobile_unified_message_store_v0` feature flag: extract pure sync rules (version-first merge lattice, segment/gap & `knownReplyCount` soft-hint calibration, single loading-state arbiter, scope eviction, and transient `threadId` non-body evolution) into the standalone pure-common KMP module `:message-sync-core` with language-agnostic JSON test vectors and a CI boundary guard; wire Activity & Channel summary preview ingestion and zero-redundant-loading thread open (`0` loaders when local facts/previews cover `knownReplyCount`, `<= 1` loader on cold miss) with `first_content_ms` and loading-placeholder telemetry; and add Settings › Storage "Clear local cache" (preserving MMKV pending outbox), opt-in sign-out "Also clear local data" checkbox, post-re-login channel-list reconciliation gating, and non-auto-send preserved outbox Send/Discard prompting.
