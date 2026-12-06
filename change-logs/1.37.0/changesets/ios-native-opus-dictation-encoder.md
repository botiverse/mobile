---
title: Enable native Opus audio encoding for iOS voice dictation
platforms: [ios]
category: improved
---

- Added a native iOS `AVAudioConverter` (`kAudioFormatOpus`, 20 ms / 24 kbps) dictation encoder wired through `RaftIosVoiceDictationRecorderHost` so iOS voice dictation uploads compressed Opus frames under `dictation_opus_v0` (reducing upload bandwidth ~10× vs PCM16 while retaining automatic PCM16 fallback).
