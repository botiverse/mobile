---
area: performance
type: internal
---

Eliminate the remaining 4 sources of per-row and per-widget idle coroutines identified in iOS Release large-server Instruments traces (`#proj-mobile:#553`, follow-up to `#6448`):
- Hoist `RaftProvideResourceEnvironment` and `LocalRaftPixelAvatarData` (`RaftProvidePixelAvatarData`) into `RaftProvideTextRendering` (and `RaftDesignSystemTheme` / `RaftMobilePageStackDisplay` idempotently) so pushed pages share one locale and one pixel-avatar `StateFlow` subscription instead of spawning per-`stringResource` and per-avatar `collectAsState()` coroutines.
- Replace `painter.state.collectAsState()` + `LaunchedEffect(imageState)` (and the memory-cache-hit `LaunchedEffect`) in `RaftAvatarHttpImage` with zero-coroutine `rememberAsyncImagePainter(model = request, onState = ...)` and `DisposableEffect`, preserving all diagnostics, failure cooldown, and candidate retry behavior.
- Remove idle per-row `LaunchedEffect`s in `RaftMarkdown` (link-hover reset on selection end, synchronous `DisposableEffect` for performance diagnostics, `if (copied)` guard for code-block copy reset) and `RaftMermaidCard` (`if (copied)` guard).
- Introduce `RaftDirectInteractionSource` in `compose/designsystem` with synchronous listener dispatch and lazy `MutableSharedFlow` allocation, wire it into `RaftClickableNode`, `raftIsPressed`, `raftIsHovered`, `raftIsFocused`, `raftIsFocusVisible`, `RaftScrollbarNode`, and internal component default interaction sources so idle widgets hold zero `SharedFlow.collect` coroutines.
