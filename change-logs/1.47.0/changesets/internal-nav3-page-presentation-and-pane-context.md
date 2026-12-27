---
area: general
type: internal
platforms: [android, ios, desktop]
rollout: full
---

Introduce the typed `RaftPagePresentation` registry covering every registered page (preserving legacy `RaftPaneRole` compatibility and extending Navigation 3 entry metadata with `RaftPagePresentationKey`), add the unified `LocalRaftPaneContext` (`RaftPaneContext`) with deterministic top-bar chrome derivation (`raftPaneHeadChrome` / `raftPaneColumnHeadSpec`) and `RaftPaneContextColumnHead` integration without altering `RaftPaneGridColumnHead`'s design-system API (`#proj-mobile:#774`).
