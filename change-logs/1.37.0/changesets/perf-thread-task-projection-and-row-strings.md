---
title: Optimize large-server thread task projections and hoist per-row string lookups
platforms: [android, ios]
category: improved
---

- Pre-indexed per-slice task lookups (`sourceTaskListsByMessageId`, `statusesByNumber`, linked-task indices, and cached server-derived channel slices) on `SharedTasksProjectionSlice` and replaced full-server `LinkedHashMap` clones with a zero-copy overlay map, cutting repeated main-thread O(N) task scans on large-server channel switches and thread opens.
- Reused `taskProjectionSliceState` for `markdownTaskContextProjectionSliceState` when both name the same channel, avoiding a duplicate projection flow and collector cancellation on thread leave.
- Hoisted constant per-row `stringResource` lookups (`ThreadMessageCard` accessibility labels and `RaftLongMessageToggle` labels) once per message list via `LocalThreadMessageRowStrings`.
