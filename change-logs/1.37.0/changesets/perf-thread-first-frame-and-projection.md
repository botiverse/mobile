---
title: Faster cold ThreadPage first frame and background reactive scope projection
platforms: [android, ios]
category: improved
---

- Eliminated O(N_server_members) first-frame roster conversions on `ThreadPage` by skipping eager `memberCandidates` projection (resolving first-frame mentions, DM peers, Lounge agents, and inline reply participants directly from in-memory `MemberProfile` records), indexing `inlineReplyParticipantsById` only for active inline reply senders, and gating `rememberThreadTaskAssigneeOptions` when task UI is closed or channel members are already loaded.
- Reduced per-row first-frame Markdown, layout, and diagnostics overhead: pre-filtered `extractFirstQuotedRaftPermalink` by Raft hostnames/`raft://` before GFM AST parsing, passed `controller = null` to `RaftLongMessageCollapsibleBody` for short messages that cannot reach the collapse threshold, gated `thread_avatar_row` FNV-1a hashing and logging behind `RaftVerboseDiagnostics.enabled`, gated `translationBatchSignature` on `translationState.settings.available`, gated `selectableShareMessageIds` on `shareSelectionActive`, and reused `sideCardsState` collected in `ThreadPage`.
- Cut push-to-first-frame serialization and string lookup overhead by serializing `container.raftPageData` once in `RaftPageControllerFactory.swift`, caching `defaultNativeNavBarPrefillStrings()` per UI locale, resolving `ThreadUserFacingErrorLabels` lazily on demand, and keying `storeScope` on `params` directly instead of `params.toString()`.
- Offloaded `applyUnifiedScopeProjectionToPayload` in `SharedThreadStore` to an injectable `projectionDispatcher` (`Dispatchers.Default` in `ThreadPage`) and made its message list copy lazy so unchanged reactive emissions allocate zero new lists.
