---
area: performance
type: internal
platforms: [android]
rollout: full
pull_request: 7315
---

Upgrade `build.hands:hands-android-sdk` from `0.16.3` to `0.17.0` (`android-sdk-v0.17.0`, commit `a2de361e3377c805e19fc2b6f8207d9e97491e24`, publish run `53314363945`) and enable `HandsCrash.install(captureAnrStacks = true)` (`#proj-mobile-release:#93`, `#proj-mobile-release:#94`). Android ANR tickets now always record `crash_trace_status` (`missing` / `empty` / `read_failed`), and when an OEM omits a system ANR trace (e.g. Samsung), `HandsAnr.uploadPending` attaches the local foreground >5s watchdog stack stored under `noBackupFilesDir/hands-anr-stacks/` (marked `crash_trace_source=watchdog`) while preserving `uploadOnLaunch = false` / `RaftHandsLaunchUploads` privacy-mode gating. `UpdateChecker`'s `dexMetadataInstallEnabled` stays at its default `false` (`#proj-mobile-release:#88`).
