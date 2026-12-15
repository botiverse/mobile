---
type: fixed
area: performance
platforms: [android, ios, desktop]
rollout: full
---

## zh-CN

降低了应用退到后台后的 CPU 与电量占用：后台时暂停加载动画与周期性轮询、离线重试及隐藏页面未读刷新，恢复前台后再继续；同时优化了本地诊断日志的过滤、脱敏与缓冲写入，减少后台空闲时的额外开销。

## en

Reduced background CPU and battery usage by pausing loading spinner ticks, periodic home notice polls, offline thread retry timers, and hidden workspace unread refreshes while the app is in the background, and by cutting redundant diagnostic log filtering and per-line file writes.

## ja

アプリがバックグラウンドにある間の CPU とバッテリー消費を低減しました。バックグラウンド中は読み込みスピナーの更新、ホーム通知の定期ポーリング、オフライン時の再試行タイマー、非表示ワークスペースの未読更新を一時停止し、フォアグラウンド復帰時に再開するとともに、ローカル診断ログの重複フィルタリングと毎行のファイル書き込みを最適化しました。
