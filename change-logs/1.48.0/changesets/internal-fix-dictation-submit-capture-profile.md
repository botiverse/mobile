---
type: internal
---

Preserve `captureProfile` and `usedFallback` on `DictationEvent.SessionAborted` and `DictationEvent.Failed` before `DictationEngine` clears session slots, and snapshot them in `VoiceDictationV2Controller` so `submitFlush` timeouts, submit-time WebSocket failures, and early sends do not drop `capture_profile` or `usedFallback` from `voice.dictation.feedback` (#wg-live:#93).
