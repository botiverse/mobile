---
type: fixed
platforms: [ios]
summary:
  zh-cn: 修复 iOS 18 等系统在后台预热或关闭内置网页时偶发闪退的问题
  en: Fixed intermittent crashes on iOS 18 when closing or background-prewarming built-in web views
  ja: iOS 18 でアプリ内 Web ページのバックグラウンド準備中や閉じた際にクラッシュすることがある問題を修正しました
---

## Technical notes

- Root cause (#proj-mobile:#672, Hands `b8b1588b` & `34fa6163`): `WebMediaSilencerIos` (introduced in 1.40.0 via `#6759`) passed `null` to `WKWebView.closeAllMediaPresentationsWithCompletionHandler(null)` after the 750 ms silence grace timer. On iOS 18.2, WebKit's `CallbackAggregator` destructor invokes the wrapped completion block without a `nil` check, causing a `SIGSEGV` ~750 ms after any `WKWebView` is parked (including silent background `raft-app-warm` prewarm).
- Fix: pass a non-capturing non-null empty completion block (`NoOpWebKitMediaCompletion`) to `setAllMediaPlaybackSuspended`, `pauseAllMediaPlaybackWithCompletionHandler`, and `closeAllMediaPresentationsWithCompletionHandler`, add `WebMediaSilencerIosTest` (`iosTest`), and add an incident-born static constraint (`check_no_null_ios_webkit_media_completion`) in `scripts/ci/check_source_constraints.py`.
