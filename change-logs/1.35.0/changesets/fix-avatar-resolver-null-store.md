---
area: ui
type: internal
---

Fix `rememberRaftMemberAvatarResolver` explicit-store overload so passing `serverMembersStore = null` returns `EmptyRaftMemberAvatarResolver` instead of falling back to the global `RaftSharedStoreRegistry` (fixes `ThreadAssistantPanelScreenshotTest` agent avatar pending regression introduced in `#6448`).
