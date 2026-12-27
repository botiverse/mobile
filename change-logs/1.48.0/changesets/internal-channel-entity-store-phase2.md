---
type: internal
---

Migrate Home (`SharedHomeStore`, sidebar/drawer channel rows, `LocalRaftChannelKinds`), Channel Settings (`ChannelSettingsStore`, removing duplicate profile-save callbacks), and Thread + iOS native navigation bar header projection (`SharedConversationHeaderProjection`, `ThreadRouteHeaderProjection`, `RaftNativeNavBarPrefill`, `SharedThreadStore`, `SharedThreadPayloadStore`) to consume canonical channel metadata from `SharedChannelEntityStore`, deleting `HomeChannelMetadataGuard` (`#proj-mobile:#778` Phase 2).
