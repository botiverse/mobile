---
area: performance
type: internal
---

Eliminate the remaining iOS Release large-server Instruments bottlenecks (`#proj-mobile:#553`, follow-up to `#6448` and `#6453`):
- Expose public direct interaction source factories (`createRaftInteractionSource`, `rememberRaftInteractionSource`), synchronous subscription (`subscribeRaftDirectInteractionsOrNull`), and zero-idle-coroutine state observers (`collectIsPressedAsStateDirect`, `collectIsHoveredAsStateDirect`) from `compose/designsystem`, wire `RaftPressIndication` to the direct subscription fast path, and migrate remaining `compose/shared/` and `RaftPaneGrid` interaction sources off standard `MutableInteractionSource()` / `SharedFlow.collect`.
- Short-circuit `SharedTasksDataStore.hasCanonicalConflictForServer` when `canonicalConflicts.isEmpty()`, cache unchanged `SharedTasksProjectionSlice` instances on `TaskSnapshot` with identity-fast `equals`, eagerly warm `TaskSnapshot.projectionIndex` on background publish/sync paths before state exposure, and decouple `sourceTaskLists` in `rememberThreadRouteTaskProjection` from incremental `taskProjectionReferences` updates.
- Cache the device system `TimeZone` in `RaftDatetimeFoundation` with a 2s monotonic TTL plus immediate invalidation via `invalidateCachedSystemTimeZone()` and an iOS `NSSystemTimeZoneDidChangeNotification` observer (while honoring `RaftTimeZoneRuntime` overrides immediately), and `remember` parsed epoch millis and formatted absolute labels in `RaftRelativeTimestampText`.
