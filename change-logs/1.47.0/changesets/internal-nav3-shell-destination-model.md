---
area: general
type: internal
platforms: [android, ios, desktop]
rollout: full
---

Converge the app shell's split destination states (`selectedTab`, `selectedHomeDestination`, and `railInlineSecondaryDestination`) into a single typed `RaftShellDestination` model with pure state transitions, narrow/wide layout continuity, wide-screen history projection, and unit tests (`#proj-mobile:#774` PR 3).
