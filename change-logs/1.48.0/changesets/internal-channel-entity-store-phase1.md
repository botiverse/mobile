---
type: internal
---

Introduce the process-wide canonical `SharedChannelEntityStore` in `:shared-data` (sibling to `SharedChannelAuthorityStore`) with two-layer freshness protection (pre-HTTP monotonic request-start ordering + epoch fencing + 60-second per-field replica-lag guard), dual-write ingestion from channel HTTP reads/mutations, realtime `channel:updated` (including `channelArchived` and `channelAnnouncement`), `sync/changes` channel upserts/deletes, and offline hydration, plus narrow Compose subscription hooks (`LocalChannelEntityStore`, `rememberChannelEntity`, `rememberChannelDisplay`, `rememberChannelKindGlyph`) wired across `RaftCmpRoot`, `RaftPagerHost`, and authenticated screen roots (`#proj-mobile:#778` Phase 1).
