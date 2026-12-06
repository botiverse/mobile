---
type: fixed
area: stability
platforms: [android]
rollout: full
---

## zh-CN

- 修复 Android 应用退到后台且未启用前台保活服务时，网络监听、推送可达性探测、预热浏览器视图、快捷方式与桌面小组件同步、分钟级时间刷新以及离线连接轮询仍在后台触发系统调用、导致应用被系统因后台过量通信终止的问题。

## en

- Fixed an issue on Android where background network callbacks, push reachability timers, warm WebView instances, shortcut and home-screen widget syncs, minute-boundary time refreshes, and idle delivery-status polling could still trigger system calls after leaving the foreground without the keep-alive service active, causing Android to terminate the cached app for excessive background traffic.

## ja

- Android でアプリがバックグラウンドに移行し常駐接続サービスが有効でない場合でも、ネットワーク監視・プッシュ到達確認タイマー・事前準備済み WebView・ショートカットやホーム画面ウィジェットの同期・毎分の時刻更新・待機中の配信状態ポーリングがバックグラウンドでシステム呼び出しを続け、システムによりアプリが終了される問題を修正しました。
