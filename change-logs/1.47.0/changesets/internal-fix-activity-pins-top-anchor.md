---
area: activity
type: internal
platforms: [android, ios, desktop]
pull_request: 7224
rollout: flag
flag: activity_pins_v0
---

Keep a top-parked Activity list anchored at index 0 when the Pinned group first appears (`showPinnedGroup` transitions `false -> true`), align the `"Pinned in Activity"` toast `outOfView` check with the same `activityNearTop` boundary, and include Pinned group keys in `lazyItemKeys` for the new-activity pill (`#proj-chat:#78`).
