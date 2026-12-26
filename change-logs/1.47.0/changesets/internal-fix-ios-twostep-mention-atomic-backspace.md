---
area: chat
type: internal
platforms: [android, ios, desktop]
pull_request: 7223
rollout: flag
flag: mention_nicknames_v0
---

Handle iOS UIKit touch keyboard two-step select-then-delete Backspace (`sel=N-N>(N-1)-N` then `len=N>N-1 sel=(N-1)-N>(N-1)-(N-1)`) in `composerMentionAtomicBackspaceInputTransformation` so a single Backspace deletes a finished `@handle` mention unit atomically on iOS while keeping Cut, replacement, and active typed-handle edits untouched (`#proj-mobile:#755`).
