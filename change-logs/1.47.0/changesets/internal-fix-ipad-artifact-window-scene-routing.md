---
area: artifacts
type: internal
platforms: [ios]
pull_request: pending
rollout: full
---

Attach `RaftIosWindowSceneDelegate` (`ObservableObject`) explicitly via `UISceneConfiguration.delegateClass` in `RaftIosAppDelegate.configurationForConnecting` and route `RaftIosRootView` by scene kind so iPad standalone Artifact windows mount `compose_artifact_viewer` directly under SwiftUI `WindowGroup` instead of booting a duplicate main shell (`#proj-mobile:#742`).
