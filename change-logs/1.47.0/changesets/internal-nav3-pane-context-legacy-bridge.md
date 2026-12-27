---
area: general
type: internal
platforms: [android, ios, desktop]
rollout: full
---

Unify all production `LocalRaftSidePanePage` providers behind `ProvideRaftSidePanePage` and `ProvideRaftPushedPaneDepth` so nested legacy/new pane contexts keep `LocalRaftPaneContext` and `LocalRaftSidePanePage` in sync, and migrate `ThreadPageHeader`, `MembersDetailHeader`, and `AgentProfileV2Header` from direct `LocalRaftSidePanePage` reads to `raftEffectivePaneContext()` (`#proj-mobile:#774`).
