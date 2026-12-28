---
type: internal
---

Fix a race in `RaftIosVoiceDictationAudioRecorder` where an audio session interruption arriving during `AVAudioEngine.start()` could detach `activeCapture` before `teardown(...)` finished and cause `runStart` to exit early without delivering `onStarted` or `onCaptureInterrupted` (#wg-mobile-sync:#634).
