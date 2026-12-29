---
type: fix
platforms: [android, ios]
rollout: flag
flag: read_all_position_v0
pull_request: 7280
---

Fixed Activity unread counts briefly reappearing after pressing "Mark all as read" (including under the Unread filter and switching back to All) by syncing cached filter snapshots, eliminating pre-write summary invalidation races, adopting the server's `X-Raft-Read-All-Position` / `X-Raft-Read-All-Included` / `readAllCovered` read-all visibility contract across list and badge reads, and extending `slock.activity.read_all_settled` monitoring to cover Unread-filter presses with explicit `not_judged_reason`.
