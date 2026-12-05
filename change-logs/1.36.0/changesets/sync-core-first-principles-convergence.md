---
type: fixed
area: sync
platforms: [android, ios]
rollout: full
---

Fixed first-frame unknown-author flashes and timeline bounce when opening reply threads from Activity by prioritizing canonical local message facts over preview stubs, joining local member profiles on unified previews, and merging sparse loose realtime tails monotonically instead of collapsing loaded timelines.
