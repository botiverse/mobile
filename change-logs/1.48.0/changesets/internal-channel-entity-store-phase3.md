---
type: internal
---

Migrate all remaining mobile channel-metadata consumers onto `SharedChannelEntityStore` and `LocalChannelEntityStore` (`SharedConversationIdentityHub` canonical overlay, `SharedActivityStore` + `SharedActivityPinsStore` + `ActivityConversationList` + `ActivityToAnswerList`, `SharedTasksDataStore` + `SharedTasksQueryStore` + Tasks UI rows/headers/toolbar, `SharedHomeSearchSavedStore` + Search/Saved/Forward/Drafts/Composer suggestions removing all production `currentRaftChannelKinds()` callers, and `SharedArtifactsHomeStore` + `ArtifactsHomeSnapshotCache` + `SharedArtifactSummaryStore` + `ArtifactHomeInline`) (`#proj-mobile:#778` Phase 3).
