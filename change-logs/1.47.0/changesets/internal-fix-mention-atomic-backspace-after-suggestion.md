---
area: chat
type: internal
platforms: [android, ios, desktop]
pull_request: pending
rollout: flag
flag: mention_nicknames_v0
---

Clear `ComposerMentionEditTracker.activeTypedHandleStart` (now backed by `mutableStateOf`) on programmatic suggestion/mention commits and `lastObservedSnapshot` syncs so backspacing the trailing space after a picked mention keeps the pill drawn, keeps `@` autocomplete closed, and allows atomic single-Backspace deletion of the mention unit (`#proj-mobile:#755`).
