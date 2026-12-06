---
kind: fix
summary: Persist Action Card state mutations directly into Sync Core so executed, closed, and declined cards render immediately on re-entry
---

- Fold confirmed local Action Card mutations (`ActionCardUpdated`) from `SharedThreadStore` into `CanonicalMessageV2LocalWriteApplier` (updating both the stream scope and parent channel scope when clicked from a thread).
- Prevent stale `prepared` snapshots or frames (`confirmationVersion <= stored`) from regressing a stored terminal Action Card state (`executed`, `closed`, `withdrawn`, `expired`, `declined`) back to `prepared`, while still allowing reconfirmation with a strictly higher `confirmationVersion`.
- Allow `message:updated` on threaded messages (`row.threadId != null`) in `CanonicalMessageV2ProductionCanary` and `CanonicalMessageV2RealtimeIngest` to update the stored message in place while preserving its stored `replyCount` instead of skipping as `updated_thread`.
