---
type: internal
---

Remove the retired `mobile_screenshot_feedback_v0` feature flag and screenshot quick-feedback flow across Android, iOS, and shared Compose (`#raft-feature-flag:#89`), including its `DiagnosticFeatureFlagOverrideRegistry` entry, Android alpha `DETECT_SCREEN_CAPTURE` permission / `SCREENSHOT_FEEDBACK_ENABLED` build flag, overlay/controller/platform capture code, exclusive `screenshot_feedback_*` string resources, and tests. Settings › Send Feedback is unchanged.
