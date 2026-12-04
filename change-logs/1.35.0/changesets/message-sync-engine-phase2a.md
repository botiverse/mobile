---
area: sync
type: internal
---

Implement Unified Message Sync Engine Phase 2a (RFC v9) behind the user-scoped `mobile_unified_message_store_v0` feature flag: add pure-common segment coalescing (`mergeSyncSegments`), scope coverage summaries (`deriveScopeCoverageSummary`), and gap-driven fetch planning (`planScopeGapFetch`) to `:message-sync-core` with language-agnostic JSON test vectors; add a thread-safe reactive scope invalidation bus and partition-isolated `MessageSyncScopeObserver.observeScopeProjection` (canonical writes, preview writes, viewer-private `hiddenForMe` overlays, tombstones, parent-message watches, and scope/partition evictions) in `:shared-data`; and wire reactive scope projection plus gap-driven `loadOlder`, `loadNewer`, and anchor-jump local short-circuiting into `SharedThreadStore` while keeping the legacy flag-OFF path completely untouched.
