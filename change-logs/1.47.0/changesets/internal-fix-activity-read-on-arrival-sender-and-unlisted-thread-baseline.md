---
area: sync
type: internal
platforms: [android, ios, desktop]
pull_request: 7222
rollout: full
---

Fix sender-side read-on-arrival handling and unlisted followed-thread baseline trust in `SharedActivityStore` (`#raft-architecture:#67` PR 1): capture a single `conversationsReadOnSight()` snapshot under `realtimeOwnerLock` so local read state cannot diverge from queued read receipts, include persisted backoff-replaying outbox read seqs in `sentReadSeqSnapshot` with `;pending_replay=1` telemetry, immediately retract local read suppression and tag `;arrival_read_dropped=missed_messages|marked_unread` when a held arrival read is dropped, and refuse blind `0 + 1 = 1` insertion for unlisted followed threads with untrusted unread baselines so authoritative counts are fetched via `sync_inbox_rows` or single-row `?ids=`.
